"""Review synthetic drill traces locally. Optional model sees only derived categories."""
import argparse
import json
import math
from statistics import median
import subprocess


def validate(rows):
    if len(rows) != 90:
        raise ValueError("expected 90 samples")
    for i, r in enumerate(rows):
        if (r["second"] != i or type(r["visible"]) is not bool or
                r["route"] not in ("east", "west") or
                any(type(r[k]) is not int for k in ("requests", "served", "origin_reads")) or
                not 0 <= r["origin_reads"] <= r["served"] <= r["requests"] <= 1000000
                or r["requests"] == 0):
            raise ValueError("invalid sample")
        if r["served"]:
            for field, limit in (("cache_ratio", 1), ("p99_ms", 600000)):
                x = r[field]
                if type(x) not in (int, float) or not math.isfinite(x) or not 0 <= x <= limit:
                    raise ValueError("invalid metric")


def review(rows):
    validate(rows)
    if any(not r["visible"] for r in rows) or any(not r["served"] for r in rows[:30]):
        return dict(signals=["EVIDENCE_GAP"], checks=["Restore telemetry and repeat before attributing a cause."])
    baseline, event = rows[:30], rows[30:60]
    values = [r["p99_ms"] for r in baseline]
    center = median(values)
    spread = median(abs(x-center) for x in values)
    cutoff = center + max(20, 6 * spread)
    signals, checks = [], []

    def flag(label, question):
        signals.append(label)
        checks.append(question)

    if any(r["served"] < r["requests"] for r in event):
        flag("UNSERVED", "Compare demand, admitted requests and spare capacity.")
    if len({r["route"] for r in baseline + event}) > 1:
        flag("ROUTE_SHIFT", "Check when the alternate route began serving full demand.")
    if max(r["requests"] for r in event) > 1.5 * median(r["requests"] for r in baseline):
        flag("DEMAND_SPIKE", "Check planned launches and per-route request mix before classifying traffic.")
    if any(r["served"] and r["p99_ms"] > cutoff for r in event):
        flag("LATENCY_OUTLIER", "Compare origin time with edge time and inspect tail latency.")
    if (any(r["served"] and r["cache_ratio"] < median(b["cache_ratio"] for b in baseline)-.2 for r in event)
            and max(r["origin_reads"] for r in event) > 2 * median(r["origin_reads"] for r in baseline)):
        flag("CACHE_AND_ORIGIN", "Check cache keys, TTL changes and origin headroom.")
    return dict(signals=signals, checks=checks, latency_cutoff_ms=cutoff,
                unserved=sum(r["requests"]-r["served"] for r in event),
                final_window_good=all(r["served"] == r["requests"] and r["p99_ms"] <= 200
                                      for r in rows[60:]))


def ask(labels, profile, model):
    prompt = "Ask two diagnostic questions only. Avoid commands or claims of causation. Signals " + ", ".join(labels)
    messages = [{"role": "user", "content": [{"text": prompt}]}]
    result = subprocess.run(["aws", "--profile", profile, "--no-cli-pager", "--output", "json",
                             "bedrock-runtime", "converse", "--model-id", model,
                             "--messages", json.dumps(messages), "--inference-config", '{"maxTokens":200}'],
                            timeout=30, capture_output=True, check=True)
    return json.loads(result.stdout)["output"]["message"]["content"][0]["text"]


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("trace")
    p.add_argument("--bedrock", nargs=2, metavar=("PROFILE", "MODEL"))
    args = p.parse_args()
    try:
        with open(args.trace, "rb") as source:
            raw = source.read(262145)
        if len(raw) > 262144:
            raise ValueError()
        report = review([json.loads(line) for line in raw.splitlines()])
    except (ValueError, KeyError, TypeError, OSError, RecursionError):
        p.error("Expected a valid 90-tick drill trace of at most 256 KiB")
    if args.bedrock and report["signals"] and "EVIDENCE_GAP" not in report["signals"]:
        try:
            report["unverified_questions"] = ask(report["signals"], *args.bedrock)
        except (OSError, subprocess.SubprocessError, ValueError, KeyError, IndexError, TypeError):
            report["model"] = "Unavailable. Review local checks."
    print(json.dumps(report, indent=2))
