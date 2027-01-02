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

## Iteration 2: the table that grows

The table no longer has to be built from finished data. `append` adds one value in O(log n) amortised time without rewriting a single cell, so every earlier version of the table is still there to query.

**Result** (same machine, 2027-01-02): Grown one value at a time to 262,144 values, the table is cell for cell the one built in one go; an append costs 1,141 ns.

```
grown by append: identical to the built table at n = 262144, 1141 ns per append; 16000 queries checked while growing; the table as of value 1000 still answers
```

**Teaches:** persistent (immutable) data, pattern matching with guards, `Vector.tabulate`, `lift`.

**How it works**

- A cell to the right of a midpoint is the previous cell combined with the new value: one `|+|`.
- A cell to the left of a midpoint folds values that arrive after it, so a left half is written when its last value arrives, all h cells at once. That is h work once every 2h appends, per level.
- A query only ever reads a left-half cell whose block already has a value on the right, so every query is valid at every moment.
- Rows are only ever extended. The table as it stood after value 1000 is an ordinary value and still answers queries after 1000 more appends.

**Notes**

- The 1,141 ns is mostly the cost of rebuilding the outer `Vector` of 18 rows on each append; it is the price of keeping every version.

**Lines:** 106 of a budget of 120 (iteration 1 was 74 of 120). Explainers: [`short.mp4`](short.mp4) and [`short2.mp4`](short2.mp4). The numbers under iteration 1 are from its own run on 2026-12-31.
