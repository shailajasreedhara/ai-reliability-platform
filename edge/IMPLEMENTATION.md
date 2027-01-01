# Edge review design

## Contract

Run the Python command independently of the Java application. It accepts one 90-line synthetic JSONL file up to 256 KiB. Each line represents one simulated second and contains second, route, requests, served, origin_reads, cache_ratio, p99_ms and visible. The example comes from the cache drill in edge-resilience-lab. These are aggregate samples, not raw HTTP logs. Live Prometheus ingestion is outside this module.

The validator checks sample ordering, route names, count bounds and finite metric ranges for served requests. Incomplete traces are rejected. An invisible tick or an empty baseline tick triggers an evidence gap. No model is called on that path.

## Detection

Use the first 30 seconds as baseline, the next 30 for investigation and the last 30 for recovery. The fixed baseline assumes a healthy start.

| Signal | Rule in the event window |
| --- | --- |
| LATENCY_OUTLIER | P99 exceeds baseline median plus the larger of 20 ms or six median absolute deviations |
| CACHE_AND_ORIGIN | A hit fraction drops by over 20 percentage points and peak origin reads exceed twice the baseline median. Peaks can occur at different times. |
| ROUTE_SHIFT | More than one route occurs across baseline and event |
| UNSERVED | At least one request is unserved |
| DEMAND_SPIKE | Peak demand exceeds 1.5 times baseline median |

These are illustrative heuristics. A single outlier can trigger a question. Compare cache and slow traces as a negative control. Both should show latency, while only cache should show the paired signal. Do not classify demand spikes as attacks from volume alone. Final-window health requires every tick to serve all demand within the P99 target of 200 ms.

## Optional model

Configure a trusted, dedicated AWS CLI v2 SSO profile with a default region and permission to invoke only the approved model. This command uses the CLI profile directly and does not inherit the Java identity checks. Verify the returned account and role before continuing.

```sh
aws sso login --profile model-review
aws sts get-caller-identity --profile model-review
python3 edge/review.py edge/cache.jsonl --bedrock model-review "$APPROVED_MODEL_ID"
```

The [Bedrock Converse command](https://docs.aws.amazon.com/cli/latest/reference/bedrock-runtime/converse.html) receives a fixed question prompt and derived labels only. Inference may cost money. The response is untrusted text, capped at 200 output tokens. A timeout or failed invocation preserves the local findings. No commands from the model are executed.

Reviewers should record observed impact, competing explanations, missing evidence, verification steps and an owner. Do not treat a healthy final interval as proof that the underlying fault has been fixed.
