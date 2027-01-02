#include <cassert>
#include <chrono>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <deque>
#include <span>
#include <unordered_map>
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

using u64 = uint64_t;
u64 mix(u64 h, u64 x) { h = (h ^ x) * 0x9E3779B97F4A7C15; h = (h ^ h >> 32) * 0xBF58476D1CE4E5B9; return h ^ h >> 29; }

// Iteration 2: equal prefixes find each other. A full block is named by the hash of every token up
// to its end, so one name stands for a whole prefix. A new prompt is hashed block by block and adopts
// each block the cache already knows; the model runs only from the first miss. Two requests that
// never met share memory. The cache holds a Ref, so a cached block lives until trim() lets it go.
struct Cache {
    std::unordered_map<u64, Ref> known;
    int prefill(Seq& s, std::span<const int> toks) {            // returns the tokens that had to be computed
        u64 h = 0;
        size_t i = 0;
        for (; i + B <= toks.size(); i += B) {
            u64 g = h;
            for (int t : toks.subspan(i, B)) g = mix(g, t);
            auto it = known.find(g);
            if (it == known.end()) break;
            s.blocks.push_back(it->second); s.n += B; h = g;
        }
        int adopted = i;
        std::vector<float> kv(s.pool->d);
        for (; i < toks.size(); i++) {
            h = mix(h, toks[i]);
            for (auto& v : kv) v = h % 1000003;                 // stands in for the model: depends on the whole prefix
            s.push(kv.data());
            if (s.n % B == 0) known.try_emplace(h, s.blocks.back());
        }
        return toks.size() - adopted;
    }
    void trim() { std::erase_if(known, [](auto& e) { return !e.second.shared(); }); }   // drop what no request is using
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

    Cache cache;
    u64 seed = 1;
    auto rnd = [&] { return seed = mix(seed, 0x2545F4914F6CDD1D); };
    std::vector<std::vector<int>> systems(4);                   // four system prompts of 1000 tokens
    for (auto& p : systems) for (int i = 0; i < 1000; i++) p.push_back(rnd() % 50000);
    std::deque<Seq> live;                                       // 16 requests in flight
    long all = 0, computed = 0, trims = 0;
    for (int r = 0; r < 1000; r++) {
        auto toks = systems[rnd() % 4];
        for (int i = 0, m = 50 + rnd() % 150; i < m; i++) toks.push_back(rnd() % 50000);
        if (pool.free.size() < 256) cache.trim(), trims++;
        live.emplace_back(pool);
        computed += cache.prefill(live.back(), toks);
        all += toks.size();
        u64 h = 0;
        for (size_t i = 0; i < toks.size(); i++) assert(live.back().at(i)[d - 1] == float((h = mix(h, toks[i])) % 1000003));
        if (live.size() > 16) live.pop_front();
    }
    printf("1000 prompts over 4 system prompts: the model computed %ld of %ld tokens, %.0f%% were adopted from blocks other requests left; every token reads back right\n",
           computed, all, 100.0 * (all - computed) / all);
    live.clear();
    size_t kept = cache.known.size();
    cache.trim();
    assert(cache.known.empty() && pool.free.size() + s.blocks.size() == size_t(total));
    printf("cache trimmed %ld times under pressure; at the end %zu cached blocks were released and the pool is whole again\n", trims, kept);
}
