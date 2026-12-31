package app.ultrazoom.sr.core;

import java.util.concurrent.atomic.AtomicInteger;

/** Minimal parallel-for with dynamic scheduling. */
public final class Par {
    public interface Body { void run(int i) throws Exception; }
    public static int threads = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));

    public static void range(final int a, final int b, final Body body) { range(a, b, threads, body); }

    public static void range(final int a, final int b, int nt, final Body body) {
        if (b <= a) return;
        nt = Math.max(1, Math.min(nt, b - a));
        final AtomicInteger next = new AtomicInteger(a);
        final Throwable[] err = new Throwable[1];
        Runnable r = new Runnable() {
            public void run() {
                try {
                    for (;;) {
                        int i = next.getAndIncrement();
                        if (i >= b || err[0] != null) return;
                        body.run(i);
                    }
                } catch (Throwable t) { err[0] = t; }
            }
        };
        Thread[] th = new Thread[nt - 1];
        for (int i = 0; i < th.length; i++) { th[i] = new Thread(r, "uz-par"); th[i].start(); }
        r.run();
        for (Thread t : th) { try { t.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
        if (err[0] != null) throw new RuntimeException(err[0]);
    }
}
