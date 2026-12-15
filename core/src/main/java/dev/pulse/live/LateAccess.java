package dev.pulse.live;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reflection bridge for generated late-mixin alias classes. A mixin constructor that reads or writes a
 * {@code @Shadow} instance field must touch the real target object's field (which is often private), not the
 * alias class's own copied field; generated helpers in the alias call these methods.
 */
public final class LateAccess {
    private static final Map<String, Field> FIELDS = new ConcurrentHashMap<>();

    private LateAccess() {
    }

    public static Object get(Object target, String name) {
        try {
            return field(target.getClass(), name).get(target);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("Cannot read @Shadow field " + name + " on " + target.getClass().getName(), e);
        }
    }

    public static void set(Object target, String name, Object value) {
        try {
            field(target.getClass(), name).set(target, value);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("Cannot write @Shadow field " + name + " on " + target.getClass().getName(), e);
        }
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        String key = type.getName() + "#" + name;
        Field cached = FIELDS.get(key);
        if (cached != null) return cached;
        Field found = null;
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                found = c.getDeclaredField(name);
                break;
            } catch (NoSuchFieldException ignored) {
                // walk up
            }
        }
        if (found == null) throw new NoSuchFieldException(name);
        found.setAccessible(true);
        FIELDS.putIfAbsent(key, found);
        return found;
    }
}
