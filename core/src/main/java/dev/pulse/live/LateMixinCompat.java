package dev.pulse.live;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import dev.pulse.PulseLog;

/** Compatibility work that JVM class redefinition cannot perform by itself. */
final class LateMixinCompat {
    private static final Map<String, Class<?>> ALIASES = new HashMap<>();
    private static final List<Guard> GUARDS = List.of(
            new Guard("net.minecraft.world.phys.shapes.CubeVoxelShape",
                    "net.caffeinemc.mods.lithium.mixin.shapes.precompute_shape_arrays.CubeVoxelShapeMixin",
                    "getCoords", "(Lnet/minecraft/core/Direction$Axis;)Lit/unimi/dsi/fastutil/doubles/DoubleList;",
                    "list", true, null),
            new Guard("net.minecraft.world.phys.shapes.CubePointRange",
                    "net.caffeinemc.mods.lithium.mixin.shapes.precompute_shape_arrays.CubePointRangeMixin",
                    "getDouble", "(I)D", "scale", false, null),
            new Guard("net.minecraft.client.renderer.texture.SpriteContents$AnimationState",
                    "net.caffeinemc.mods.sodium.mixin.features.textures.animations.tracking.SpriteContentsTickerMixin",
                    "captureActiveState", "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V",
                    "parent", true, "animationInfo:Lnet/minecraft/client/renderer/texture/SpriteContents$AnimatedTexture;->this$0:Lnet/minecraft/client/renderer/texture/SpriteContents;"),
            new Guard("net.minecraft.client.renderer.texture.SpriteContents$AnimationState",
                    "net.caffeinemc.mods.sodium.mixin.features.textures.animations.tracking.SpriteContentsTickerMixin",
                    "preTick", "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V",
                    "parent", true, "animationInfo:Lnet/minecraft/client/renderer/texture/SpriteContents$AnimatedTexture;->this$0:Lnet/minecraft/client/renderer/texture/SpriteContents;")
    );

    private LateMixinCompat() {
    }

    static Set<String> declaredFields(Class<?> type) {
        Set<String> fields = new HashSet<>();
        for (Field field : type.getDeclaredFields()) fields.add(key(field));
        return fields;
    }

    /**
     * Adds a lazy fallback for objects created before a late mixin ran its constructor injection. Existing objects
     * take the original implementation only until their new field is initialized; new objects use the mixin's method.
     */
    static byte[] addInstanceGuards(String target, byte[] original, byte[] rebuilt, List<IMixinInfo> sources) {
        List<Guard> applicable = GUARDS.stream().filter(g -> g.target.equals(target)
                && sources.stream().anyMatch(info -> info.getClassName().equals(g.mixin))).toList();
        if (applicable.isEmpty()) return rebuilt;
        try {
            ClassNode originalNode = node(original);
            ClassNode rebuiltNode = node(rebuilt);
            int added = 0;
            for (Guard guard : applicable) {
                MethodNode mixedMethod = mixedMethod(rebuiltNode, guard.method, guard.descriptor);
                if (mixedMethod == null || !hasField(rebuiltNode, guard.field)) continue;
                if (guard.outer != null) {
                    String rootField = guard.outer.substring(0, guard.outer.indexOf(':'));
                    if (!hasField(rebuiltNode, rootField)) continue;
                    LabelNode initialized = new LabelNode();
                    InsnList prologue = new InsnList();
                    prologue.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    prologue.add(new FieldInsnNode(Opcodes.GETFIELD, rebuiltNode.name, guard.field,
                            fieldDescriptor(rebuiltNode, guard.field)));
                    prologue.add(new JumpInsnNode(Opcodes.IFNONNULL, initialized));
                    prologue.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    prologue.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    addOuterPath(prologue, rebuiltNode, guard.outer);
                    prologue.add(new FieldInsnNode(Opcodes.PUTFIELD, rebuiltNode.name, guard.field,
                            fieldDescriptor(rebuiltNode, guard.field)));
                    prologue.add(initialized);
                    prologue.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
                    mixedMethod.instructions.insert(prologue);
                    added++;
                    continue;
                }
                MethodNode originalMethod = method(originalNode, guard.method, guard.descriptor);
                if (originalMethod == null) continue;
                String helperName = "pulse$late$" + guard.method;
                if (method(rebuiltNode, helperName, guard.descriptor) != null) continue;

                MethodNode helper = copyMethod(originalMethod);
                helper.access = (helper.access & ~(Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) | Opcodes.ACC_PRIVATE;
                helper.name = helperName;
                rebuiltNode.methods.add(helper);

                LabelNode initialized = new LabelNode();
                InsnList prologue = new InsnList();
                prologue.add(new VarInsnNode(Opcodes.ALOAD, 0));
                prologue.add(new FieldInsnNode(Opcodes.GETFIELD, rebuiltNode.name, guard.field,
                        guard.reference ? fieldDescriptor(rebuiltNode, guard.field) : "D"));
                if (guard.reference) {
                    prologue.add(new JumpInsnNode(Opcodes.IFNONNULL, initialized));
                } else {
                    prologue.add(new InsnNode(Opcodes.DCONST_0));
                    prologue.add(new InsnNode(Opcodes.DCMPL));
                    prologue.add(new JumpInsnNode(Opcodes.IFNE, initialized));
                }
                prologue.add(new VarInsnNode(Opcodes.ALOAD, 0));
                int slot = 1;
                for (Type argument : Type.getArgumentTypes(guard.descriptor)) {
                    prologue.add(new VarInsnNode(argument.getOpcode(Opcodes.ILOAD), slot));
                    slot += argument.getSize();
                }
                prologue.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, rebuiltNode.name, helperName, guard.descriptor, false));
                prologue.add(new InsnNode(Type.getReturnType(guard.descriptor).getOpcode(Opcodes.IRETURN)));
                prologue.add(initialized);
                prologue.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
                mixedMethod.instructions.insert(prologue);
                added++;
            }
            if (added == 0) return rebuilt;
            ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            rebuiltNode.accept(writer);
            PulseLog.LOG.info("Late mixin safety: added {} existing-object guard(s) to {}", added, target);
            return writer.toByteArray();
        } catch (RuntimeException e) {
            throw new IllegalStateException("Cannot add late-mixin guards to " + target, e);
        }
    }

    /** Initializes static fields added by mixins; the JVM does not rerun {@code <clinit>} during redefinition. */
    static void initializeStaticFields(Class<?> target, Set<String> before, List<IMixinInfo> sources, List<String> errors) {
        List<Field> added = new ArrayList<>();
        for (Field field : target.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && !before.contains(key(field))) added.add(field);
        }
        if (added.isEmpty()) return;
        int initialized = 0;
        for (Field destination : added) {
            try {
                destination.setAccessible(true);
                boolean copied = false;
                for (IMixinInfo source : sources) {
                    if (!declaresStatic(source, destination)) continue;
                    Class<?> mixin = aliasFor(source);
                    Field sourceField = findStatic(mixin, destination);
                    if (sourceField == null) continue;
                    sourceField.setAccessible(true);
                    writeStatic(destination, sourceField.get(null));
                    copied = true;
                    initialized++;
                    break;
                }
                if (!copied) {
                    PulseLog.LOG.debug("No static initializer source found for {}#{}", target.getName(), destination.getName());
                }
            } catch (Throwable t) {
                errors.add(target.getName() + "#" + destination.getName() + ": static late-mixin initialization failed: "
                        + LiveMixins.describe(t));
                PulseLog.LOG.warn("Cannot initialize late static field {}#{} yet: {}", target.getName(), destination.getName(), LiveMixins.describe(t));
                synchronized (LateMixinCompat.class) {
                    for (IMixinInfo source : sources) ALIASES.remove(source.getClassName());
                }
            }
        }
        if (initialized > 0) {
            PulseLog.LOG.info("Late mixin safety: initialized {} static field(s) in {}", initialized, target.getName());
        }
    }

    /**
     * Objects built before a late mixin ran never executed its field initializers (Sodium's
     * {@code BlockEntityType#sodium$renderPredicates} stays null, for example). Registered objects are the long-lived
     * ones that matter, so for each of them the mixin's own constructor runs on a renamed copy and the fresh field
     * values are copied over. Only fields that are still at their default value are written.
     */
    static boolean addsInstanceFields(Class<?> target, Set<String> before) {
        for (Field field : target.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && !before.contains(key(field))) return true;
        }
        return false;
    }

    static void initializeInstanceFields(Class<?> target, Set<String> before, List<IMixinInfo> sources, LivePool pool) {
        List<Field> added = new ArrayList<>();
        for (Field field : target.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && !before.contains(key(field))) added.add(field);
        }
        if (added.isEmpty()) return;
        List<Object> existing = pool.instancesOf(target);
        if (existing.isEmpty()) return;
        int written = 0;
        for (IMixinInfo source : sources) {
            List<Field> own = new ArrayList<>();
            for (Field f : added) if (declaresInstance(source, f)) own.add(f);
            if (own.isEmpty()) continue;
            java.lang.reflect.Constructor<?> ctor;
            try {
                Class<?> alias = aliasFor(source);
                if (alias.getSuperclass() != Object.class) continue; // its constructor needs a real target instance
                ctor = alias.getDeclaredConstructor();
                ctor.setAccessible(true);
            } catch (Throwable t) {
                PulseLog.LOG.debug("No usable initializer for {} instance fields: {}", source.getName(), LiveMixins.describe(t));
                continue;
            }
            try {
                for (Object object : existing) {
                    Object fresh = ctor.newInstance();
                    for (Field destination : own) {
                        destination.setAccessible(true);
                        if (!isDefault(destination.get(object))) continue;
                        Field from = fresh.getClass().getDeclaredField(destination.getName());
                        from.setAccessible(true);
                        Object value = from.get(fresh);
                        if (isDefault(value)) continue;
                        destination.set(object, value);
                        written++;
                    }
                }
            } catch (Throwable t) {
                PulseLog.LOG.warn("Cannot initialize fields of {} on existing {} objects: {}", source.getName(), target.getName(), LiveMixins.describe(t));
            }
        }
        int replayed = replayConstructorInjections(target, added, sources, existing, pool);
        if (written > 0 || replayed > 0) {
            PulseLog.LOG.info("Late mixin safety: {} instance field value(s) and {} constructor hook(s) caught up on {} existing {} objects",
                    written, replayed, existing.size(), target.getName());
        }
    }

    /**
     * Some mixins set their fields from an {@code @Inject} into the target's constructor (BadOptimizations stores a
     * probe this way). Objects built earlier never ran it. The merged handler is called once per object whose added
     * fields are still empty, with the constructor's arguments taken from the live pool when each type has exactly
     * one live instance. Objects whose arguments cannot be found are left alone.
     */
    private static int replayConstructorInjections(Class<?> target, List<Field> added, List<IMixinInfo> sources,
                                                   List<Object> existing, LivePool pool) {
        int replayed = 0;
        for (IMixinInfo source : sources) {
            for (MethodNode m : source.getClassNode(0).methods) {
                if (!injectsIntoConstructor(m)) continue;
                java.lang.reflect.Method handler = mergedHandler(target, m);
                if (handler == null) continue;
                Class<?>[] params = handler.getParameterTypes();
                if (params.length == 0 || params[params.length - 1] != org.spongepowered.asm.mixin.injection.callback.CallbackInfo.class) continue;
                Object[] args = new Object[params.length];
                boolean resolved = true;
                for (int i = 0; i < params.length - 1 && resolved; i++) {
                    if (params[i].isPrimitive()) resolved = false;
                    else resolved = (args[i] = pool.single(params[i])) != null;
                }
                if (!resolved) {
                    PulseLog.LOG.debug("Constructor hook {} not replayed: arguments not found", handler.getName());
                    continue;
                }
                args[params.length - 1] = new org.spongepowered.asm.mixin.injection.callback.CallbackInfo("<init>", false);
                handler.setAccessible(true);
                for (Object object : existing) {
                    try {
                        if (!anyDefault(object, added)) continue;
                        handler.invoke(object, args);
                        replayed++;
                    } catch (Throwable t) {
                        PulseLog.LOG.warn("Cannot replay constructor hook {} on {}: {}", handler.getName(), target.getName(), LiveMixins.describe(t));
                        break;
                    }
                }
            }
        }
        return replayed;
    }

    private static boolean injectsIntoConstructor(MethodNode m) {
        List<org.objectweb.asm.tree.AnnotationNode> all = new ArrayList<>();
        if (m.visibleAnnotations != null) all.addAll(m.visibleAnnotations);
        if (m.invisibleAnnotations != null) all.addAll(m.invisibleAnnotations);
        for (var a : all) {
            if (!a.desc.equals("Lorg/spongepowered/asm/mixin/injection/Inject;") || a.values == null) continue;
            for (int i = 0; i < a.values.size(); i += 2) {
                if (!"method".equals(a.values.get(i)) || !(a.values.get(i + 1) instanceof List<?> names)) continue;
                for (Object n : names) if (n instanceof String s && (s.equals("<init>") || s.startsWith("<init>("))) return true;
            }
        }
        return false;
    }

    /** Mixin renames handlers to {@code handler$<id>$<mod>$<name>}; match by suffix and the original arguments. */
    private static java.lang.reflect.Method mergedHandler(Class<?> target, MethodNode m) {
        Type[] wanted = Type.getArgumentTypes(m.desc);
        java.lang.reflect.Method found = null;
        for (java.lang.reflect.Method candidate : target.getDeclaredMethods()) {
            String n = candidate.getName();
            if (!(n.equals(m.name) || n.endsWith("$" + m.name)) || !n.contains("$")) continue;
            if (!Type.getMethodDescriptor(candidate).equals(Type.getMethodDescriptor(Type.VOID_TYPE, wanted))) continue;
            if (found != null) return null; // ambiguous
            found = candidate;
        }
        return found;
    }

    private static boolean anyDefault(Object object, List<Field> fields) throws IllegalAccessException {
        for (Field f : fields) {
            f.setAccessible(true);
            if (isDefault(f.get(object))) return true;
        }
        return false;
    }

    private static boolean isDefault(Object value) {
        return value == null || value instanceof Boolean b && !b || value instanceof Number n && n.doubleValue() == 0
                || value instanceof Character c && c == 0;
    }

    private static boolean declaresInstance(IMixinInfo source, Field destination) {
        String descriptor = Type.getDescriptor(destination.getType());
        for (FieldNode field : source.getClassNode(0).fields) {
            if (field.name.equals(destination.getName()) && field.desc.equals(descriptor)
                    && (field.access & Opcodes.ACC_STATIC) == 0) return true;
        }
        return false;
    }

    private static boolean declaresStatic(IMixinInfo source, Field destination) {
        String descriptor = Type.getDescriptor(destination.getType());
        for (FieldNode field : source.getClassNode(0).fields) {
            if (field.name.equals(destination.getName()) && field.desc.equals(descriptor)
                    && (field.access & Opcodes.ACC_STATIC) != 0) return true;
        }
        return false;
    }

    /** Defines a renamed copy so Mixin's "mixin classes cannot be referenced directly" guard is not triggered. */
    private static synchronized Class<?> aliasFor(IMixinInfo source) {
        String className = source.getClassName();
        Class<?> cached = ALIASES.get(className);
        if (cached != null) return cached;
        String internal = className.replace('.', '/');
        String simple = internal.substring(internal.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9_$]", "_");
        String alias = "dev.pulse.lateinit." + simple + "_" + Integer.toHexString(className.hashCode());
        String aliasInternal = alias.replace('.', '/');
        ClassWriter writer = new ClassWriter(0);
        Remapper remapper = new Remapper(Opcodes.ASM9) {
            @Override
            public String map(String internalName) {
                return internal.equals(internalName) ? aliasInternal : internalName;
            }
        };
        source.getClassNode(0).accept(new ClassRemapper(writer, remapper));
        // One loader per alias: an alias whose static initializer failed is unusable forever, and a retry needs a fresh copy.
        Class<?> defined = new AliasLoader(LateMixinCompat.class.getClassLoader()).define(alias, writer.toByteArray());
        ALIASES.put(className, defined);
        return defined;
    }

    private static Field findStatic(Class<?> mixin, Field destination) {
        try {
            Field source = mixin.getDeclaredField(destination.getName());
            if (!Modifier.isStatic(source.getModifiers()) || !source.getType().equals(destination.getType())) return null;
            return source;
        } catch (NoSuchFieldException e) {
            return null;
        }
    }

    private static void writeStatic(Field field, Object value) {
        Object unsafe = Reflect.getStatic(Reflect.type("sun.misc.Unsafe"), "theUnsafe");
        Object base = Reflect.call(unsafe, "staticFieldBase", new Class<?>[]{Field.class}, field);
        long offset = Reflect.call(unsafe, "staticFieldOffset", new Class<?>[]{Field.class}, field);
        Class<?> type = field.getType();
        Class<?>[] signature = new Class<?>[]{Object.class, long.class, type.isPrimitive() ? type : Object.class};
        String method = !type.isPrimitive() ? "putObject"
                : type == boolean.class ? "putBoolean"
                : type == byte.class ? "putByte"
                : type == char.class ? "putChar"
                : type == short.class ? "putShort"
                : type == int.class ? "putInt"
                : type == long.class ? "putLong"
                : type == float.class ? "putFloat"
                : type == double.class ? "putDouble" : null;
        if (method == null) throw new IllegalStateException("Unsupported static field type " + type);
        Reflect.call(unsafe, method, signature, base, offset, value);
    }

    private static ClassNode node(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        return node;
    }

    private static MethodNode method(ClassNode owner, String name, String descriptor) {
        for (MethodNode method : owner.methods) if (method.name.equals(name) && method.desc.equals(descriptor)) return method;
        return null;
    }

    private static MethodNode mixedMethod(ClassNode owner, String name, String descriptor) {
        MethodNode exact = method(owner, name, descriptor);
        if (exact != null) return exact;
        for (MethodNode method : owner.methods) {
            if (method.name.endsWith("$" + name) && method.desc.equals(descriptor)) return method;
        }
        return null;
    }

    private static void addOuterPath(InsnList instructions, ClassNode owner, String path) {
        String currentOwner = owner.name;
        for (String step : path.split("->")) {
            int separator = step.indexOf(':');
            String name = step.substring(0, separator);
            String descriptor = step.substring(separator + 1);
            instructions.add(new FieldInsnNode(Opcodes.GETFIELD, currentOwner, name, descriptor));
            currentOwner = Type.getType(descriptor).getInternalName();
        }
    }

    private static MethodNode copyMethod(MethodNode source) {
        MethodNode copy = new MethodNode(source.access, source.name, source.desc, source.signature,
                source.exceptions.toArray(String[]::new));
        source.accept(copy);
        return copy;
    }

    private static boolean hasField(ClassNode owner, String name) {
        return owner.fields.stream().anyMatch(field -> field.name.equals(name));
    }

    private static String fieldDescriptor(ClassNode owner, String name) {
        return owner.fields.stream().filter(field -> field.name.equals(name)).findFirst().orElseThrow().desc;
    }

    private static String key(Field field) {
        return field.getName() + Type.getDescriptor(field.getType());
    }

    private record Guard(String target, String mixin, String method, String descriptor, String field, boolean reference,
            String outer) {
    }

    private static final class AliasLoader extends ClassLoader {
        private AliasLoader(ClassLoader parent) {
            super(parent);
        }

        private Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
