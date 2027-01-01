# Edge incident review

A standalone Python companion to the Spring Boot reliability desk. Compare the same latency symptom with and without cache evidence. The default review runs locally without AWS.

From the repository root, use Python 3.10+.

```sh
python3 edge/review.py edge/cache.jsonl
python3 -m unittest discover -s edge
```

| Signal in the bundled example | Investigation |
| --- | --- |
| LATENCY_OUTLIER | P99 jumps from a baseline near 72 ms to 650 ms. Compare edge and origin timings. |
| CACHE_AND_ORIGIN | The cache hit fraction drops from 95% to 40% while estimated origin reads rise from 4 to 48 per second. Review cache keys and TTLs. |

The final window is healthy. The evidence supports investigating cache behavior, but it cannot identify a specific change as the cause.

Generate another trace from the sibling edge-resilience-lab checkout.

```sh
python3 ../edge-resilience-lab/drill.py blind --trace > /tmp/edge-blind.jsonl
python3 edge/review.py /tmp/edge-blind.jsonl
```

Expect EVIDENCE_GAP. Missing visibility suppresses model questions. The reviewer has no remediation interface.

**[Signal definitions, optional Bedrock and operating limits →](IMPLEMENTATION.md)**
