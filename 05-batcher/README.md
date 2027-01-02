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

## Iteration 2: serve whoever has had least

Nobody knows how long a request will run, but with heavy-tailed lengths the past predicts the future. Each step, run the sequences that have received the fewest tokens so far and park the rest.

**Result** (same machine, 2027-01-02): At 105% load the median latency stays at 13 steps (the median request is 13 tokens long) where first-come-first-served gives 621; the mean falls from 491 to 53.

```
load 0.80 first come         mean latency     30, p50    14, p99    267, slowest   2054 steps
load 0.80 least served first mean latency     29, p50    13, p99    274, slowest   2518 steps
load 0.95 first come         mean latency     48, p50    28, p99    287, slowest   2133 steps
load 0.95 least served first mean latency     31, p50    13, p99    290, slowest   5138 steps
load 1.00 first come         mean latency    181, p50   182, p99    447, slowest   2375 steps
load 1.00 least served first mean latency     40, p50    13, p99    316, slowest  15363 steps
load 1.05 first come         mean latency    491, p50   621, p99    876, slowest   2776 steps
load 1.05 least served first mean latency     53, p50    13, p99    350, slowest  17914 steps
```

**Teaches:** `enum`, `Comparator` chains, `subList`.

**How it works**

- `LEAST` admits every arrived request and sorts the live set by tokens received; the first B get a token this step.
- A request that has already produced many tokens probably has many more to go (a decreasing hazard rate), so this approximates shortest-remaining-first without knowing any length.
- Parking a sequence means keeping its KV cache, which is what `pages` is for.

**Notes**

- The long requests pay: the slowest one takes 17,914 steps instead of 2,776 at 105% load.
- Below saturation it barely matters (mean 30 against 29 at 80% load).

**Lines:** 90 of a budget of 280 (iteration 1 was 82 of 280). Explainers: [`short.mp4`](short.mp4) and [`short2.mp4`](short2.mp4). The numbers under iteration 1 are from its own run on 2026-12-31.
