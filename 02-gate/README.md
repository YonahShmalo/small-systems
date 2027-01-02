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

## Iteration 2: which model is better?

Comparing two models needs no new statistics. Ask both the same questions, drop the ones where they agree, and feed the disagreements to the same sequential test with the line at one half.

**Result** (same machine, 2027-01-02): B (3% wrong) is shown to beat A (6% wrong) after 1,291 questions on the frozen set; across 1,600 simulated duels the only wrong verdict was 1 of 400 between equal models.

```
duel on the frozen set, A wrong 6% vs B wrong 3%: verdict Below (B better) after 1291 questions
A 0.10 vs B 0.02: mean    320 questions; B better 400, A better 0, open 0 of 400
A 0.06 vs B 0.03: mean   2392 questions; B better 400, A better 0, open 0 of 400
A 0.05 vs B 0.04: mean  30661 questions; B better 400, A better 0, open 0 of 400
A 0.05 vs B 0.05: mean 199500 questions; B better 0, A better 1, open 399 of 400
```

**Teaches:** `LazyList` `zip`/`collect`, partial functions with guards, reuse by composition.

**How it works**

- If the models are equally good then, among the questions where exactly one is right, which one it is is a fair coin.
- `duel` zips the two lazy streams, keeps the disagreements and calls the iteration-1 `run` with tau = 0.5. Neither model is called once the verdict is in.
- Agreeing pairs carry no information about which is better, so the cost is driven by how often the models disagree and by how lopsided those disagreements are.

**Notes**

- Close models are expensive: 5% against 4% took 30,661 questions on average.
- Between equal models either verdict is wrong, so the bound is 2 x alpha = 10%; 399 of 400 such duels correctly stayed open through 200,000 questions.
- The whole run now takes about 80 s, nearly all of it the equal-models case.

**Lines:** 76 of a budget of 180 (iteration 1 was 55 of 180). Explainers: [`short.mp4`](short.mp4) and [`short2.mp4`](short2.mp4). The numbers under iteration 1 are from its own run on 2026-12-31.
