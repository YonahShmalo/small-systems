#include <cassert>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <utility>
#include <vector>

constexpr int B = 16;                           // tokens per block

struct Pool {                                   // one slab of KV memory cut into fixed blocks
    int d;                                      // floats per token
    std::vector<float> mem;
    std::vector<int> refs, free;
    Pool(int n, int d) : d(d), mem(size_t(n) * B * d), refs(n) { for (int b = n; b--;) free.push_back(b); }
    float* at(int b) { return &mem[size_t(b) * B * d]; }
};

// Owns one reference to a block. Copying shares the block, moving hands it over, and the
// destructor returns it to the pool when the last reference goes: nobody ever calls free.
struct Ref {
    Pool* p = nullptr;
    int b = -1;
    explicit Ref(Pool& q) : p(&q), b(q.free.back()) { q.free.pop_back(); q.refs[b] = 1; }
    Ref(const Ref& o) : p(o.p), b(o.b) { ++p->refs[b]; }
    Ref(Ref&& o) noexcept : p(std::exchange(o.p, nullptr)), b(o.b) {}
    Ref& operator=(Ref o) noexcept { std::swap(p, o.p); std::swap(b, o.b); return *this; }
    ~Ref() { if (p && --p->refs[b] == 0) p->free.push_back(b); }
    bool shared() const { return p->refs[b] > 1; }
};

struct Seq {                                    // a sequence's cache: a page table of blocks
    Pool* pool;
    std::vector<Ref> blocks;
    int n = 0;
    explicit Seq(Pool& p) : pool(&p) {}
    // Forking is the copy constructor: it copies the page table and no KV data.
    void push(const float* kv) {
        int i = n++ % B, d = pool->d;
        if (i == 0) blocks.emplace_back(*pool);
        else if (blocks.back().shared()) {      // copy-on-write: only the half-filled last block
            Ref c(*pool);
            memcpy(pool->at(c.b), pool->at(blocks.back().b), sizeof(float) * i * d);
            blocks.back() = std::move(c);
        }
        memcpy(pool->at(blocks.back().b) + i * d, kv, sizeof(float) * d);
    }
    const float* at(int i) const { return pool->at(blocks[i / B].b) + (i % B) * pool->d; }
};

int main() {
    const int d = 64, prompt = 1000, forks = 64, gen = 50, total = 8192;
    Pool pool(total, d);
    std::vector<float> kv(d);
    auto fill = [&](float x) { for (auto& v : kv) v = x; return kv.data(); };
    {
        Seq root(pool);
        for (int i = 0; i < prompt; i++) root.push(fill(i));
        std::vector<Seq> fs(forks, root);       // 64 continuations of one prompt
        for (int f = 0; f < forks; f++)
            for (int i = 0; i < gen; i++) fs[f].push(fill(1e6 * (f + 1) + i));
        for (int f = 0; f < forks; f++)
            for (int i = 0; i < prompt + gen; i++)
                assert(fs[f].at(i)[d - 1] == (i < prompt ? i : 1e6f * (f + 1) + (i - prompt)));
        for (int i = 0; i < prompt; i++) assert(root.at(i)[0] == i);
        int used = total - pool.free.size(), flat = (forks + 1) * ((prompt + gen + B - 1) / B);
        printf("%d forks of a %d-token prompt, %d new tokens each: %d blocks instead of %d (%.0f%% saved), every token reads back right\n",
               forks, prompt, gen, used, flat, 100.0 * (flat - used) / flat);
    }
    assert((int)pool.free.size() == total);
    printf("all sequences destroyed: %zu of %d blocks back in the pool\n", pool.free.size(), total);

    auto t0 = std::chrono::steady_clock::now();
    const int reps = 200, len = 4096;
    for (int r = 0; r < reps; r++) {
        Seq s(pool);
        for (int i = 0; i < len; i++) s.push(kv.data());
    }
    double ns = std::chrono::duration<double, std::nano>(std::chrono::steady_clock::now() - t0).count() / (reps * len);
    Seq s(pool);
    for (int i = 0; i < len; i++) s.push(kv.data());
    t0 = std::chrono::steady_clock::now();
    size_t tables = 0;
    for (int r = 0; r < 100000; r++) { Seq f = s; tables += f.blocks.size(); }
    double fork = std::chrono::duration<double, std::nano>(std::chrono::steady_clock::now() - t0).count() / 100000;
    printf("push %.0f ns per token (%d floats); fork of a %d-token sequence %.0f ns: a page table of %zu entries, 0 KV bytes\n", ns, d, len, fork, tables / 100000);
}
