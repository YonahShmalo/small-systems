import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongConsumer;

public class Shards {
    record Loc(int shard, long off) {}

    static long mix(long x, long k) {
        x += k * 0x9E3779B97F4A7C15L;
        x = (x ^ x >>> 30) * 0xBF58476D1CE4E5B9L;
        x = (x ^ x >>> 27) * 0x94D049BB133111EBL;
        return x ^ x >>> 31;
    }

    // A Feistel round (l, r) -> (r, l ^ f(r)) is invertible for any f, so four rounds are a bijection on
    // 2b-bit numbers. Re-applying it until the result lands below n keeps it a bijection on [0, n).
    static long perm(long i, long n, long seed) {
        int b = (65 - Long.numberOfLeadingZeros(n - 1)) / 2;
        long m = (1L << b) - 1;
        do {
            long l = i >>> b, r = i & m;
            for (int k = 0; k < 4; k++) { long t = l ^ mix(r, seed + k) & m; l = r; r = t; }
            i = l << b | r;
        } while (i >= n);
        return i;
    }

    // Iteration 2: run the rounds backwards and perm has an inverse, the position at which sample g
    // is served. "Have we already trained on g this epoch?" is then at(g) < cursor: the set of seen
    // samples, however large, is the cursor itself. If a shard is pulled mid-epoch, the same test
    // says which of its samples had already gone out, with no log to search.
    static long at(long g, long n, long seed) {
        int b = (65 - Long.numberOfLeadingZeros(n - 1)) / 2;
        long m = (1L << b) - 1;
        do {
            long l = g >>> b, r = g & m;
            for (int k = 3; k >= 0; k--) { long t = r ^ mix(l, seed + k) & m; r = l; l = t; }
            g = l << b | r;
        } while (g >= n);
        return g;
    }

    static Loc locate(long[] start, long g) {
        int s = Arrays.binarySearch(start, g);
        if (s < 0) s = -s - 2;
        return new Loc(s, g - start[s]);
    }

    static long read(long[] start, Loc x) throws InterruptedException {
        Thread.sleep(1);                                    // stands in for one GET from object storage
        return start[x.shard()] + x.off();
    }

    // Position i of the epoch is sample perm(i). Worker j fetches positions j, j + w, ... into its own
    // small queue; the consumer takes them in position order, so one integer is enough to resume.
    static void load(long[] start, long seed, long from, int w, LongConsumer out) throws Exception {
        long n = start[start.length - 1];
        try (var ex = Executors.newVirtualThreadPerTaskExecutor()) {
            var qs = new ArrayList<BlockingQueue<Long>>();
            for (int j = 0; j < w; j++) {
                var q = new ArrayBlockingQueue<Long>(4);
                qs.add(q);
                long i0 = from + Math.floorMod(j - from, w);
                ex.submit(() -> {
                    for (long i = i0; i < n; i += w) q.put(read(start, locate(start, perm(i, n, seed))));
                    return null;
                });
            }
            for (long i = from; i < n; i++) out.accept(qs.get((int) (i % w)).take());
        }
    }

    static long[] zipf(int shards, long n) {                // shard s holds about n / (s + 1) / H samples
        double h = 0;
        for (int s = 1; s <= shards; s++) h += 1.0 / s;
        long[] start = new long[shards + 1];
        for (int s = 0; s < shards; s++) start[s + 1] = start[s] + Math.max(1, Math.round(n / h / (s + 1)));
        return start;
    }

    public static void main(String[] a) throws Exception {
        for (long n : new long[]{1, 2, 3, 10, 1000, 65536, 1_000_003}) {
            var seen = new BitSet();
            for (long i = 0; i < n; i++) seen.set((int) perm(i, n, 42));
            assert seen.cardinality() == n : n;
        }
        System.out.println("perm is a bijection on [0, n) for 7 sizes up to 1,000,003");

        long[] start = zipf(64, 200_000);
        long n = start[64];
        int w = 1000;
        var got = new ArrayList<Long>();
        long t0 = System.nanoTime();
        load(start, 7, 0, w, got::add);
        double sec = (System.nanoTime() - t0) / 1e9;
        var sorted = new ArrayList<>(got);
        Collections.sort(sorted);
        for (int i = 0; i < n; i++) assert sorted.get(i) == i;
        System.out.printf("%d samples in 64 skewed shards, %d virtual threads, 1 ms per read: %.0f samples/s, each exactly once%n", n, w, n / sec);

        var tail = new ArrayList<Long>();
        load(start, 7, n - 5000, w, tail::add);
        assert tail.equals(got.subList((int) n - 5000, (int) n));
        System.out.println("restart at position " + (n - 5000) + " replays the same last 5000 samples in the same order");

        double share = (double) start[1] / n, lo = 1, hi = 0;
        int[] big = new int[16], all = new int[16];
        for (int i = 0; i < n; i++) { all[i % 16]++; if (got.get(i) < start[1]) big[i % 16]++; }
        for (int j = 0; j < 16; j++) { lo = Math.min(lo, (double) big[j] / all[j]); hi = Math.max(hi, (double) big[j] / all[j]); }
        System.out.printf("the largest shard holds %.1f%% of the data; each of 16 workers draws %.1f%% to %.1f%% from it%n", 100 * share, 100 * lo, 100 * hi);

        long x = 0, reps = 20_000_000, N = 1_000_000_000L;
        for (int rep = 0; rep < 2; rep++) {                 // first pass warms up the JIT
            t0 = System.nanoTime();
            for (long i = 0; i < reps; i++) x += perm(i, N, 1);
        }
        assert x != 0;
        System.out.printf("n = 1e9: %.0f ns per shuffled index, 0 bytes of index%n", (System.nanoTime() - t0) / (double) reps);

        for (long k : new long[]{1, 2, 3, 10, 1000, 65536, 1_000_003})
            for (long i = 0; i < k; i++) assert at(perm(i, k, 42), k, 42) == i : k;
        long cursor = 123_456, out = 0, logged = 0;         // shard 3 is pulled after 123,456 samples
        for (long g = start[3]; g < start[4]; g++) if (at(g, n, 7) < cursor) out++;
        for (int i = 0; i < cursor; i++) if (got.get(i) >= start[3] && got.get(i) < start[4]) logged++;
        assert out == logged;
        System.out.printf("inverse checked on 7 sizes; shard 3 pulled at position %d: %d of its %d samples had gone out, the same %d the loader's own output shows%n", cursor, out, start[4] - start[3], logged);
        for (int rep = 0; rep < 2; rep++) {
            t0 = System.nanoTime();
            for (long g = 0; g < reps; g++) x += at(g, N, 1);
        }
        System.out.printf("n = 1e9: \"seen this epoch?\" costs %.0f ns and one long, where a bitmap would be 125 MB%n", (System.nanoTime() - t0) / (double) reps);
    }
}
