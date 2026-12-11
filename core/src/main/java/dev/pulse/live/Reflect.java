package dev.pulse.live;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Reflection helpers for reaching into Fabric Loader, Mixin and Minecraft internals.
 * Every failure is rethrown with the member name so a version mismatch is obvious in the log.
 */
public final class Reflect {
    private Reflect() {
    }

    public static Field field(Class<?> owner, String name) {
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // keep walking up
            }
        }
        throw new IllegalStateException("No field " + owner.getName() + "#" + name);
    }

    @SuppressWarnings("unchecked")
    public static <T> T get(Object target, String name) {
        try {
            return (T) field(target.getClass(), name).get(target);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot read " + name, e);
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> T getStatic(Class<?> owner, String name) {
        try {
            return (T) field(owner, name).get(null);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot read " + owner.getName() + "#" + name, e);
        }
    }

    public static void set(Object target, String name, Object value) {
        try {
            field(target.getClass(), name).set(target, value);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot write " + name, e);
        }
    }

    public static void setStatic(Class<?> owner, String name, Object value) {
        try {
            field(owner, name).set(null, value);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot write " + owner.getName() + "#" + name, e);
        }
    }

    public static Method method(Class<?> owner, String name, Class<?>... params) {
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                // keep walking up
            }
        }
        throw new IllegalStateException("No method " + owner.getName() + "#" + name);
    }

    @SuppressWarnings("unchecked")
    public static <T> T call(Object target, String name, Class<?>[] params, Object... args) {
        try {
            return (T) method(target.getClass(), name, params).invoke(target, args);
        } catch (ReflectiveOperationException e) {
            throw unwrap("Call to " + name + " failed", e);
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> T callStatic(Class<?> owner, String name, Class<?>[] params, Object... args) {
        try {
            return (T) method(owner, name, params).invoke(null, args);
        } catch (ReflectiveOperationException e) {
            throw unwrap("Call to " + owner.getName() + "#" + name + " failed", e);
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> T construct(Class<?> owner, Class<?>[] params, Object... args) {
        try {
            Constructor<?> c = owner.getDeclaredConstructor(params);
            c.setAccessible(true);
            return (T) c.newInstance(args);
        } catch (ReflectiveOperationException e) {
            throw unwrap("Cannot construct " + owner.getName(), e);
        }
    }

    public static Class<?> type(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("Missing class " + name, e);
        }
    }

    private static RuntimeException unwrap(String message, ReflectiveOperationException e) {
        Throwable cause = e instanceof java.lang.reflect.InvocationTargetException ite && ite.getCause() != null ? ite.getCause() : e;
        if (cause instanceof RuntimeException re) return re;
        if (cause instanceof Error err) throw err;
        return new IllegalStateException(message, cause);
    }
}
