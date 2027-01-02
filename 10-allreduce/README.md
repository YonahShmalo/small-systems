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

## Iteration 2: fold the ring

Lay the ranks out as a grid with a ring along every dimension. Run the first pass along one dimension, finish the chunk you own across the others with the same function, then run the second pass. The bytes stay exactly the same and the number of messages collapses.

**Result** (same machine, 2027-01-02): 64 ranks send the same 504,000 bytes each whether arranged as a ring, 8x8, 4x4x4 or a 6-cube, in 126, 28, 18 and 12 messages.

```
64 ranks as [64]: exact sum, every rank sends 504000 bytes of a 256000-byte vector in 126 messages
64 ranks as [8 8]: exact sum, every rank sends 504000 bytes of a 256000-byte vector in 28 messages
64 ranks as [4 4 4]: exact sum, every rank sends 504000 bytes of a 256000-byte vector in 18 messages
64 ranks as [2 2 2 2 2 2]: exact sum, every rank sends 504000 bytes of a 256000-byte vector in 12 messages
```

**Teaches:** recursive closures, a function passed in as the hook, mixed-radix indexing.

**How it works**

- Iteration 1's `rank` gained one call between its two passes: `inner(chunk)`. A plain ring passes a function that does nothing.
- `grid` passes a function that runs the next dimension on that chunk. After the first pass a rank's chunk is reduced along its ring; the recursion reduces it across the rest.
- Per rank the bytes are 2N(1 - 1/p) for any factorisation of p, because the factors telescope. The messages are the sum of 2(side - 1).
- Sums are exact and byte and message counts match the formulas for every rank; `go run -race` is clean.

**Notes**

- The price is links: one per dimension per rank, so the 6-cube needs six where the ring needs one.
- This iteration is over the first budget of 150 lines; its budget is 200.

**Lines:** 178 of a budget of 200 (iteration 1 was 125 of 150). Explainers: [`short.mp4`](short.mp4) and [`short2.mp4`](short2.mp4). The numbers under iteration 1 are from its own run on 2026-12-31.
