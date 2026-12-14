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
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The objects of the running game that a late mixin may meet: everything reachable from the registries and from
 * the client singleton (screens, GUI, renderers, options, …). Objects created before a mixin arrived never ran its
 * field initializers or constructor injections; this pool is where Pulse finds them to catch up.
 *
 * <p>The walk is bounded by the number of objects polled (not just retained) and caches the reflected field list
 * per class, so repeated loads are cheaper and a huge graph cannot run away. Window events are pumped during long
 * walks so the operating system never marks the game unresponsive.
 */
final class LivePool {
    private static final int LIMIT = 400_000;
    private static final int MAX_PER_CONTAINER = 100_000;
    private static final int PUMP_EVERY = 2048;

    private static final ClassValue<Field[]> INSTANCE_FIELDS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            return accessibleFields(type, false);
        }
    };
    private static final ClassValue<Field[]> STATIC_FIELDS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            return accessibleFields(type, true);
        }
    };

    private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Object> objects = new ArrayList<>();

    private LivePool() {
    }

    /** Test hook: a pool that only contains the given objects. */
    static LivePool containing(Object value) {
        LivePool pool = new LivePool();
        pool.objects.add(value);
        return pool;
    }

    private static Field[] accessibleFields(Class<?> type, boolean statics) {
        List<Field> out = new ArrayList<>();
        try {
            for (Field field : type.getDeclaredFields()) {
                if (field.getType().isPrimitive()) continue;
                if (Modifier.isStatic(field.getModifiers()) != statics) continue;
                try {
                    if (field.trySetAccessible()) out.add(field);
                } catch (RuntimeException ignored) {
                    // module not opened; leave this field alone
                }
            }
        } catch (Throwable ignored) {
            // synthetic or hidden class
        }
        return out.toArray(Field[]::new);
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
        int polled = 0;
        while (!queue.isEmpty() && polled < LIMIT) {
            if ((polled++ & (PUMP_EVERY - 1)) == 0) LivePump.tick();
            Object o = queue.poll();
            if (o == null || !pool.seen.add(o)) continue;
            Class<?> c = o.getClass();
            if (skip(c)) continue;
            pool.objects.add(o);
            if (c.isArray()) {
                if (!c.getComponentType().isPrimitive()) {
                    int n = Math.min(Array.getLength(o), MAX_PER_CONTAINER);
                    for (int i = 0; i < n; i++) {
                        Object value = Array.get(o, i);
                        if (value != null) queue.add(value);
                    }
                }
                continue;
            }
            if (c.getClassLoader() != knot) {
                // JDK wrappers and containers: walk their contents, not their internals.
                try {
                    if (o instanceof Optional<?> optional) {
                        optional.ifPresent(queue::add);
                    } else if (o instanceof AtomicReference<?> ref) {
                        Object value = ref.get();
                        if (value != null) queue.add(value);
                    } else if (o instanceof Collection<?> col) {
                        int added = 0;
                        for (Object value : col) {
                            queue.add(value);
                            if (++added >= MAX_PER_CONTAINER) break;
                        }
                    } else if (o instanceof Map<?, ?> map) {
                        int added = 0;
                        for (Map.Entry<?, ?> entry : map.entrySet()) {
                            queue.add(entry.getKey());
                            queue.add(entry.getValue());
                            if (++added >= MAX_PER_CONTAINER) break;
                        }
                    }
                } catch (Throwable ignored) {
                    // concurrently modified or unusual container
                }
                continue;
            }
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                if (staticsDone.add(k)) {
                    for (Field f : STATIC_FIELDS.get(k)) {
                        try {
                            Object value = f.get(null);
                            if (value != null) queue.add(value);
                        } catch (Throwable ignored) {
                            // not initialized or inaccessible
                        }
                    }
                }
                for (Field f : INSTANCE_FIELDS.get(k)) {
                    try {
                        Object value = f.get(o);
                        if (value != null) queue.add(value);
                    } catch (Throwable ignored) {
                        // inaccessible or not yet initialized
                    }
                }
            }
        }
        PulseLog.LOG.info("Live object pool: {} objects in {} ms{}", pool.objects.size(),
                (System.nanoTime() - start) / 1_000_000, polled >= LIMIT ? " (limit reached)" : "");
        return pool;
    }

    private static boolean skip(Class<?> c) {
        if (c == Class.class || Thread.class.isAssignableFrom(c) || ClassLoader.class.isAssignableFrom(c)) return true;
        String n = c.getName();
        return n.startsWith("java.lang.ref.") || n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.reflect.")
                || n.startsWith("jdk.") || n.startsWith("sun.") || n.startsWith("io.netty.") || n.startsWith("org.lwjgl.")
                || n.startsWith("java.util.concurrent.locks.") || n.startsWith("java.lang.String")
                || n.equals("java.lang.Integer") || n.equals("java.lang.Long") || n.equals("java.lang.Short")
                || n.equals("java.lang.Byte") || n.equals("java.lang.Character") || n.equals("java.lang.Boolean")
                || n.equals("java.lang.Float") || n.equals("java.lang.Double");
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
