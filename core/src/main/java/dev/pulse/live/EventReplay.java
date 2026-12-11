package dev.pulse.live;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;

import dev.pulse.PulseLog;

/**
 * Some Fabric events fire exactly once, early (client started, server starting/started). A mod loaded later
 * registers its listener after that moment and would never be called. Pulse records the listeners of those
 * events before the mod initializes and afterwards calls only the listeners that were added, with the same
 * arguments the event originally had.
 */
public final class EventReplay {
    private static EventReplay latest;

    private record Watch(String owner, String field, String iface, String method, Supplier<Object> argument) {
    }

    private record Snapshot(Watch watch, Object event, Set<Object> before) {
    }

    private final List<Snapshot> snapshots = new ArrayList<>();

    private EventReplay() {
    }

    static EventReplay snapshot() {
        EventReplay replay = new EventReplay();
        latest = replay;
        List<Watch> watches = new ArrayList<>();
        if (FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT) {
            String cle = "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents";
            watches.add(new Watch(cle, "CLIENT_STARTED", cle + "$ClientStarted", "onClientStarted", EventReplay::minecraft));
            String sle = "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents";
            watches.add(new Watch(sle, "SERVER_STARTING", sle + "$ServerStarting", "onServerStarting", EventReplay::integratedServer));
            watches.add(new Watch(sle, "SERVER_STARTED", sle + "$ServerStarted", "onServerStarted", EventReplay::integratedServer));
        }
        for (Watch w : watches) {
            try {
                Object event = Reflect.getStatic(Class.forName(w.owner), w.field);
                Set<Object> before = Collections.newSetFromMap(new IdentityHashMap<>());
                Collections.addAll(before, handlers(event));
                replay.snapshots.add(new Snapshot(w, event, before));
            } catch (ReflectiveOperationException | RuntimeException e) {
                PulseLog.LOG.debug("Cannot watch {}#{}", w.owner, w.field, e);
            }
        }
        return replay;
    }

    /** Forgets the last snapshot, so a refresh without newly initialized mods replays nothing. */
    static void clearLatest() {
        latest = null;
    }

    /** Replays listeners registered while resources are being refreshed, using the original pre-load snapshot. */
    public static void replayLatest(List<String> errors) {
        if (latest != null) latest.replayNewListeners(errors);
    }

    void replayNewListeners(List<String> errors) {
        for (Snapshot s : snapshots) {
            Object argument = s.watch.argument.get();
            if (argument == null) continue; // the event has not happened (e.g. no integrated server running)
            for (Object handler : handlers(s.event)) {
                if (s.before.contains(handler)) continue;
                try {
                    Class<?> iface = Class.forName(s.watch.iface);
                    Method m = null;
                    for (Method candidate : iface.getMethods()) {
                        if (candidate.getName().equals(s.watch.method)) m = candidate;
                    }
                    if (m == null) continue;
                    m.invoke(handler, argument);
                    s.before.add(handler); // A later resource-refresh replay must not invoke the same listener twice.
                    PulseLog.LOG.info("Replayed {} for a late listener", s.watch.field);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    errors.add("replaying " + s.watch.field + " failed: " + LiveMixins.describe(e));
                }
            }
        }
    }

    private static Object[] handlers(Object event) {
        Object[] h = Reflect.get(event, "handlers");
        return h == null ? new Object[0] : h.clone();
    }

    private static Object minecraft() {
        try {
            return Class.forName("net.minecraft.client.Minecraft").getMethod("getInstance").invoke(null);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private static Object integratedServer() {
        Object mc = minecraft();
        if (mc == null) return null;
        try {
            return mc.getClass().getMethod("getSingleplayerServer").invoke(mc);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }
}
