#include <algorithm>
#include <cassert>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <map>
#include <queue>
#include <sstream>
#include <string>
#include <unordered_map>
#include <vector>

using u64 = uint64_t;
using Words = std::vector<std::pair<std::vector<int>, long>>;      // symbols, frequency
u64 K(int a, int b) { return u64(a) << 32 | unsigned(b); }

// Hash map in two flat arrays: linear probing, keys never removed. Growing moves each value
// (for a vector that is three pointers, not its contents) instead of copying it.
template <class V>
struct Map {
    static constexpr u64 NONE = ~0ull;
    std::vector<u64> key = std::vector<u64>(16, NONE);
    std::vector<V> val = std::vector<V>(16);
    size_t n = 0;
    V& operator[](u64 k) {
        if (2 * n >= key.size()) {
            Map m;
            m.key.assign(2 * key.size(), NONE);
            m.val.resize(2 * key.size());
            for (size_t i = 0; i < key.size(); i++) if (key[i] != NONE) m[key[i]] = std::move(val[i]);
            *this = std::move(m);
        }
        size_t i = (k * 0x9E3779B97F4A7C15 >> 32) & (key.size() - 1);
        while (key[i] != NONE && key[i] != k) i = (i + 1) & (key.size() - 1);
        if (key[i] == NONE) key[i] = k, n++;
        return val[i];
    }
};

// The corpus is one flat array of symbols; prev/next link the live ones inside each word.
// A merge visits only the places its pair occurs and fixes the counts of the two neighbouring
// pairs. Nothing is ever recounted. Stale heap entries and stale positions are skipped when met.
std::vector<u64> train(const Words& ws, int merges, long* tokens = nullptr) {
    std::vector<int> sym, prev, next;
    std::vector<long> w;
    Map<long> cnt;
    Map<std::vector<int>> where;
    std::priority_queue<std::pair<long, u64>> heap;                // (count, ~pair): ties go to the smaller pair
    for (auto& [s, f] : ws)
        for (size_t i = 0; i < s.size(); i++) {
            int at = sym.size();
            sym.push_back(s[i]); w.push_back(f);
            prev.push_back(i ? at - 1 : -1); next.push_back(i + 1 < s.size() ? at + 1 : -1);
            if (i + 1 < s.size()) cnt[K(s[i], s[i + 1])] += f, where[K(s[i], s[i + 1])].push_back(at);
        }
    for (size_t i = 0; i < cnt.key.size(); i++) if (cnt.key[i] != cnt.NONE) heap.push({cnt.val[i], ~cnt.key[i]});
    auto add = [&](u64 k, long f, int at) { cnt[k] += f; where[k].push_back(at); heap.push({cnt[k], ~k}); };

    std::vector<u64> out;
    while ((int)out.size() < merges && !heap.empty()) {
        auto [c, nk] = heap.top();
        heap.pop();
        u64 k = ~nk;
        if (long now = cnt[k]; now != c) { if (now > 0) heap.push({now, nk}); continue; }
        if (c < 2) break;
        int a = k >> 32, b = int(k), z = 256 + out.size();
        out.push_back(k);
        auto at = std::move(where[k]);
        std::sort(at.begin(), at.end());                           // left to right, so "aaa" merges as (aa)a
        for (int i : at) {
            int j = sym[i] == a ? next[i] : -1;
            if (j < 0 || sym[j] != b) continue;                    // this occurrence is already gone
            long f = w[i];
            int p = prev[i], n = next[j];
            cnt[k] -= f;
            if (p >= 0) cnt[K(sym[p], a)] -= f, add(K(sym[p], z), f, p);
            if (n >= 0) cnt[K(b, sym[n])] -= f, add(K(z, sym[n]), f, i);
            sym[i] = z; sym[j] = -1; next[i] = n;
            if (n >= 0) prev[n] = i;
        }
    }
    if (tokens) for (size_t i = 0; i < sym.size(); i++) if (sym[i] >= 0) *tokens += w[i];
    return out;
}

std::vector<u64> naive(Words ws, int merges) {                      // the textbook: recount everything, every merge
    std::vector<u64> out;
    while ((int)out.size() < merges) {
        std::unordered_map<u64, long> cnt;
        for (auto& [s, f] : ws) for (size_t i = 0; i + 1 < s.size(); i++) cnt[K(s[i], s[i + 1])] += f;
        u64 best = 0;
        long c = 1;
        for (auto [k, v] : cnt) if (v > c || (v == c && k < best)) best = k, c = v;
        if (c < 2) break;
        int a = best >> 32, b = int(best), z = 256 + out.size();
        out.push_back(best);
        for (auto& [s, f] : ws) {
            size_t o = 0;
            for (size_t i = 0; i < s.size(); i++)
                if (i + 1 < s.size() && s[i] == a && s[i + 1] == b) s[o++] = z, i++; else s[o++] = s[i];
            s.resize(o);
        }
    }
    return out;
}

// Iteration 2: the encoder replays the training. Training fixed an order of merges; a pair's rank
// is its place in that order. To encode a word, keep merging its lowest-ranked pair until no pair
// has a rank. On the training text this must arrive at the trainer's own final state, token for
// token. Text is skewed, so remembering whole words answers most lookups without any merging.
struct Encoder {
    Map<int> rank;                                                  // pair -> 1 + index of its merge, 0 if none
    std::vector<std::string> vocab;                                 // token -> the bytes it stands for
    std::unordered_map<std::string, std::vector<int>> cache;
    long hits = 0;
    explicit Encoder(const std::vector<u64>& merges) {
        for (int c = 0; c < 256; c++) vocab.push_back(std::string(1, char(c)));
        for (u64 k : merges) rank[k] = vocab.size() - 255, vocab.push_back(vocab[k >> 32] + vocab[unsigned(k)]);
    }
    const std::vector<int>& word(const std::string& w) {
        auto [it, fresh] = cache.try_emplace(w);
        std::vector<int>& s = it->second;
        if (!fresh) return hits++, s;
        for (unsigned char c : w) s.push_back(c);
        for (;;) {
            int best = 0, a = 0, b = 0;
            for (size_t i = 0; i + 1 < s.size(); i++)
                if (int r = rank[K(s[i], s[i + 1])]; r && (!best || r < best)) best = r, a = s[i], b = s[i + 1];
            if (!best) return s;
            size_t o = 0;
            for (size_t i = 0; i < s.size(); i++)
                if (i + 1 < s.size() && s[i] == a && s[i + 1] == b) s[o++] = 255 + best, i++; else s[o++] = s[i];
            s.resize(o);
        }
    }
};

template <class F> double secs(F f) {
    auto t0 = std::chrono::steady_clock::now();
    f();
    return std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
}

int main(int argc, char** argv) {
    assert(argc == 2);
    std::ifstream in(argv[1]);
    std::map<std::string, long> count;
    long bytes = 0;
    std::vector<std::string> text;
    for (std::string s; in >> s; bytes += s.size()) count[s]++, text.push_back(s);
    Words ws;
    for (auto& [s, f] : count) ws.push_back({std::vector<int>(s.begin(), s.end()), f});
    for (auto& [s, f] : ws) for (int& x : s) x &= 255;

    Words tricky{{{'a', 'a', 'a', 'a', 'a'}, 3}, {{'a', 'b', 'a', 'b', 'a'}, 2}, {{'b', 'a', 'a', 'b'}, 2}};
    assert(train(tricky, 50) == naive(tricky, 50));

    std::vector<u64> x, y;
    double fast = secs([&] { x = train(ws, 2000); }), slow = secs([&] { y = naive(ws, 2000); });
    assert(x == y);
    printf("%ld bytes, %zu distinct words: 2000 merges identical to the naive trainer, merge for merge\n", bytes, ws.size());
    printf("incremental %.3f s, naive %.2f s: %.0fx faster\n", fast, slow, slow / fast);

    long tokens = 0;
    double t = secs([&] { x = train(ws, 20000, &tokens); });
    printf("%zu merges in %.2f s (%.0f merges/s); corpus is now %ld tokens, %.2f bytes per token\n", x.size(), t, x.size() / t, tokens, double(bytes) / tokens);

    Encoder enc(x);
    long again = 0;
    for (auto& [w, f] : count) {
        std::string back;
        for (int tok : enc.word(w)) back += enc.vocab[tok];
        assert(back == w);
        again += f * enc.word(w).size();
    }
    assert(again == tokens);
    printf("encoder on the training text: %ld tokens, exactly the trainer's final state; every one of %zu words decodes back to itself\n", again, count.size());
    long out = 0;
    enc.cache.clear(), enc.hits = 0;
    double cached = secs([&] { for (auto& w : text) out += enc.word(w).size(); });
    double hit = 100.0 * enc.hits / text.size();
    double cold = secs([&] { for (auto& w : text) enc.cache.clear(), out += enc.word(w).size(); });
    assert(out == 2 * tokens);
    printf("%zu words in order: %.0f MB/s with the word cache (%.0f%% of lookups hit it), %.1f MB/s without\n", text.size(), bytes / 1e6 / cached, hit, bytes / 1e6 / cold);
}
