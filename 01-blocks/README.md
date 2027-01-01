# blocks

Precompute folds toward block midpoints, and any range query is one combine of two stored cells, for any monoid.

    scala run blocks.scala

Needs Scala 3.6+.

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2026-12-31): A range over 262,144 points is answered in 27 ns, 28,326x faster than rescanning it.

```
16000 random ranges over 4 monoids match brute force
n = 262144, ranges of 65536 to 131072 points: query 27 ns, rescan 764824 ns, 28326x
p99 latency over a range of 111217 points, one combine: 512 ms bucket
```

**Why a lab cares:** Metric rollups (loss, latency histograms) over any time window without rereading logs.

**Teaches (Scala):** type classes (`given`, `using`, extension methods), immutable `Vector`, `scanLeft`/`scanRight`.

**How it works**

- `build` makes one row per level k. A row cuts the data into blocks of 2^(k+1) and stores, in each cell, the fold from that cell to its block's midpoint.
- For a query [i, j], the highest bit where i and j differ names the level at which they sit on opposite sides of a midpoint. The answer is `t(k)(i) |+| t(k)(j)`.
- Nothing but associativity is used, so the same code serves sums, (count, sum, sum of squares), max and bucketed histograms. The combine keeps left-to-right order, so it need not commute.

**Notes**

- Build cost is n log n cells. The benchmark uses boxed `Vector[Long]`; a primitive array would be faster still.

**Lines:** 74 of a budget of 120. A 40-second explainer is in [`short.mp4`](short.mp4).
