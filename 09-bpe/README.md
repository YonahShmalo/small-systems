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

**Lines:** 136 of a budget of 350. A 40-second explainer is in [`short.mp4`](short.mp4).
