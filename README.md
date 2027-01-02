# small-systems

Twelve small programs, three each in Scala, Java, C++ and Go. Each does one idea from AI-lab infrastructure in as few lines as stay clear, uses only the standard library, and proves itself with a test or a measured number.

| Project | Language | The one idea | Lines |
|---|---|---|---|
| [blocks](01-blocks) | Scala | Precompute folds toward block midpoints, and any range query is one combine of two stored cells, for any monoid. | 74 |
| [gate](02-gate) | Scala | Freeze the test set by hash, grade model calls as a lazy stream, and stop the moment the error rate is known to be on one side of the line. | 55 |
| [spec](03-spec) | Scala | Speculative sampling: a cheap draft guesses k tokens, and an accept/reject rule keeps the output distribution exactly the target's. | 95 |
| [shards](04-shards) | Java | A four-round Feistel network is a bijection on [0, n), so an epoch can be shuffled with no index in memory and resumed from one integer. | 105 |
| [batcher](05-batcher) | Java | Continuous batching: sequences join and leave the batch at every decode step, so one long request never holds the short ones hostage. | 82 |
| [ring](06-ring) | Java | A lock-free single-producer single-consumer ring needs two counters and one ordering guarantee per side. | 79 |
| [pages](07-pages) | C++ | Treat the KV cache as virtual memory: fixed blocks, a page table per sequence, and copy-on-write when a fork writes to a shared block. | 86 |
| [lineage](08-lineage) | C++ | One topological pass of bitset ORs answers every "did source s flow into artifact v" question; after that a query is one bit. | 100 |
| [bpe](09-bpe) | C++ | Incremental BPE training: a merge visits only the places its pair occurs and fixes the neighbouring counts, so nothing is ever recounted. | 136 |
| [allreduce](10-allreduce) | Go | Ring all-reduce: every rank sends exactly 2(p-1)/p of the vector, however many ranks there are, so no rank carries the elephant. | 125 |
| [ckpt](11-ckpt) | Go | A checkpoint is a list of chunk hashes: an unchanged tensor costs no bytes, and one root hash proves the restore. | 194 |
| [gpuq](12-gpuq) | Go | Backfill: a small job may jump the queue only if it cannot delay the start already promised to the job at the head. | 194 |

Every folder holds the source, a README with the command that reproduces its numbers, and a short video explaining the idea. All results were measured on a 2-vCPU Intel Xeon 2.3 GHz cloud VM; yours will differ.

## Iteration 2

Each project then took one more step, built on its own first version.

| Project | Next idea | Measured |
|---|---|---|
| [blocks](01-blocks) | the table that grows | Grown one value at a time to 262,144 values, the table is cell for cell the one built in one go; an append costs 1,141 ns. |
| [gate](02-gate) | which model is better? | B (3% wrong) is shown to beat A (6% wrong) after 1,291 questions on the frozen set; across 1,600 simulated duels the only wrong verdict was 1 of 400 between equal models. |
| [spec](03-spec) | drafts all the way down | With a tiny model underneath, the middle model is called 0.381 times per target token instead of 1.131, the target just as often (0.282), and the output is still the target's distribution. |
| [shards](04-shards) | the seen-set in one integer | For 1e9 samples the set of everything seen so far is one `long`, and asking it costs 11 ns; a bitmap would be 125 MB. |
| [batcher](05-batcher) | serve whoever has had least | At 105% load the median latency stays at 13 steps (the median request is 13 tokens long) where first-come-first-served gives 621; the mean falls from 491 to 53. |
| [ring](06-ring) | don't look unless you must | 122 M messages/s against 88 M for iteration 1 in the same run, with another 1,000,000,000 messages checked in order. |
| [pages](07-pages) | equal prefixes find each other | Over 1,000 prompts built on 4 system prompts, 88% of prompt tokens were adopted from blocks earlier requests left behind. |
| [lineage](08-lineage) | a new edge costs what it changes | A new edge costs 42 microseconds against 70 ms for recomputing the graph (1,652x), and after 20,000 insertions the bits equal a full pass exactly. |
| [bpe](09-bpe) | the encoder replays the training | Encoding the training text gives 219,801 tokens, exactly the trainer's count, and all 25,670 distinct words decode back to themselves; 52 MB/s with a word cache. |
| [allreduce](10-allreduce) | fold the ring | 64 ranks send the same 504,000 bytes each whether arranged as a ring, 8x8, 4x4x4 or a 6-cube, in 126, 28, 18 and 12 messages. |
| [ckpt](11-ckpt) | prove one layer with six hashes | One layer of 64 is fetched and proven against the root with 6 hashes (192 bytes); the proof is rejected against the other checkpoint and with one bit changed. |
| [gpuq](12-gpuq) | urgent jobs cut in | With one job in twenty urgent, preemption takes their p99 wait from 1h17m to zero; the GPU-hours redone are 10.4%, 5.5% and 0.7% for checkpoints every hour, 10 minutes and minute. |


## 13: the sum

One more project puts the ideas together.

| Project | Language | The one idea | Measured |
|---|---|---|---|
| [sum](13-sum) | Scala | Make the model a sum of one summary per shard, and a bad shard comes out by subtraction: found by the rest of the data, removed in milliseconds, proven gone, nothing retrained. | A shuffled shard of 64 is flagged after 7 tokens and removed in 4.9 ms; the result is bit for bit the model retrained without it (65 ms). |
