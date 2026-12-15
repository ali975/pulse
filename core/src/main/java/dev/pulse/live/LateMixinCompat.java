package dev.pulse.live;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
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
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import dev.pulse.PulseLog;

/** Compatibility work that JVM class redefinition cannot perform by itself. */
final class LateMixinCompat {
    private static final String SELF_FIELD = "pulse$self";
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
                    FieldNode matched = matchingField(source, destination, true);
                    if (matched == null) continue;
                    Class<?> mixin = aliasFor(source);
                    copyShadowStatics(source, target, mixin);
                    Field sourceField = findField(mixin, matched.name, destination.getType());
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

    /** Non-static fields of {@code target} that are not in {@code before} (i.e. added by a late mixin). */
    static List<Field> addedInstanceFields(Class<?> target, Set<String> before) {
        List<Field> added = new ArrayList<>();
        for (Field field : target.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && !before.contains(key(field))) added.add(field);
        }
        return added;
    }

    static boolean addsInstanceFields(Class<?> target, Set<String> before) {
        return !addedInstanceFields(target, before).isEmpty();
    }

    /** Non-static target fields declared by any of the given mixins (works for kept-shape reactivation too). */
    static List<Field> mixinInstanceFields(Class<?> target, List<IMixinInfo> sources) {
        List<Field> out = new ArrayList<>();
        for (Field field : target.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            for (IMixinInfo source : sources) {
                if (matchingField(source, field, false) != null) {
                    out.add(field);
                    break;
                }
            }
        }
        return out;
    }

    static boolean hasConstructorInjections(List<IMixinInfo> sources) {
        for (IMixinInfo source : sources) {
            for (MethodNode m : source.getClassNode(0).methods) {
                if (injectsIntoConstructor(m)) return true;
            }
        }
        return false;
    }

    /**
     * Objects built before a late mixin ran never executed its field initializers (Sodium's
     * {@code BlockEntityType#sodium$renderPredicates} stays null, for example) or its constructor hooks
     * (BadOptimizations stores a probe this way). For each relevant mixin, a renamed copy of the mixin class is
     * constructed with its own constructor and any still-default field values are copied over; constructor
     * injections are replayed for objects that could not have run them yet.
     */
    static void initializeInstanceFields(Class<?> target, List<Field> fields, List<IMixinInfo> sources, LivePool pool,
            boolean firstLoad) {
        if (fields.isEmpty() && !hasConstructorInjections(sources)) return;
        List<Object> existing = pool.instancesOf(target);
        if (existing.isEmpty()) return;
        int written = 0;
        if (!fields.isEmpty()) {
            for (IMixinInfo source : sources) {
                List<OwnField> own = new ArrayList<>();
                for (Field field : fields) {
                    FieldNode matched = matchingField(source, field, false);
                    if (matched != null) own.add(new OwnField(field, matched));
                }
                if (own.isEmpty()) continue;
                Class<?> alias;
                Constructor<?> ctor;
                try {
                    alias = aliasFor(source);
                    ctor = alias.getDeclaredConstructor();
                    ctor.setAccessible(true);
                } catch (Throwable t) {
                    PulseLog.LOG.debug("No usable initializer for {} instance fields: {}", source.getName(), LiveMixins.describe(t));
                    continue;
                }
                Field selfField = findField(alias, SELF_FIELD, Object.class);
                if (selfField != null) selfField.setAccessible(true);
                boolean warned = false;
                for (Object object : existing) {
                    try {
                        Object fresh;
                        if (selfField != null) selfField.set(null, object);
                        try {
                            fresh = ctor.newInstance();
                        } finally {
                            if (selfField != null) selfField.set(null, null);
                        }
                        for (OwnField of : own) {
                            Field destination = of.destination;
                            destination.setAccessible(true);
                            if (!isDefault(destination.get(object))) continue;
                            Field from = findField(fresh.getClass(), of.sourceField.name, destination.getType());
                            if (from == null) continue;
                            from.setAccessible(true);
                            Object value = from.get(fresh);
                            if (isDefault(value)) continue;
                            destination.set(object, value);
                            written++;
                        }
                    } catch (Throwable t) {
                        if (!warned) {
                            warned = true;
                            PulseLog.LOG.warn("Cannot initialize fields of {} on existing {} objects: {}", source.getName(),
                                    target.getName(), LiveMixins.describe(t));
                        }
                    }
                }
            }
        }
        int replayed = replayConstructorInjections(target, fields, sources, existing, pool, firstLoad);
        if (written > 0 || replayed > 0) {
            PulseLog.LOG.info("Late mixin safety: {} instance field value(s) and {} constructor hook(s) caught up on {} existing {} objects",
                    written, replayed, existing.size(), target.getName());
        }
    }

    /**
     * Some mixins set their fields from an {@code @Inject} into the target's constructor. Objects built earlier
     * never ran it. The merged handler is called with the constructor's arguments taken from the live pool when
     * each type has exactly one live instance. Objects whose arguments cannot be found are left alone.
     *
     * <p>On a first load every existing object is eligible; on a kept-shape reactivation only objects whose
     * kept fields are still at their defaults (i.e. created while the mod was off) are replayed.
     */
    private static int replayConstructorInjections(Class<?> target, List<Field> added, List<IMixinInfo> sources,
                                                   List<Object> existing, LivePool pool, boolean firstLoad) {
        int replayed = 0;
        for (IMixinInfo source : sources) {
            for (MethodNode m : source.getClassNode(0).methods) {
                if (!injectsIntoConstructor(m)) continue;
                Method handler = mergedHandler(target, m);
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
                handler.setAccessible(true);
                for (Object object : existing) {
                    try {
                        if (!firstLoad && !anyDefault(object, added)) continue;
                        Object[] callArgs = Arrays.copyOf(args, args.length);
                        callArgs[callArgs.length - 1] = new org.spongepowered.asm.mixin.injection.callback.CallbackInfo("<init>", false);
                        handler.invoke(object, callArgs);
                        replayed++;
                    } catch (Throwable t) {
                        PulseLog.LOG.debug("Cannot replay constructor hook {} on {}: {}", handler.getName(), target.getName(),
                                LiveMixins.describe(t));
                    }
                }
            }
        }
        return replayed;
    }

    /**
     * Replays {@code @Inject(method = "<clinit>", ...)} handlers on classes that were already initialized before the
     * mixin arrived. Only static handlers whose sole parameter is a CallbackInfo can be invoked directly; handlers
     * that expect captured constructor/local arguments are skipped.
     */
    static void replayStaticInitializers(Class<?> target, List<IMixinInfo> sources) {
        int replayed = 0;
        for (IMixinInfo source : sources) {
            for (MethodNode m : source.getClassNode(0).methods) {
                if (!injectsIntoStaticInitializer(m)) continue;
                Method handler = mergedHandler(target, m);
                if (handler == null || !Modifier.isStatic(handler.getModifiers())) continue;
                Class<?>[] params = handler.getParameterTypes();
                if (params.length != 1 || params[0] != org.spongepowered.asm.mixin.injection.callback.CallbackInfo.class) {
                    PulseLog.LOG.debug("Static initializer hook {} not replayed: unexpected parameters", m.name);
                    continue;
                }
                try {
                    handler.setAccessible(true);
                    handler.invoke(null, new org.spongepowered.asm.mixin.injection.callback.CallbackInfo("<clinit>", false));
                    replayed++;
                } catch (Throwable t) {
                    PulseLog.LOG.warn("Cannot replay static initializer hook {} on {}: {}", handler.getName(), target.getName(),
                            LiveMixins.describe(t));
                }
            }
        }
        if (replayed > 0) {
            PulseLog.LOG.info("Late mixin safety: replayed {} static initializer hook(s) on {}", replayed, target.getName());
        }
    }

    private static boolean injectsIntoStaticInitializer(MethodNode m) {
        List<AnnotationNode> all = new ArrayList<>();
        if (m.visibleAnnotations != null) all.addAll(m.visibleAnnotations);
        if (m.invisibleAnnotations != null) all.addAll(m.invisibleAnnotations);
        for (AnnotationNode a : all) {
            if (!a.desc.equals("Lorg/spongepowered/asm/mixin/injection/Inject;") || a.values == null) continue;
            if (capturesLocals(a)) continue;
            for (int i = 0; i < a.values.size(); i += 2) {
                String key = String.valueOf(a.values.get(i));
                Object value = a.values.get(i + 1);
                if ("method".equals(key) && value instanceof List<?> names) {
                    for (Object n : names) if (n instanceof String s && (s.equals("<clinit>") || s.startsWith("<clinit>("))) return true;
                } else if ("target".equals(key) && value instanceof List<?> descs) {
                    for (Object d : descs) {
                        if (!(d instanceof AnnotationNode desc) || desc.values == null) continue;
                        for (int j = 0; j < desc.values.size(); j += 2) {
                            if ("value".equals(desc.values.get(j)) && desc.values.get(j + 1) instanceof String s
                                    && (s.equals("<clinit>") || s.startsWith("<clinit>("))) return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean injectsIntoConstructor(MethodNode m) {
        List<AnnotationNode> all = new ArrayList<>();
        if (m.visibleAnnotations != null) all.addAll(m.visibleAnnotations);
        if (m.invisibleAnnotations != null) all.addAll(m.invisibleAnnotations);
        for (AnnotationNode a : all) {
            if (!a.desc.equals("Lorg/spongepowered/asm/mixin/injection/Inject;") || a.values == null) continue;
            if (capturesLocals(a)) continue;
            for (int i = 0; i < a.values.size(); i += 2) {
                String key = String.valueOf(a.values.get(i));
                Object value = a.values.get(i + 1);
                if ("method".equals(key) && value instanceof List<?> names) {
                    for (Object n : names) if (n instanceof String s && (s.equals("<init>") || s.startsWith("<init>("))) return true;
                } else if ("target".equals(key) && value instanceof List<?> descs) {
                    for (Object d : descs) {
                        if (!(d instanceof AnnotationNode desc) || desc.values == null) continue;
                        for (int j = 0; j < desc.values.size(); j += 2) {
                            if ("value".equals(desc.values.get(j)) && desc.values.get(j + 1) instanceof String s
                                    && (s.equals("<init>") || s.startsWith("<init>("))) return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean capturesLocals(AnnotationNode a) {
        for (int i = 0; i < a.values.size(); i += 2) {
            if (!"locals".equals(a.values.get(i))) continue;
            Object v = a.values.get(i + 1);
            String name = null;
            if (v instanceof String[] arr && arr.length > 1) name = arr[1];
            else if (v instanceof List<?> list && list.size() > 1) name = String.valueOf(list.get(1));
            if (name != null && !name.equals("NO_CAPTURE")) return true;
        }
        return false;
    }

    /** Mixin renames handlers to {@code handler$<id>$<mod>$<name>}; match by suffix and the original arguments. */
    private static Method mergedHandler(Class<?> target, MethodNode m) {
        Type[] wanted = Type.getArgumentTypes(m.desc);
        Method found = null;
        for (Method candidate : target.getDeclaredMethods()) {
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

    /**
     * Raw mixin classes keep {@code @Shadow static} fields as their own default-valued fields. If a mixin's
     * static initializer reads one, copy the real target value into the alias before that initializer runs
     * (the alias class is defined but not initialized yet).
     */
    private static void copyShadowStatics(IMixinInfo source, Class<?> targetClass, Class<?> alias) {
        for (FieldNode field : source.getClassNode(0).fields) {
            if ((field.access & Opcodes.ACC_STATIC) == 0 || !shadow(field)) continue;
            try {
                Field targetField = targetClass.getDeclaredField(field.name);
                if (!Modifier.isStatic(targetField.getModifiers())
                        || !Type.getDescriptor(targetField.getType()).equals(field.desc)) continue;
                Field aliasField = findField(alias, field.name, targetField.getType());
                if (aliasField == null) continue;
                targetField.setAccessible(true);
                aliasField.setAccessible(true);
                writeStatic(aliasField, targetField.get(null));
            } catch (Throwable t) {
                PulseLog.LOG.debug("Cannot copy shadow static {}#{} into its alias: {}", targetClass.getName(), field.name,
                        LiveMixins.describe(t));
            }
        }
    }

    private static FieldNode matchingField(IMixinInfo source, Field destination, boolean wantStatic) {
        String descriptor = Type.getDescriptor(destination.getType());
        List<FieldNode> candidates = new ArrayList<>();
        for (FieldNode field : source.getClassNode(0).fields) {
            if (((field.access & Opcodes.ACC_STATIC) != 0) != wantStatic) continue;
            if (shadow(field) || !field.desc.equals(descriptor)) continue;
            if (field.name.equals(destination.getName())) return field;
            candidates.add(field);
        }
        String name = destination.getName();
        for (FieldNode field : candidates) {
            // Mixin renames a conflicting @Unique field to something like fd<id>$<config>$<name>$<n>.
            if (name.contains("$" + field.name + "$") || name.endsWith("$" + field.name) || name.startsWith(field.name + "$")) {
                return field;
            }
        }
        return null;
    }

    private static boolean shadow(FieldNode field) {
        if (field.visibleAnnotations != null && field.visibleAnnotations.stream().anyMatch(a -> a.desc.endsWith("/Shadow;"))) return true;
        return field.invisibleAnnotations != null && field.invisibleAnnotations.stream().anyMatch(a -> a.desc.endsWith("/Shadow;"));
    }

    /**
     * Defines a renamed copy so Mixin's "mixin classes cannot be referenced directly" guard is not triggered.
     * The copy is made concrete (abstract methods get throwing stubs) and its {@code $self()} calls return the
     * real target object supplied just before the constructor runs, so constructors that build state from
     * {@code $self()} or extend a Minecraft superclass also work for existing objects.
     */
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
        ClassNode node = new ClassNode();
        new ClassReader(writer.toByteArray()).accept(node, 0);

        // Ask: "which class does $self() return?", add the static hand-off field and concrete stubs.
        if (node.fields.stream().noneMatch(f -> f.name.equals(SELF_FIELD))) {
            node.fields.add(new FieldNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, SELF_FIELD, "Ljava/lang/Object;", null, null));
        }
        node.access &= ~Opcodes.ACC_ABSTRACT;
        for (MethodNode m : node.methods) {
            if ((m.access & Opcodes.ACC_ABSTRACT) != 0) {
                m.access &= ~Opcodes.ACC_ABSTRACT;
                m.instructions.clear();
                m.tryCatchBlocks.clear();
                m.localVariables = null;
                addDefaultReturn(m);
            }
            if (m.name.equals("$self") && m.desc.startsWith("()L")) {
                setSelfBody(m, aliasInternal);
            }
        }
        Set<String> targets = new HashSet<>();
        try {
            for (String t : source.getTargetClasses()) targets.add(t.replace('.', '/'));
        } catch (RuntimeException ignored) {
            // no target metadata available; $self() calls in the raw mixin (if any) will stay unresolved
        }
        for (String target : targets) {
            String desc = "()L" + target + ";";
            if (node.methods.stream().anyMatch(m -> m.name.equals("$self") && m.desc.equals(desc))) continue;
            MethodNode self = new MethodNode(Opcodes.ACC_PUBLIC, "$self", desc, null, null);
            setSelfBody(self, aliasInternal);
            node.methods.add(self);
        }

        ClassWriter out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(out);
        // One loader per alias: an alias whose static initializer failed is unusable forever, and a retry needs a fresh copy.
        Class<?> defined = new AliasLoader(LateMixinCompat.class.getClassLoader()).define(alias, out.toByteArray());
        ALIASES.put(className, defined);
        return defined;
    }

    private static void setSelfBody(MethodNode m, String aliasInternal) {
        m.instructions.clear();
        m.tryCatchBlocks.clear();
        m.localVariables = null;
        m.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC, aliasInternal, SELF_FIELD, "Ljava/lang/Object;"));
        String ret = m.desc.substring(3, m.desc.length() - 1);
        if (!ret.equals("java/lang/Object")) m.instructions.add(new TypeInsnNode(Opcodes.CHECKCAST, ret));
        m.instructions.add(new InsnNode(Opcodes.ARETURN));
        m.maxStack = 1;
        m.maxLocals = 1;
    }

    private static void addDefaultReturn(MethodNode m) {
        Type ret = Type.getReturnType(m.desc);
        switch (ret.getSort()) {
            case Type.VOID -> m.instructions.add(new InsnNode(Opcodes.RETURN));
            case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> {
                m.instructions.add(new InsnNode(Opcodes.ICONST_0));
                m.instructions.add(new InsnNode(Opcodes.IRETURN));
            }
            case Type.LONG -> {
                m.instructions.add(new InsnNode(Opcodes.LCONST_0));
                m.instructions.add(new InsnNode(Opcodes.LRETURN));
            }
            case Type.FLOAT -> {
                m.instructions.add(new InsnNode(Opcodes.FCONST_0));
                m.instructions.add(new InsnNode(Opcodes.FRETURN));
            }
            case Type.DOUBLE -> {
                m.instructions.add(new InsnNode(Opcodes.DCONST_0));
                m.instructions.add(new InsnNode(Opcodes.DRETURN));
            }
            default -> {
                m.instructions.add(new InsnNode(Opcodes.ACONST_NULL));
                m.instructions.add(new InsnNode(Opcodes.ARETURN));
            }
        }
    }

    private static Field findField(Class<?> owner, String name, Class<?> type) {
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field field = c.getDeclaredField(name);
                if (field.getType().equals(type)) return field;
                return null;
            } catch (NoSuchFieldException ignored) {
                // walk up
            }
        }
        return null;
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

    private record OwnField(Field destination, FieldNode sourceField) {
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
