#include <algorithm>
#include <cassert>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <numeric>
#include <span>
#include <vector>

using u64 = uint64_t;
using V4 = u64 __attribute__((vector_size(32)));     // four u64 in one register: AVX2, or two NEON ops

u64 rng(u64& s) { u64 z = s += 0x9E3779B97F4A7C15; z = (z ^ z >> 30) * 0xBF58476D1CE4E5B9; z = (z ^ z >> 27) * 0x94D049BB133111EB; return z ^ z >> 31; }

// A DAG of artifacts in two flat arrays (CSR). Node v was derived from par[off[v]] .. par[off[v+1]-1],
// and every parent has a smaller number than its child, so 0, 1, 2, ... is a topological order.
struct Dag {
    std::vector<int> off{0}, par;
    std::span<const int> parents(int v) const { return {&par[off[v]], &par[off[v + 1]]}; }
    int n() const { return off.size() - 1; }
};

// each artifact has `deg` parents: three times in four a recent artifact, otherwise a raw source
Dag random_dag(int n, int sources, int deg, int window, u64 seed) {
    Dag g;
    for (int v = 0; v < n; v++) {
        for (int k = 0; v >= sources && k < deg; k++) g.par.push_back(rng(seed) % 4 ? v - 1 - rng(seed) % std::min(v, window) : rng(seed) % sources);
        g.off.push_back(g.par.size());
    }
    return g;
}

// Row v is a bitset over the sources: bit s is set when source s flows into v. One pass in
// topological order ORs each node's parents into it; after that every lineage question is one bit.
// W is the word the OR runs on: u64, or V4 for 256 bits at a time. row[v] says where v's row lives.
template <class W>
double taint(const Dag& g, int sources, const std::vector<int>& row, std::vector<W>& bits) {
    int k = (sources + 8 * sizeof(W) - 1) / (8 * sizeof(W));
    bits.assign(size_t(g.n()) * k, W{});
    for (int s = 0; s < sources; s++) ((u64*)&bits[size_t(row[s]) * k])[s / 64] |= 1ull << s % 64;
    auto t0 = std::chrono::steady_clock::now();
    for (int v = sources; v < g.n(); v++) {
        W* d = &bits[size_t(row[v]) * k];
        for (int p : g.parents(v)) {
            const W* a = &bits[size_t(row[p]) * k];
            for (int i = 0; i < k; i++) d[i] |= a[i];
        }
    }
    return std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
}

bool reaches(const Dag& g, int s, int v, std::vector<int>& mark, int stamp) {   // slow and obvious: walk up from v
    std::vector<int> stack{v};
    while (!stack.empty()) {
        int x = stack.back(); stack.pop_back();
        if (x == s) return true;
        if (x < s || mark[x] == stamp) continue;
        mark[x] = stamp;
        for (int p : g.parents(x)) stack.push_back(p);
    }
    return false;
}

// Iteration 2: a new edge costs only what it changes. Bits only ever turn on, so adding u -> v
// matters only if u carries a bit v lacks. Then v's children are checked the same way, and the wave
// stops wherever nothing is new. Returns how many rows changed.
long link(std::vector<std::vector<int>>& kids, std::vector<u64>& bits, int k, int u, int v) {
    kids[u].push_back(v);
    long changed = 0;
    std::vector<std::pair<int, int>> todo{{u, v}};
    while (!todo.empty()) {
        auto [a, b] = todo.back();
        todo.pop_back();
        u64 *src = &bits[size_t(a) * k], *dst = &bits[size_t(b) * k], fresh = 0;
        for (int i = 0; i < k; i++) fresh |= src[i] & ~dst[i], dst[i] |= src[i];
        if (!fresh) continue;
        changed++;
        for (int c : kids[b]) todo.push_back({b, c});
    }
    return changed;
}

int main() {
    const int n = 1'000'000, S = 1024, k = S / 64;
    Dag g = random_dag(n, S, 2, 200'000, 1);
    std::vector<int> id(n), shuffled(n);
    std::iota(id.begin(), id.end(), 0);
    shuffled = id;
    u64 seed = 2;
    for (int i = n - 1; i > 0; i--) std::swap(shuffled[i], shuffled[rng(seed) % (i + 1)]);

    std::vector<u64> a, c;
    std::vector<V4> b;
    double scalar = taint(g, S, id, a), simd = taint(g, S, id, b), scattered = taint(g, S, shuffled, c);
    for (size_t i = 0; i < a.size(); i++) assert(a[i] == ((u64*)b.data())[i]);
    auto bit = [&](int s, int v) { return a[size_t(v) * k + s / 64] >> s % 64 & 1; };

    std::vector<int> mark(n, -1);
    int yes = 0;
    for (int t = 0; t < 1000; t++) {
        int s = rng(seed) % S, v = S + rng(seed) % (n - S);
        bool r = reaches(g, s, v, mark, t);
        assert(r == bit(s, v));
        yes += r;
    }
    printf("%d artifacts, %zu edges, %d sources: 1000 random (source, artifact) answers match a graph walk (%d yes)\n", n, g.par.size(), S, yes);

    double e = g.par.size() / 1e6;
    printf("one pass: %.0f M edges/s with u64 words, %.0f M edges/s with 256-bit words\n", e / scalar, e / simd);
    printf("same pass with rows stored in random order: %.0f M edges/s (%.1fx slower)\n", e / scattered, scattered / scalar);

    long touched = 0;
    for (int v = 0; v < n; v++) touched += bit(17, v);
    auto t0 = std::chrono::steady_clock::now();
    long hits = 0;
    for (int t = 0; t < 10'000'000; t++) { int s = rng(seed) % S, v = rng(seed) % n; hits += bit(s, v); }
    double ns = std::chrono::duration<double, std::nano>(std::chrono::steady_clock::now() - t0).count() / 1e7;
    printf("source 17 flows into %ld of %d artifacts; any (source, artifact) query is one bit: %.0f ns (%ld of 1e7 random ones true)\n", touched, n, ns, hits);

    std::vector<std::vector<int>> kids(n), extra(n);
    for (int v = S; v < n; v++) for (int p : g.parents(v)) kids[p].push_back(v);
    const int m = 20'000;
    long dead = 0, rows = 0;
    t0 = std::chrono::steady_clock::now();
    for (int j = 0; j < m; j++) {                       // new edges, drawn the way the graph's own edges were
        int v = S + rng(seed) % (n - S), u = rng(seed) % 4 ? v - 1 - rng(seed) % std::min(v, 200'000) : rng(seed) % S;
        long r = link(kids, a, k, u, v);
        dead += !r; rows += r;
        extra[v].push_back(u);
    }
    double per = std::chrono::duration<double, std::micro>(std::chrono::steady_clock::now() - t0).count() / m;
    Dag g2;
    for (int v = 0; v < n; v++) {
        for (int p : g.parents(v)) g2.par.push_back(p);
        for (int p : extra[v]) g2.par.push_back(p);
        g2.off.push_back(g2.par.size());
    }
    double full = taint(g2, S, id, c);
    assert(a == c);
    printf("%d edges added one at a time: bit for bit what a full pass over the new graph gives; %.0f%% changed nothing, %.1f rows changed per edge on average\n",
           m, 100.0 * dead / m, double(rows) / m);
    printf("one new edge: %.0f us; recomputing instead: %.0f ms (%.0fx)\n", per, full * 1e3, full * 1e6 / per);
}
