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

## Iteration 2: urgent jobs cut in

An urgent job at the head of the queue may stop running work. A stopped job resumes from its last checkpoint, so the checkpoint interval is the price of preemption.

**Result** (same machine, 2027-01-02): With one job in twenty urgent, preemption takes their p99 wait from 1h17m to zero; the GPU-hours redone are 10.4%, 5.5% and 0.7% for checkpoints every hour, 10 minutes and minute.

```
priority only                        urgent wait p50 0s, p99 1h17m0s; 0.0% of GPU-hours redone; others finish in 59m0s on average; 66.6% used
preempt, checkpoint every 1h0m0s     urgent wait p50 0s, p99 0s; 10.4% of GPU-hours redone; others finish in 1h17m0s on average; 64.7% used
preempt, checkpoint every 10m0s      urgent wait p50 0s, p99 0s; 5.5% of GPU-hours redone; others finish in 1h10m0s on average; 67.7% used
preempt, checkpoint every 1m0s       urgent wait p50 0s, p99 0s; 0.7% of GPU-hours redone; others finish in 1h0m0s on average; 69.5% used
```

**Teaches:** optional interfaces (a type assertion), struct embedding, one `context` per goroutine, `cmp.Compare`.

**How it works**

- `Urgent` embeds `Backfill` and adds `Evict`. `Run` asks whether its policy is also a `Preemptor` and, if so, cancels the jobs it names.
- Each running job has its own context; cancelling it is how the scheduler takes GPUs back.
- Victims are the running jobs with the fewest unsaved GPU-hours. A victim keeps the work up to its last checkpoint and is queued again.
- The fake clock makes the three checkpoint intervals exactly comparable on the same 5,000 jobs.

**Notes**

- Most of the redone work comes from whole-cluster jobs: when one 64-GPU job holds everything, a 1-GPU urgent job has no other victim.
- Priority without preemption already gives urgent jobs a median wait of zero; preemption buys the tail.

**Lines:** 284 of a budget of 300 (iteration 1 was 194 of 300). Explainers: [`short.mp4`](short.mp4) and [`short2.mp4`](short2.mp4). The numbers under iteration 1 are from its own run on 2026-12-31.
