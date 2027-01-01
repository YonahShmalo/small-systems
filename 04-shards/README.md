# shards

A four-round Feistel network is a bijection on [0, n), so an epoch can be shuffled with no index in memory and resumed from one integer.

    java -ea Shards.java

Needs JDK 21+.

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2026-12-31): A shuffled index into 1e9 samples costs 8 ns and 0 bytes; 200,001 samples in 64 skewed shards arrive exactly once each.

```
perm is a bijection on [0, n) for 7 sizes up to 1,000,003
200001 samples in 64 skewed shards, 1000 virtual threads, 1 ms per read: 453601 samples/s, each exactly once
restart at position 195001 replays the same last 5000 samples in the same order
the largest shard holds 21.1% of the data; each of 16 workers draws 20.4% to 21.8% from it
n = 1e9: 8 ns per shuffled index, 0 bytes of index
```

**Why a lab cares:** Deterministic, resumable shuffling over billions of samples and many loader workers.

**Teaches (Java):** records, virtual threads (`newVirtualThreadPerTaskExecutor`), bounded `BlockingQueue` back-pressure, try-with-resources.

**How it works**

- `perm` splits the position into two halves and applies (l, r) -> (r, l ^ f(r)) four times. Each round is invertible whatever f is. If the result is >= n it is permuted again (cycle walking), which keeps it a bijection on [0, n).
- `locate` maps a global sample number to (shard, offset) with a binary search over prefix sums of shard sizes.
- Worker j fetches positions j, j + w, ... into its own small queue; the consumer takes them in position order. Restarting at position i replays the same tail in the same order.
- Because positions are shuffled globally, the largest shard (21.1% of the data) is spread evenly: each of 16 position-strides draws 20.4% to 21.8% from it.

**Notes**

- `read` sleeps 1 ms to stand in for an object-store GET, so the 453,601 samples/s figure measures the loader under that simulated latency, not a disk.

**Lines:** 105 of a budget of 180. A 40-second explainer is in [`short.mp4`](short.mp4).
