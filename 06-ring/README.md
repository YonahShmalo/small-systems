# ring

A lock-free single-producer single-consumer ring needs two counters and one ordering guarantee per side.

    java -ea Ring.java

Needs JDK 21+.

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2026-12-31): 83 M messages/s against 14 M for `ArrayBlockingQueue`; 2,000,000,000 messages checked in order with none lost.

```
ring: 2000000000 messages checked in order, 0 lost or reordered
median of 5 runs: 83 M msgs/s with the counters 128 bytes apart, 51 M msgs/s on one cache line
ArrayBlockingQueue<Long>: 14 M msgs/s
without acquire/release: passed on this machine, which proves nothing
```

**Why a lab cares:** Per-token telemetry can leave the decode loop without locks or allocation.

**Teaches (Java):** the Java memory model (happens-before, safe publication), `VarHandle` acquire/release access, false sharing.

**How it works**

- Each counter has exactly one writer, so no compare-and-swap is needed.
- The producer writes the slot with a plain store, then publishes `tail + 1` with `setRelease`. The consumer's `getAcquire` of the tail creates the happens-before edge that also covers the slot.
- Both counters live in one `long[]`, 128 bytes apart. Putting them on one cache line costs throughput (51 M/s in this run).

**Notes**

- Figures are medians of 5 alternating runs. Across five invocations the padded figure stayed between 81 and 90 while the one-cache-line figure ranged from 42 to 86, so on this shared VM the gap is indicative, not a constant (if both vCPUs land on one physical core there is nothing to fight over).
- With acquire/release replaced by plain reads and writes the checker still passed here. x86's strong ordering hides the bug, which is the point: a passing test does not prove a memory-model claim.

## Iteration 2: don't look unless you must

Every look at the other side's counter can pull its cache line across cores. Each side keeps a private copy and reads the real counter only when the copy says the ring is full or empty.

**Result** (same machine, 2027-01-02): 122 M messages/s against 88 M for iteration 1 in the same run, with another 1,000,000,000 messages checked in order.

```
each side caching the other's counter: 122 M msgs/s (median of 5), another 1000000000 messages checked in order
```

**Teaches:** subclassing to change one decision, assignment as an expression, why a stale read can be safe.

**How it works**

- The producer's copy of the head can be behind the real head but never ahead, so it can only make the ring look fuller than it is. The worst case is one extra real read.
- The same holds for the consumer's copy of the tail, and the slot it reads was published by the release that produced the copy.
- Each copy sits beside its owner's counter, so it costs no extra cache line.

**Notes**

- Across three invocations the cached version measured 105, 122 and 135 M/s and iteration 1 measured 86 to 94. The gain is largest when one side runs ahead of the other.

**Lines:** 103 of a budget of 200 (iteration 1 was 79 of 200). Explainers: [`short.mp4`](short.mp4) and [`short2.mp4`](short2.mp4). The numbers under iteration 1 are from its own run on 2026-12-31.
