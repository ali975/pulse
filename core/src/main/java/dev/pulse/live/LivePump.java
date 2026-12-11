package dev.pulse.live;

/**
 * Keeps the game window alive during long live loads.
 *
 * <p>Loading runs on the game thread, which on the client is also the thread that owns the window. A load of
 * large mods takes tens of seconds; if the window does not process its events for that long, Windows marks it
 * "Not responding" and may close it. Long-running steps call {@link #tick()} between units of work; the client
 * installs a hook that processes window events (and redraws the loading screen) at most every 50 ms.
 */
public final class LivePump {
    private static volatile Runnable hook;
    private static long last;
    private static boolean inside;

    private LivePump() {
    }

    public static void install(Runnable pump) {
        hook = pump;
    }

    /** Cheap to call often; only does work when enough time has passed. Game thread only. */
    public static void tick() {
        Runnable h = hook;
        if (h == null || inside) return;
        long now = System.nanoTime();
        if (now - last < 50_000_000L) return;
        last = now;
        inside = true;
        try {
            h.run();
        } catch (Throwable t) {
            // A failing pump must never break a load; the window may lag, the load continues.
        } finally {
            inside = false;
        }
    }
}
