# gate

Freeze the test set by hash, grade model calls as a lazy stream, and stop the moment the error rate is known to be on one side of the line.

    scala run gate.scala

Needs Scala 3.6+, run inside this folder (it reads `tests.tsv`).

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2026-12-31): With a 3% true error the verdict "below 10%" takes 406 calls; across 14,000 simulated runs 1 verdict was wrong (the bound allows 5%).

```
frozen set of 5000: verdict Below after 406 calls (12 wrong); error < 0.1 with confidence 0.95
true error 0.01: mean   177 calls (fixed plan 3745), wrong 0, open 0 of 2000
true error 0.03: mean   393 calls (fixed plan 3745), wrong 0, open 0 of 2000
true error 0.05: mean   963 calls (fixed plan 3745), wrong 0, open 0 of 2000
true error 0.08: mean  8639 calls (fixed plan 3745), wrong 1, open 0 of 2000
true error 0.12: mean  9728 calls (fixed plan 3745), wrong 0, open 0 of 2000
true error 0.20: mean   307 calls (fixed plan 3745), wrong 0, open 0 of 2000
true error 0.40: mean    30 calls (fixed plan 3745), wrong 0, open 0 of 2000
```

**Why a lab cares:** Evals cost GPU hours; this stops as early as the statistics allow and keeps the error bar honest.

**Teaches (Scala):** `LazyList` (a model call happens only when the stream is pulled), `enum` and pattern matching, `scanLeft`.

**How it works**

- `load` refuses to run unless the SHA-256 of `tests.tsv` equals the constant in the source.
- `decide` uses the Chernoff bound P(observed rate this far from tau) <= exp(-n KL(rate, tau)). Spending alpha/(n(n+1)) at step n sums to alpha, so it is valid to look after every call.
- `run` folds the lazy stream of right/wrong into (n, errors) and returns at the first non-open verdict. An assertion checks that not one call is made past it.
- The gate here is simulated (an adder that is wrong with probability p), so the coverage numbers are real. A real endpoint is any `String => String`.

**Notes**

- Sequential testing is not free: within 0.02 of the threshold it needs about 2.5x the calls of a fixed plan sized for that gap (8,639 and 9,728 against 3,745). Far from the threshold it needs 30 to 963.

**Lines:** 55 of a budget of 180. A 40-second explainer is in [`short.mp4`](short.mp4).
