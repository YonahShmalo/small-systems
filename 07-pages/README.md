# pages

Treat the KV cache as virtual memory: fixed blocks, a page table per sequence, and copy-on-write when a fork writes to a shared block.

    c++ -O2 -std=c++20 pages.cpp -o pages && ./pages

Needs a C++20 compiler.

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2026-12-31): 64 continuations of a 1,000-token prompt use 319 blocks instead of 4,290 (93% less), and every block returns to the pool.

```
64 forks of a 1000-token prompt, 50 new tokens each: 319 blocks instead of 4290 (93% saved), every token reads back right
all sequences destroyed: 8192 of 8192 blocks back in the pool
push 7 ns per token (64 floats); fork of a 4096-token sequence 308 ns: a page table of 256 entries, 0 KV bytes
```

**Why a lab cares:** Paged KV memory with shared prefixes is how a server fits more sequences on one GPU.

**Teaches (C++):** RAII, the rule of five, move semantics (`std::exchange`, copy-and-swap assignment).

**How it works**

- `Ref` owns one reference to a block. Copying shares the block, moving hands it over, and the destructor returns the block when the count reaches zero.
- `Seq` is a vector of `Ref`s: forking is its copy constructor, which copies the page table and no KV data.
- `push` into a half-filled shared block copies that one block first. Full shared blocks are never copied.
- The leak test is one line: after every sequence is destroyed the pool must be full again.

**Notes**

- Also run clean under `-fsanitize=address,undefined`.

## Iteration 2: equal prefixes find each other

Name each full block by a hash of every token up to its end. A new prompt is hashed block by block and adopts each block the cache already knows, so requests that never met share memory and the model runs only from the first miss.

**Result** (same machine, 2027-01-02): Over 1,000 prompts built on 4 system prompts, 88% of prompt tokens were adopted from blocks earlier requests left behind.

```
1000 prompts over 4 system prompts: the model computed 137129 of 1125161 tokens, 88% were adopted from blocks other requests left; every token reads back right
cache trimmed 1 times under pressure; at the end 799 cached blocks were released and the pool is whole again
```

**Teaches:** `std::span`, `std::unordered_map::try_emplace`, `std::erase_if`, ownership as policy (the cache holds a `Ref`).

**How it works**

- The hash is chained, so a block's name stands for its whole prefix and a lookup can stop at the first miss.
- The cache owns a `Ref` to each block it knows. A cached block therefore outlives its request with no extra bookkeeping.
- `trim` drops the entries no live request shares. The `Ref` destructor does the rest, which is the whole eviction policy.
- Every token of every prompt is read back and checked against a value derived from its full prefix.

**Notes**

- Names are 64-bit hashes; a production cache would use a wider hash or compare tokens.
- Also run clean under `-fsanitize=address,undefined`.

**Lines:** 148 of a budget of 200 (iteration 1 was 86 of 200). Explainers: [`short.mp4`](short.mp4) and [`short2.mp4`](short2.mp4). The numbers under iteration 1 are from its own run on 2026-12-31.
