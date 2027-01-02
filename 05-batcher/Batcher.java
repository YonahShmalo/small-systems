import java.util.*;
import java.util.concurrent.*;

public class Batcher {
    sealed interface Msg permits Req, Stop {}
    record Req(int id, long arrive, int len, CompletableFuture<Long> done) implements Msg {}
    record Stop() implements Msg {}
    record Stats(long steps, long tokens, long[] latency) {}
    enum Policy { STATIC, FIFO, LEAST }

    static final class Seq {
        final Req r; int left;
        Seq(Req r) { this.r = r; left = r.len(); }
    }

    // One thread owns every field below. Requests come in through `in` and leave through their
    // future; those two handoffs are the only places threads meet, so nothing here needs a lock.
    // The clock is the decode step: one step gives one token to every live sequence.
    static long[] engine(BlockingQueue<Msg> in, int B, Policy p) throws InterruptedException {
        var wait = new PriorityQueue<Req>(Comparator.comparingLong(Req::arrive).thenComparingInt(Req::id));
        for (boolean open = true; open; )
            switch (in.take()) {
                case Req r -> wait.add(r);
                case Stop s -> open = false;
            }
        var live = new ArrayList<Seq>();
        long now = 0, steps = 0, tokens = 0;
        while (!wait.isEmpty() || !live.isEmpty()) {
            if (p != Policy.STATIC || live.isEmpty())       // static: admit only between batches
                while ((p == Policy.LEAST || live.size() < B) && !wait.isEmpty() && wait.peek().arrive() <= now) live.add(new Seq(wait.poll()));
            if (live.isEmpty()) { now = wait.peek().arrive(); continue; }
            now++; steps++;
            // Iteration 2: nobody knows how long a request will run, but with heavy tails the past predicts
            // the future: one that has already produced many tokens probably has many more to go. So LEAST
            // admits everyone and each step runs the B sequences that have received the fewest tokens.
            // The others are parked, which in a real server means keeping their KV pages (see pages).
            if (p == Policy.LEAST) live.sort(Comparator.comparingInt((Seq s) -> s.r.len() - s.left).thenComparingInt(s -> s.r.id()));
            for (var s : live.subList(0, Math.min(B, live.size()))) if (s.left > 0) { s.left--; tokens++; }
            long t = now;
            if (p != Policy.STATIC) live.removeIf(s -> s.left == 0 && s.r.done().complete(t));
            else if (live.stream().allMatch(s -> s.left == 0)) { live.forEach(s -> s.r.done().complete(t)); live.clear(); }
        }
        return new long[]{steps, tokens};
    }

    // Each request is a virtual thread that blocks on its future: 20,000 parked threads cost almost nothing.
    static Stats run(long[] arrive, int[] len, int B, Policy p) throws Exception {
        var in = new LinkedBlockingQueue<Msg>();
        var sent = new CountDownLatch(len.length);
        try (var ex = Executors.newVirtualThreadPerTaskExecutor()) {
            var fs = new ArrayList<Future<Long>>();
            for (int i = 0; i < len.length; i++) {
                var r = new Req(i, arrive[i], len[i], new CompletableFuture<>());
                fs.add(ex.submit(() -> { in.put(r); sent.countDown(); return r.done().get() - r.arrive(); }));
            }
            sent.await();
            in.put(new Stop());
            long[] e = engine(in, B, p);
            long[] lat = new long[len.length];
            for (int i = 0; i < lat.length; i++) lat[i] = fs.get(i).get();
            return new Stats(e[0], e[1], lat);
        }
    }

    public static void main(String[] a) throws Exception {
        int n = 20_000, B = 32;
        var r = new Random(1);
        int[] len = new int[n];
        long total = 0;
        for (int i = 0; i < n; i++) total += len[i] = (int) Math.min(2048, 8 / Math.pow(1 - r.nextDouble(), 1 / 1.3));   // heavy tail
        System.out.printf("%d requests, %d tokens, lengths 8 to %d, median %d%n", n, total, Arrays.stream(len).max().getAsInt(), Arrays.stream(len).sorted().toArray()[n / 2]);

        for (double load : new double[]{0, 0.05, 0.8, 0.95, 1.0, 1.05}) {   // 0: everything waiting at step 0
            long[] arrive = new long[n];
            double t = 0;
            if (load > 0) for (int i = 0; i < n; i++) arrive[i] = (long) (t += -Math.log(1 - r.nextDouble()) * total / n / B / load);
            for (Policy p : Policy.values()) {
                Stats s = run(arrive, len, B, p);
                assert s.tokens() == total;
                for (int i = 0; i < n; i++) assert s.latency()[i] >= len[i];
                long[] l = s.latency().clone();
                Arrays.sort(l);
                if (p != Policy.LEAST && load < 0.9) System.out.printf("load %.2f %-10s %5.1f%% of slots used, latency p50 %7d p99 %7d steps%n", load,
                        p == Policy.FIFO ? "continuous" : "static", 100.0 * s.tokens() / s.steps() / B, l[n / 2], l[n * 99 / 100]);
                if (p != Policy.STATIC && load >= 0.8) System.out.printf("load %.2f %-18s mean latency %6.0f, p50 %5d, p99 %6d, slowest %6d steps%n", load,
                        p == Policy.FIFO ? "first come" : "least served first", Arrays.stream(l).average().getAsDouble(), l[n / 2], l[n * 99 / 100], l[n - 1]);
            }
        }
    }
}
