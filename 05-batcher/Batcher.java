import java.util.*;
import java.util.concurrent.*;

public class Batcher {
    sealed interface Msg permits Req, Stop {}
    record Req(int id, long arrive, int len, CompletableFuture<Long> done) implements Msg {}
    record Stop() implements Msg {}
    record Stats(long steps, long tokens, long[] latency) {}

    static final class Seq {
        final Req r; int left;
        Seq(Req r) { this.r = r; left = r.len(); }
    }

    // One thread owns every field below. Requests come in through `in` and leave through their
    // future; those two handoffs are the only places threads meet, so nothing here needs a lock.
    // The clock is the decode step: one step gives one token to every live sequence.
    static long[] engine(BlockingQueue<Msg> in, int B, boolean continuous) throws InterruptedException {
        var wait = new PriorityQueue<Req>(Comparator.comparingLong(Req::arrive).thenComparingInt(Req::id));
        for (boolean open = true; open; )
            switch (in.take()) {
                case Req r -> wait.add(r);
                case Stop s -> open = false;
            }
        var live = new ArrayList<Seq>();
        long now = 0, steps = 0, tokens = 0;
        while (!wait.isEmpty() || !live.isEmpty()) {
            if (continuous || live.isEmpty())               // static: admit only between batches
                while (live.size() < B && !wait.isEmpty() && wait.peek().arrive() <= now) live.add(new Seq(wait.poll()));
            if (live.isEmpty()) { now = wait.peek().arrive(); continue; }
            now++; steps++;
            for (var s : live) if (s.left > 0) { s.left--; tokens++; }
            long t = now;
            if (continuous) live.removeIf(s -> s.left == 0 && s.r.done().complete(t));
            else if (live.stream().allMatch(s -> s.left == 0)) { live.forEach(s -> s.r.done().complete(t)); live.clear(); }
        }
        return new long[]{steps, tokens};
    }

    // Each request is a virtual thread that blocks on its future: 20,000 parked threads cost almost nothing.
    static Stats run(long[] arrive, int[] len, int B, boolean continuous) throws Exception {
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
            long[] e = engine(in, B, continuous);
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

        for (double load : new double[]{0, 0.05, 0.8}) {    // 0: everything waiting at step 0
            long[] arrive = new long[n];
            double t = 0;
            if (load > 0) for (int i = 0; i < n; i++) arrive[i] = (long) (t += -Math.log(1 - r.nextDouble()) * total / n / B / load);
            for (boolean continuous : new boolean[]{false, true}) {
                Stats s = run(arrive, len, B, continuous);
                assert s.tokens() == total;
                for (int i = 0; i < n; i++) assert s.latency()[i] >= len[i];
                long[] l = s.latency().clone();
                Arrays.sort(l);
                System.out.printf("load %.2f %-10s %5.1f%% of slots used, latency p50 %7d p99 %7d steps%n", load,
                        continuous ? "continuous" : "static", 100.0 * s.tokens() / s.steps() / B, l[n / 2], l[n * 99 / 100]);
            }
        }
    }
}
