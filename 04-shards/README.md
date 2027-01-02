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

## Iteration 2: the seen-set in one integer

Run the Feistel rounds backwards and the shuffle has an inverse: the position at which a given sample is served. "Have we already trained on this sample this epoch?" becomes one comparison with the cursor.

**Result** (same machine, 2027-01-02): For 1e9 samples the set of everything seen so far is one `long`, and asking it costs 11 ns; a bitmap would be 125 MB.

```
inverse checked on 7 sizes; shard 3 pulled at position 123456: 6430 of its 10540 samples had gone out, the same 6430 the loader's own output shows
n = 1e9: "seen this epoch?" costs 11 ns and one long, where a bitmap would be 125 MB
```

**Teaches:** the same loop run in reverse, `assert` with messages.

**How it works**

- A round maps (l, r) to (r, l ^ f(r)). Its inverse maps (l, r) to (r ^ f(l), l), so `at` is `perm` with the rounds in reverse order, and cycle walking works the same way backwards.
- Sample g has been served exactly when `at(g) < cursor`.
- If a shard is pulled mid-epoch (see `lineage`), the same test says which of its samples had already gone out: 6,430 of shard 3's 10,540 at position 123,456, matching the loader's own output exactly.

**Lines:** 133 of a budget of 180 (iteration 1 was 105 of 180). Explainers: [`short.mp4`](short.mp4) and [`short2.mp4`](short2.mp4). The numbers under iteration 1 are from its own run on 2026-12-31.
