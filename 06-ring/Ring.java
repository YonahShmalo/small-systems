import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;

public class Ring {
    static final VarHandle C = MethodHandles.arrayElementVarHandle(long[].class);
    final long[] buf, c = new long[32];
    final int mask, H, T;                       // c[H]: next slot to read, c[T]: next slot to write
    final boolean ordered;

    // gap = 16 puts the two counters 128 bytes apart so the two threads never share a cache line
    Ring(int size, int gap, boolean ordered) { buf = new long[size]; mask = size - 1; H = 8; T = 8 + gap; this.ordered = ordered; }

    // One producer, one consumer. Each counter has a single writer, so no compare-and-swap is needed.
    // The only cross-thread guarantee is one edge per side: setRelease(T) happens before the
    // consumer's getAcquire(T) that sees it, and that edge also publishes the plain write to buf.
    boolean offer(long x) {
        long t = (long) C.get(c, T);
        if (t - (ordered ? (long) C.getAcquire(c, H) : (long) C.get(c, H)) == buf.length) return false;
        buf[(int) t & mask] = x;
        if (ordered) C.setRelease(c, T, t + 1); else C.set(c, T, t + 1);
        return true;
    }

    long poll() {                               // -1 when empty; payloads are non-negative
        long h = (long) C.get(c, H);
        if (h == (ordered ? (long) C.getAcquire(c, T) : (long) C.get(c, T))) return -1;
        long x = buf[(int) h & mask];
        if (ordered) C.setRelease(c, H, h + 1); else C.set(c, H, h + 1);
        return x;
    }

    // Iteration 2: don't look at the other side's counter until you must. Each thread keeps a private
    // copy of the other's counter next to its own and reads the real one only when the copy says
    // full (or empty). The copy can be behind but never ahead, so the worst it does is make us look.
    static final class Lazy extends Ring {
        Lazy(int size) { super(size, 16, true); }
        @Override boolean offer(long x) {
            long t = (long) C.get(c, T);
            if (t - c[T + 1] == buf.length && t - (c[T + 1] = (long) C.getAcquire(c, H)) == buf.length) return false;
            buf[(int) t & mask] = x;
            C.setRelease(c, T, t + 1);
            return true;
        }
        @Override long poll() {
            long h = (long) C.get(c, H);
            if (h == c[H - 1] && h == (c[H - 1] = (long) C.getAcquire(c, T))) return -1;
            long x = buf[(int) h & mask];
            C.setRelease(c, H, h + 1);
            return x;
        }
    }

    // send 0 .. n-1; the consumer demands them in order, so a lost, repeated or reordered message fails
    static double check(Ring r, long n, long limitMs) throws InterruptedException {
        long[] bad = {0}, seen = {0};
        var consumer = new Thread(() -> {
            for (long want = 0; want < n; want++) {
                long x;
                while ((x = r.poll()) < 0) Thread.onSpinWait();
                if (x != want) bad[0]++;
                seen[0] = want + 1;
            }
        });
        var producer = new Thread(() -> { for (long i = 0; i < n; i++) while (!r.offer(i)) Thread.onSpinWait(); });
        consumer.setDaemon(true); producer.setDaemon(true);
        long t0 = System.nanoTime();
        consumer.start(); producer.start();
        consumer.join(limitMs);
        if (consumer.isAlive()) return -seen[0] - 1;    // stuck: report how far it got
        assert bad[0] == 0;
        return n / ((System.nanoTime() - t0) / 1e9);
    }

    public static void main(String[] a) throws Exception {
        long n = 200_000_000L;
        check(new Ring(1 << 16, 16, true), 50_000_000, 60_000);      // warm up the JIT
        double[] far = new double[5], near = new double[5], lazy = new double[5];   // alternate; report medians
        for (int i = 0; i < 5; i++) {
            far[i] = check(new Ring(1 << 16, 16, true), n, 600_000);
            near[i] = check(new Ring(1 << 16, 1, true), n, 600_000);
            lazy[i] = check(new Lazy(1 << 16), n, 600_000);
        }
        Arrays.sort(far); Arrays.sort(near); Arrays.sort(lazy);
        System.out.printf("ring: %d messages checked in order, 0 lost or reordered%n", 10 * n);
        System.out.printf("median of 5 runs: %.0f M msgs/s with the counters 128 bytes apart, %.0f M msgs/s on one cache line%n", far[2] / 1e6, near[2] / 1e6);

        var q = new ArrayBlockingQueue<Long>(1 << 16);
        long m = 20_000_000, t0 = System.nanoTime();
        var p = new Thread(() -> { try { for (long i = 0; i < m; i++) q.put(i); } catch (InterruptedException e) {} });
        p.start();
        for (long i = 0; i < m; i++) assert q.take() == i;
        System.out.printf("ArrayBlockingQueue<Long>: %.0f M msgs/s%n", m / ((System.nanoTime() - t0) / 1e9) / 1e6);

        System.out.printf("each side caching the other's counter: %.0f M msgs/s (median of 5), another %d messages checked in order%n", lazy[2] / 1e6, 5 * n);

        double d = check(new Ring(1 << 16, 16, false), n, 20_000);   // same code, ordering removed
        System.out.println(d < 0 ? "without acquire/release: consumer stuck after " + (long) (-d - 1) + " messages"
                                 : "without acquire/release: passed on this machine, which proves nothing");
        System.exit(0);
    }
}
