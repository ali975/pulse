package dev.pulse.live;

import dev.pulse.PulseLog;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The objects of the running game that a late mixin may meet: everything reachable from the registries and from
 * the client singleton (screens, GUI, renderers, options, …). Objects created before a mixin arrived never ran its
 * field initializers or constructor injections; this pool is where Pulse finds them to catch up.
 */
final class LivePool {
    private static final int LIMIT = 400_000;

    private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Object> objects = new ArrayList<>();

    private LivePool() {
    }

    static LivePool collect() {
        long start = System.nanoTime();
        LivePool pool = new LivePool();
        ClassLoader knot = FabricLauncherBase.getLauncher().getTargetClassLoader();
        Deque<Object> queue = new ArrayDeque<>();
        try {
            for (var registry : net.minecraft.core.registries.BuiltInRegistries.REGISTRY) {
                for (Object value : registry) queue.add(value);
            }
        } catch (Throwable t) {
            PulseLog.LOG.debug("Registries not walkable: {}", t.toString());
        }
        try {
            Class<?> mc = Class.forName("net.minecraft.client.Minecraft", false, knot);
            Object instance = mc.getMethod("getInstance").invoke(null);
            if (instance != null) queue.addFirst(instance);
        } catch (Throwable ignored) {
            // dedicated server: no client singleton
        }
        Set<Class<?>> staticsDone = new HashSet<>();
        while (!queue.isEmpty() && pool.objects.size() < LIMIT) {
            Object o = queue.poll();
            if (o == null || !pool.seen.add(o)) continue;
            Class<?> c = o.getClass();
            if (skip(c)) continue;
            pool.objects.add(o);
            if (c.isArray()) {
                if (!c.getComponentType().isPrimitive()) {
                    int n = Array.getLength(o);
                    for (int i = 0; i < n; i++) queue.add(Array.get(o, i));
                }
                continue;
            }
            if (c.getClassLoader() != knot) {
                // JDK containers: walk their contents, not their internals.
                try {
                    if (o instanceof Collection<?> col) queue.addAll(new ArrayList<>(col));
                    else if (o instanceof Map<?, ?> map) {
                        queue.addAll(new ArrayList<>(map.keySet()));
                        queue.addAll(new ArrayList<>(map.values()));
                    }
                } catch (Throwable ignored) {
                    // concurrently modified or unusual container
                }
                continue;
            }
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                boolean statics = staticsDone.add(k);
                Field[] fields;
                try {
                    fields = k.getDeclaredFields();
                } catch (Throwable t) {
                    continue;
                }
                for (Field f : fields) {
                    if (f.getType().isPrimitive()) continue;
                    boolean isStatic = Modifier.isStatic(f.getModifiers());
                    if (isStatic && !statics) continue;
                    try {
                        f.setAccessible(true);
                        queue.add(f.get(isStatic ? null : o));
                    } catch (Throwable ignored) {
                        // inaccessible or not yet initialized
                    }
                }
            }
        }
        PulseLog.LOG.info("Live object pool: {} objects in {} ms{}", pool.objects.size(),
                (System.nanoTime() - start) / 1_000_000, pool.objects.size() >= LIMIT ? " (limit reached)" : "");
        return pool;
    }

    private static boolean skip(Class<?> c) {
        if (c == Class.class || Thread.class.isAssignableFrom(c) || ClassLoader.class.isAssignableFrom(c)) return true;
        String n = c.getName();
        return n.startsWith("java.lang.ref.") || n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.reflect.")
                || n.startsWith("jdk.") || n.startsWith("sun.") || n.startsWith("io.netty.") || n.startsWith("org.lwjgl.")
                || n.startsWith("java.util.concurrent.locks.") || n.startsWith("java.lang.String");
    }

    List<Object> instancesOf(Class<?> type) {
        List<Object> out = new ArrayList<>();
        for (Object o : objects) if (type.isInstance(o)) out.add(o);
        return out;
    }

    /** The only pooled object of this type, or null when there is none or more than one. */
    Object single(Class<?> type) {
        Object found = null;
        for (Object o : objects) {
            if (!type.isInstance(o)) continue;
            if (found != null && found != o) return null;
            found = o;
        }
        return found;
    }
}
