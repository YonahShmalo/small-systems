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

**Lines:** 95 of a budget of 220. A 40-second explainer is in [`short.mp4`](short.mp4).
