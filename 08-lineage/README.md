# lineage

One topological pass of bitset ORs answers every "did source s flow into artifact v" question; after that a query is one bit.

    c++ -O2 -march=native -std=c++20 lineage.cpp -o lineage && ./lineage

Needs a C++20 compiler (GCC or Clang); on Apple Silicon drop `-march=native`.

**Result** (2-vCPU Intel Xeon 2.3 GHz cloud VM, Linux, 2026-12-31): On 1,000,000 artifacts and 1,024 sources the pass runs at 64 M edges/s with 256-bit words (34 M with 64-bit words), and a query takes 22 ns.

```
1000000 artifacts, 1997952 edges, 1024 sources: 1000 random (source, artifact) answers match a graph walk (207 yes)
one pass: 34 M edges/s with u64 words, 64 M edges/s with 256-bit words
same pass with rows stored in random order: 19 M edges/s (1.8x slower)
source 17 flows into 117616 of 1000000 artifacts; any (source, artifact) query is one bit: 22 ns (1934123 of 1e7 random ones true)
```

**Why a lab cares:** When a shard is found to be poisoned or leaked into an eval, every checkpoint and eval it touched must be found.

**Teaches (C++):** cache-friendly layout (CSR in two flat arrays), SIMD through compiler vector types, templates, `std::span`.

**How it works**

- The DAG is stored as offsets plus one parent array. Nodes are numbered so parents come before children.
- Each node has a row of 1,024 bits, one per source. Going through the nodes in order, a node's row is the OR of its parents' rows.
- `taint<W>` is the same loop instantiated with `uint64_t` or with a 256-bit vector type.
- 1,000 random answers are checked against a plain walk up the graph (207 of them are yes).

**Notes**

- Storing the rows in random order instead of graph order makes the same pass 1.8x slower.
- Without `-march=native` the vector type is lowered to SSE2 and the two versions run at the same speed.

**Lines:** 100 of a budget of 250. A 40-second explainer is in [`short.mp4`](short.mp4).
