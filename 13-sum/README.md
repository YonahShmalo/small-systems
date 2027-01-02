# sum

Make the model a sum of one small summary per shard of data, and a bad shard comes out again by subtraction: found by the rest of the data, removed in milliseconds, proven gone, with nothing retrained.

    scala run sum.scala -- input.txt

Needs Scala 3.6+ on JDK 21+. `input.txt` is any plain text; the numbers below use the 1 MB tiny-Shakespeare file.

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2027-01-02): One shard of 64 arrives with the tokens of every line shuffled. The audit flags it after 7 tokens, removal takes 4.9 ms, and the repaired model is bit for bit the model retrained without that shard, which takes 65 ms.

```
32777 lines, 566432 tokens from 256 merges
day 5: shard 37 flagged after 7 tokens; the other shards are surprised by 0.72 of it, the line is 0.19
removed in 4.88 ms by subtraction: the model, 2 tainted snapshots and the checkpoint; 2 days of ingest waited
proof: the same 5 hashes climb to root 6056ce5e919f with the shard and to 41745af41169 with an empty leaf
the shuffle run backwards names its 486 lines in the file: 22097, 18626, 19526, ...
8 ranks folded 2x2x2 summed each day: all agree, each sent 1838592 bytes for a 1050624-byte table
the repaired model equals the model retrained without shard 37, bit for bit; retraining took 65 ms (13x)
2080 window models and 64 leave-one-out models are one subtraction each: 200 random windows match, 0.34 ms against 4.81 ms re-adding
held-out perplexity 38.95 with the bad shard, 38.81 without, over 27757 tokens
duel on top-1 accuracy: Open, the models disagree on 4 tokens
duel on better odds for the true token: Above after 36 tokens, the repaired model wins 90.3%
served 300 requests from the repaired model, drafted by day 0's: 3.33 tokens per target call, exact for all 512 contexts; wait p50 4, p99 61 of 646 steps
a sample: Theredic, and latheade thee; but that act and yeaksers ot is the vaure is theirity, if thou the
```

**Why a lab cares:** Bad data is found after the model has shipped. The questions then are which data, which models it reached, how fast it can come out, and how to show that it did.

**Teaches (Scala):** extension methods on a type alias, enums and exhaustive matching, `LazyList` as a stream that is only read as far as the test needs, recursion that threads a proof, by-name parameters, virtual threads from Scala.

**How it works**

- A shard's summary (`summary`) is its table of token-pair counts. The model is the summaries added up, so `m |-| ls(s)` is the model that never saw shard s.
- `audit`: each new shard is read by the model of all the other shards. A token "surprises" that model if knowing the previous token made it look less likely. The sequential test (`decide`) stops as soon as the shard's surprise rate is known to be above or below twice the held-out rate.
- `Remove` is put at the head of the job queue. It subtracts the summary from the live model and from every published snapshot whose bit for that shard is set, and replaces the shard's leaf in the hash tree with an empty one.
- The proof is one path of sibling hashes. The same path climbs to the old root from the shard's leaf and to the new root from the empty leaf, so nothing else in the checkpoint changed.
- Sums have inverses, so a table of prefix sums gives the model for any window of shards in one subtraction.
- The shuffle is a Feistel network; run backwards it turns the shard number into line numbers in the original file.
- The repaired model is then served: day 0's model drafts, the repaired model verifies (speculative sampling), requests are scheduled fewest-tokens-received first, and waits leave through a lock-free ring.

**What it reuses.** Eleven of the twelve earlier ideas, restated in Scala: blocks (as prefix sums), gate, spec, shards, batcher, ring, lineage (one bit per shard per snapshot), bpe, allreduce (folded 2x2x2 over virtual threads), ckpt (hash tree and proof), gpuq (only as an urgent job that goes first). The KV cache from pages has no counterpart: a pair-count model has no prefix state to share.

**Notes**

- It is exact only for models that are sums of per-example statistics: count-based language models, linear and ridge regression, a linear head on a frozen network. The weights of a deep network are not a sum.
- The ideas are published. Unlearning by updating summations is Cao and Yang, "Towards Making Systems Forget with Machine Unlearning" (IEEE S&P 2015); leave-one-out scoring and hash trees are older. I did not search for this combination and make no claim that it is new.
- The corpus is 1 MB, so retraining is cheap too. Across seven runs removal took 3.7 to 9.4 ms and retraining 65 to 113 ms (12x to 31x). Removal does not grow with the corpus; retraining does.
- The damage from the bad shard is small (perplexity 38.95 against 38.81) and top-1 accuracy cannot see it: the two models disagree on 4 held-out tokens. The audit still flags the shard after 7 tokens, because it reads the shard and not the model.
- This is an easy kind of bad data: 72% of its tokens surprise the rest, against a line at 19%. The 63 clean shards score 8% to 12% and are each cleared after 129 to 1,138 tokens (printed by a copy of the program with one extra line). The line (twice the held-out rate) is a choice, not a derived threshold, and subtle poisoning would pass it.
- The proof covers the list of summaries. That the served model is their sum is checked here by re-adding them, not by the proof.
- "Day" is a step of a simulated week, not wall time. The all-reduce runs in one process over queues.
- Compiled with `scalac` 3.10.1 and run on JDK 21; the `scala run` line itself is untested here.

**Lines:** 243 of a budget of 250. Explainer: [`short.mp4`](short.mp4).
