# spec

Speculative sampling: a cheap draft guesses k tokens, and an accept/reject rule keeps the output distribution exactly the target's.

    scala run spec.scala

Needs Scala 3.6+.

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2026-12-31): With a draft that agrees 82% of the time, one target call yields 3.56 tokens (k = 4), and the output is the target distribution to 1e-12 on all 144 (context, token) pairs.

```
accept/reject identity holds for every (context, token): output distribution = target, exactly
1000000 tokens, bigram distance: speculative vs direct 0.0054, direct vs direct (noise floor) 0.0048
acceptance rate vs 1 - TV(p, q), worst context of 12: off by 0.0011
draft mix 0.0: mean 1 - TV = 1.000, 5.00 tokens per target call (k = 4)
draft mix 0.1: mean 1 - TV = 0.940, 4.46 tokens per target call (k = 4)
draft mix 0.3: mean 1 - TV = 0.819, 3.56 tokens per target call (k = 4)
draft mix 0.6: mean 1 - TV = 0.638, 2.54 tokens per target call (k = 4)
draft mix 1.0: mean 1 - TV = 0.397, 1.71 tokens per target call (k = 4)
```

**Why a lab cares:** Speculative decoding is a standard way to cut latency per token in inference serving.

**Teaches (Scala):** immutable state threading (the RNG is a value), recursion with pattern matching on lists, `LazyList.unfold`, function types.

**How it works**

- `draft` samples k tokens from the draft model q. `verify` keeps a guess y with probability min(1, p(y)/q(y)).
- At the first refusal it draws from the residual max(0, p - q), normalised, and drops the remaining guesses. If every guess is kept, the same target call gives one more token.
- P(emit y) = min(p, q)(y) + TV(p, q) * residual(y) = p(y). The program asserts this identity exactly, then confirms it by sampling.
- The acceptance rate in a context is 1 - TV(p, q); the measured rate is within 0.0011 of it in the worst of 12 contexts.

**Notes**

- The two models are random 12-token Markov chains, not neural networks. The algebra does not care.

## Iteration 2: drafts all the way down

Because speculative sampling is exact, its output is a legitimate draft for a bigger model. A tiny model drafts for a middle one, and the middle one's verified tokens are the draft the target checks.

**Result** (same machine, 2027-01-02): With a tiny model underneath, the middle model is called 0.381 times per target token instead of 1.131, the target just as often (0.282), and the output is still the target's distribution.

```
cascade tiny -> middle -> target, 1000000 tokens: bigram distance to direct 0.0054 (noise floor 0.0048)
per target token: middle drafts alone 0.283 target calls + 1.131 middle calls; with the tiny model under it 0.282 + 0.381
```

**Teaches:** recursion that threads state and a counter, default arguments, `flatMap` over lazy streams.

**How it works**

- `take` gathers k tokens from the middle model by running iteration 1's `draft` and `verify` with the tiny model as draft, and counts its calls to the middle model.
- `cascade` verifies those k tokens against the target with q = the middle model. That is valid because the tokens are distributed exactly as the middle model would have produced them.
- The bigram distance to direct sampling is 0.0054 against a noise floor of 0.0048, the same as the two-model version.

**Notes**

- Surplus tokens from the inner step are dropped, which wastes a little work and does not affect exactness.

**Lines:** 124 of a budget of 220 (iteration 1 was 95 of 220). Explainers: [`short.mp4`](short.mp4) and [`short2.mp4`](short2.mp4). The numbers under iteration 1 are from its own run on 2026-12-31.
