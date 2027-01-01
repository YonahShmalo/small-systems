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

**Lines:** 79 of a budget of 200. A 40-second explainer is in [`short.mp4`](short.mp4).
