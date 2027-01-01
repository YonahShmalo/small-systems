# batcher

Continuous batching: sequences join and leave the batch at every decode step, so one long request never holds the short ones hostage.

    java -ea Batcher.java

Needs JDK 21+.

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2026-12-31): On 20,000 heavy-tailed requests, continuous batching keeps 92.7% of batch slots busy against 10.1% for static batching.

```
20000 requests, 570828 tokens, lengths 8 to 2048, median 13
load 0.00 static      10.1% of slots used, latency p50   93212 p99  175436 steps
load 0.00 continuous  92.7% of slots used, latency p50    8982 p99   17551 steps
load 0.05 static       5.6% of slots used, latency p50     140 p99    2257 steps
load 0.05 continuous   6.3% of slots used, latency p50      13 p99     266 steps
load 0.80 static      10.1% of slots used, latency p50   80611 p99  152137 steps
load 0.80 continuous  75.4% of slots used, latency p50      14 p99     267 steps
```

**Why a lab cares:** This is the core scheduling idea behind vLLM-style inference servers.

**Teaches (Java):** virtual threads (one per request, each simply blocks), sealed interfaces and records with a pattern `switch`, single-owner state with two hand-offs.

**How it works**

- Each request is a virtual thread that posts a `Req` and blocks on its `CompletableFuture`.
- One engine thread owns the waiting queue and the live batch. A decode step gives one token to every live sequence.
- Continuous: finished sequences complete at once and waiting ones take their slots. Static: the batch is admitted together and leaves together, when its longest member ends.
- The clock is the decode step, so every number is deterministic.

**Notes**

- At 80% offered load the median wait is 14 steps (continuous) against 80,611 (static, which cannot keep up).
- The engine replays a trace: all requests are posted before it starts, each stamped with its arrival step.

**Lines:** 82 of a budget of 280. A 40-second explainer is in [`short.mp4`](short.mp4).
