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
