# bpe

Incremental BPE training: a merge visits only the places its pair occurs and fixes the neighbouring counts, so nothing is ever recounted.

    curl -LO https://raw.githubusercontent.com/karpathy/char-rnn/master/data/tinyshakespeare/input.txt
    c++ -O2 -std=c++20 bpe.cpp -o bpe && ./bpe input.txt

Needs a C++20 compiler; any text file works.

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2026-12-31): 2,000 merges on 905,502 bytes of Shakespeare in 0.034 s, 111x faster than the textbook trainer and identical to it merge for merge.

```
905502 bytes, 25670 distinct words: 2000 merges identical to the naive trainer, merge for merge
incremental 0.034 s, naive 3.82 s: 111x faster
16286 merges in 0.07 s (247945 merges/s); corpus is now 219801 tokens, 4.12 bytes per token
```

**Why a lab cares:** Tokenizer training has to scale to large corpora.

**Teaches (C++):** flat arrays linked by index instead of pointers, a class template (open-addressing hash map), move semantics on rehash, `std::priority_queue` with lazy deletion.

**How it works**

- The corpus is one array of symbols; `prev`/`next` link the live symbols inside each word, and `w` carries the word's frequency.
- `cnt` maps a pair to its count and `where` to the positions it was seen. A max-heap of (count, pair) proposes the next merge; stale entries are corrected when popped.
- Merging (a, b) at position i lowers the counts of (prev, a) and (b, next), raises (prev, ab) and (ab, next), and unlinks one symbol.
- Positions are visited left to right, so "aaa" merges as (aa)a, exactly as the reference does. A small adversarial corpus tests this before the benchmark.

**Notes**

- Run to exhaustion it performs 16,286 merges in 0.07 s and reaches 4.12 bytes per token.
- Also run clean under `-fsanitize=address,undefined`.

## Iteration 2: the encoder replays the training

Training fixed an order of merges. To encode a word, keep merging its lowest-ranked pair until none is left; on the training text this must land exactly on the trainer's own final state.

**Result** (same machine, 2027-01-02): Encoding the training text gives 219,801 tokens, exactly the trainer's count, and all 25,670 distinct words decode back to themselves; 52 MB/s with a word cache.

```
encoder on the training text: 219801 tokens, exactly the trainer's final state; every one of 25670 words decodes back to itself
202651 words in order: 52 MB/s with the word cache (87% of lookups hit it), 0.8 MB/s without
```

**Teaches:** a second instantiation of the `Map` template, `explicit` constructors, `try_emplace` as lookup-or-insert.

**How it works**

- A merge only creates pairs that involve its new symbol, whose merges all come later, so the lowest-ranked pair present is always the next merge the trainer would have applied.
- `vocab` is built from the merges alone: a merged token's bytes are its two parts' bytes joined.
- Words are skewed: 87% of lookups are answered from the cache of whole words, which is why it runs at 52 MB/s instead of 0.8.

**Notes**

- The uncached path rescans the word for each merge and is deliberately simple.

**Lines:** 186 of a budget of 350 (iteration 1 was 136 of 350). Explainers: [`short.mp4`](short.mp4) and [`short2.mp4`](short2.mp4). The numbers under iteration 1 are from its own run on 2026-12-31.
