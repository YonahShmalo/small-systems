# gpuq

Backfill: a small job may jump the queue only if it cannot delay the start already promised to the job at the head.

    go test -v

Needs Go 1.25+ (`testing/synctest`).

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2026-12-31): On 5,000 heavy-tailed jobs at 70% offered load, backfill uses 58.7% of GPU-hours against 30.1% for FIFO and cuts the mean wait from 59 hours to 24 minutes.

```
offered load 0.7 gpuq.FIFO  30.1% of GPU-hours used, wait mean 58h59m0s, p50 49h45m40s, p99 128h48m0s
offered load 0.7 gpuq.Backfill 58.7% of GPU-hours used, wait mean 24m0s, p50 0s, p99 6h28m0s
offered load 0.9 gpuq.FIFO  30.1% of GPU-hours used, wait mean 70h2m0s, p50 60h27m11s, p99 151h12m0s
offered load 0.9 gpuq.Backfill 72.8% of GPU-hours used, wait mean 37m0s, p50 9s, p99 10h44m0s
--- PASS: TestQueue (0.22s)
--- PASS: TestCancel (0.00s)
PASS
ok  	gpuq	0.225s
```

**Why a lab cares:** GPU clusters sit idle while a large job waits for enough free nodes.

**Teaches (Go):** one goroutine owning state, `select` over channels, the nil-channel idiom, `context` cancellation, interfaces, virtual time with `testing/synctest`.

**How it works**

- `Run` is the only goroutine that touches the queue and the GPU count. Submissions and completions arrive as messages; each running job is a goroutine that sleeps for its duration.
- `Backfill.Next` promises the head job the moment enough running jobs will have ended. A later job may start now if it ends by then, or fits in the GPUs that will be left over then.
- The test runs inside a `synctest` bubble, where the clock jumps whenever every goroutine is blocked: about four weeks of cluster time in 0.2 s, with identical numbers on every run.
- Two invariants are asserted: no job starts after its promise, and never more than 64 GPUs are in use.

**Notes**

- Utilisation is measured over the whole run, including the tail after the last arrival, so it sits below the offered load.

**Lines:** 194 of a budget of 300. A 40-second explainer is in [`short.mp4`](short.mp4).
