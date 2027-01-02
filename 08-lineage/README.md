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

## Iteration 2: a new edge costs what it changes

Lineage keeps growing. Bits only ever turn on, so adding an edge matters only if the parent carries a bit the child lacks; the change then moves down to the children and stops wherever nothing is new.

**Result** (same machine, 2027-01-02): A new edge costs 42 microseconds against 70 ms for recomputing the graph (1,652x), and after 20,000 insertions the bits equal a full pass exactly.

```
20000 edges added one at a time: bit for bit what a full pass over the new graph gives; 6% changed nothing, 182.9 rows changed per edge on average
one new edge: 42 us; recomputing instead: 70 ms (1652x)
```

**Teaches:** structured bindings, a worklist, pointer arithmetic over flat rows.

**How it works**

- `link` ORs the parent's row into the child's and notes whether any bit was new.
- If none was, it stops. Otherwise the child's own children are queued for the same test.
- After 20,000 edges the rows are compared with a fresh pass over the enlarged graph: identical.

**Notes**

- On this graph only 6% of new edges changed nothing, and an edge changed 183 rows on average, so the saving comes from the wave being small, not from it being absent.

**Lines:** 143 of a budget of 250 (iteration 1 was 100 of 250). Explainers: [`short.mp4`](short.mp4) and [`short2.mp4`](short2.mp4). The numbers under iteration 1 are from its own run on 2026-12-31.
