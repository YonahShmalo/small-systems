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

**Lines:** 86 of a budget of 200. A 40-second explainer is in [`short.mp4`](short.mp4).
