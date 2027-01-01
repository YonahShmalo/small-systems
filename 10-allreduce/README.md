# allreduce

Ring all-reduce: every rank sends exactly 2(p-1)/p of the vector, however many ranks there are, so no rank carries the elephant.

    go run allreduce.go

Needs Go 1.25+.

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2026-12-31): With 8 ranks of 30 MiB the busiest rank sends 53 MiB on the ring (1.00x the mean) against 213 MiB on a star (4.00x the mean).

```
ring: every rank ends with the exact sum for p = 1..16; bytes sent per rank = 2(p-1)/p x vector, to the byte
ring, 8 ranks x 30 MiB: busiest rank sends 53 MiB (1.00x the mean), 355ms
star, 8 ranks x 30 MiB: busiest rank sends 213 MiB (4.00x the mean), 105ms
```

**Why a lab cares:** All-reduce is the collective under every multi-GPU gradient sync.

**Teaches (Go):** goroutines, channels (and why these must be buffered), `sync.WaitGroup`, closures.

**How it works**

- The vector is cut into p chunks. In step s of the first pass rank i sends chunk i-s to its right neighbour and adds what arrives into chunk i-s-1.
- After p-1 steps each rank holds one finished chunk. A second pass of p-1 steps sends the finished chunks round.
- A message is a copy (`slices.Clone`), which models bytes leaving the rank and keeps `go run -race` clean.
- With unbuffered links every rank blocks in its first send and the ring deadlocks; one slot of buffer per link is enough.

**Notes**

- The sums are exact for 1 to 16 ranks (inputs are small integers) and the byte counts equal the formula to the byte.
- Wall time in one process favours the star (105 ms against 355 ms) because memory copies have no bandwidth limit. On a network the busiest link sets the time, which is what the byte counts measure.

**Lines:** 125 of a budget of 150. A 40-second explainer is in [`short.mp4`](short.mp4).
