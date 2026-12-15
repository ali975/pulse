package dev.pulse.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Exercises the late-mixin alias machinery with a synthetic abstract mixin whose constructor calls $self():
 * the same shape as SpruceUI's ScreenMixin and Kirin's MixinScreen that used to fail with InstantiationException
 * or ClassCastException.
 */
class LateMixinCompatTest {
    private static final String MIXIN_NAME = "dev.pulse.live.TestMixinAlias";
    private static final String MIXIN_INTERNAL = "dev/pulse/live/TestMixinAlias";

    public static class Target {
        public Object value;
    }

    public static class StaticTarget {
        public static String shadowIn = "hello";
        public static String derived;
    }

    private static byte[] mixinBytes() {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_SUPER, MIXIN_INTERNAL, null,
                "java/lang/Object", null);
        cw.visitField(Opcodes.ACC_PRIVATE, "value", "Ljava/lang/Object;", null, null).visitEnd();

        String selfDesc = "()L" + Target.class.getName().replace('.', '/') + ";";
        var ctor = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitMethodInsn(Opcodes.INVOKEVIRTUAL, MIXIN_INTERNAL, "$self", selfDesc, false);
        ctor.visitFieldInsn(Opcodes.PUTFIELD, MIXIN_INTERNAL, "value", "Ljava/lang/Object;");
        ctor.visitInsn(Opcodes.RETURN);
        ctor.visitMaxs(3, 1);
        ctor.visitEnd();

        // An abstract method, so the alias must be made concrete before it can be instantiated.
        var abstractMethod = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "abstractThing", "()V", null, null);
        abstractMethod.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static IMixinInfo fakeInfo(ClassNode node) {
        return new IMixinInfo() {
            @Override
            public IMixinConfig getConfig() {
                return null;
            }

            @Override
            public String getName() {
                return MIXIN_NAME;
            }

            @Override
            public String getClassName() {
                return MIXIN_NAME;
            }

            @Override
            public String getClassRef() {
                return MIXIN_INTERNAL;
            }

            @Override
            public byte[] getClassBytes() {
                return mixinBytes();
            }

            @Override
            public boolean isDetachedSuper() {
                return false;
            }

            @Override
            public ClassNode getClassNode(int pass) {
                return node;
            }

            @Override
            public List<String> getTargetClasses() {
                return List.of(Target.class.getName());
            }

            @Override
            public int getPriority() {
                return 0;
            }

            @Override
            public MixinEnvironment.Phase getPhase() {
                return MixinEnvironment.Phase.DEFAULT;
            }
        };
    }

    @Test
    void abstractMixinWithSelfCallInitializesExistingObject() throws Exception {
        byte[] bytes = mixinBytes();
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        IMixinInfo info = fakeInfo(node);

        Target target = new Target();
        assertTrue(target.value == null);
        Field field = Target.class.getDeclaredField("value");

        LateMixinCompat.initializeInstanceFields(Target.class, List.of(field), List.of(info), LivePool.containing(target), true);

        assertSame(target, target.value, "the mixin constructor's $self() must return the existing target object");
    }

    @Test
    void staticInitializerCanReadTargetShadowStaticField() throws Exception {
        String name = "dev.pulse.live.TestStaticAlias";
        String internal = "dev/pulse/live/TestStaticAlias";
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internal, null, "java/lang/Object", null);
        var shadowIn = cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "shadowIn", "Ljava/lang/String;", null, null);
        shadowIn.visitAnnotation("Lorg/spongepowered/asm/mixin/Shadow;", false).visitEnd();
        shadowIn.visitEnd();
        cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "derived", "Ljava/lang/String;", null, null).visitEnd();
        var clinit = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        clinit.visitFieldInsn(Opcodes.GETSTATIC, internal, "shadowIn", "Ljava/lang/String;");
        clinit.visitFieldInsn(Opcodes.PUTSTATIC, internal, "derived", "Ljava/lang/String;");
        clinit.visitInsn(Opcodes.RETURN);
        clinit.visitMaxs(1, 0);
        clinit.visitEnd();
        cw.visitEnd();
        byte[] bytes = cw.toByteArray();
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        IMixinInfo info = new IMixinInfo() {
            @Override public IMixinConfig getConfig() { return null; }
            @Override public String getName() { return name; }
            @Override public String getClassName() { return name; }
            @Override public String getClassRef() { return internal; }
            @Override public byte[] getClassBytes() { return bytes; }
            @Override public boolean isDetachedSuper() { return false; }
            @Override public ClassNode getClassNode(int pass) { return node; }
            @Override public List<String> getTargetClasses() { return List.of(StaticTarget.class.getName()); }
            @Override public int getPriority() { return 0; }
            @Override public MixinEnvironment.Phase getPhase() { return MixinEnvironment.Phase.DEFAULT; }
        };
        StaticTarget.derived = null;
        Set<String> before = new HashSet<>(List.of("shadowInLjava/lang/String;"));
        List<String> errors = new ArrayList<>();
        LateMixinCompat.initializeStaticFields(StaticTarget.class, before, List.of(info), errors);
        assertEquals(List.of(), errors);
        assertEquals("hello", StaticTarget.derived, "the alias <clinit> must see the target's @Shadow static value");
    }

    public static class ShadowTarget {
        private String seed;
        public String derived;
    }

    public static class ShadowFieldMixin {
        private String seed;

        private String derived;

        public ShadowFieldMixin() {
            this.derived = this.seed;
        }
    }

    public static class PrimitiveShadowTarget {
        private int seed = 7;
        public int derived;
    }

    @Test
    void shadowPrimitiveFieldsCanBeReadAndWrittenInAliasConstructor() throws Exception {
        String name = "dev.pulse.live.TestPrimShadowMixin";
        String internal = "dev/pulse/live/TestPrimShadowMixin";
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internal, null, "java/lang/Object", null);
        cw.visitField(Opcodes.ACC_PRIVATE, "seed", "I", null, null)
                .visitAnnotation("Lorg/spongepowered/asm/mixin/Shadow;", false).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "derived", "I", null, null).visitEnd();
        var ctor = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        // this.seed = 99 (write through the shadow setter)
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitIntInsn(Opcodes.BIPUSH, 99);
        ctor.visitFieldInsn(Opcodes.PUTFIELD, internal, "seed", "I");
        // this.derived = this.seed (read through the shadow getter)
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitFieldInsn(Opcodes.GETFIELD, internal, "seed", "I");
        ctor.visitFieldInsn(Opcodes.PUTFIELD, internal, "derived", "I");
        ctor.visitInsn(Opcodes.RETURN);
        ctor.visitMaxs(2, 1);
        ctor.visitEnd();
        cw.visitEnd();
        byte[] bytes = cw.toByteArray();
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        IMixinInfo info = new IMixinInfo() {
            @Override public IMixinConfig getConfig() { return null; }
            @Override public String getName() { return name; }
            @Override public String getClassName() { return name; }
            @Override public String getClassRef() { return internal; }
            @Override public byte[] getClassBytes() { return bytes; }
            @Override public boolean isDetachedSuper() { return false; }
            @Override public ClassNode getClassNode(int pass) { return node; }
            @Override public List<String> getTargetClasses() { return List.of(PrimitiveShadowTarget.class.getName()); }
            @Override public int getPriority() { return 0; }
            @Override public MixinEnvironment.Phase getPhase() { return MixinEnvironment.Phase.DEFAULT; }
        };
        PrimitiveShadowTarget target = new PrimitiveShadowTarget();
        LateMixinCompat.initializeInstanceFields(PrimitiveShadowTarget.class,
                List.of(PrimitiveShadowTarget.class.getDeclaredField("derived")), List.of(info),
                LivePool.containing(target), true);
        Field seed = PrimitiveShadowTarget.class.getDeclaredField("seed");
        seed.setAccessible(true);
        assertEquals(99, seed.getInt(target), "the @Shadow primitive setter must write the target field");
        assertEquals(99, target.derived, "the @Shadow primitive getter must read the value just written");
    }

    @Test
    void shadowInstanceFieldIsReadFromTargetInAliasConstructor() throws Exception {
        // Build a raw mixin class with a @Shadow instance field "seed" and a derived field assigned in the constructor.
        // The source class below is compiled with both fields; mark "seed" as @Shadow with ASM so the raw shape matches.
        String name = "dev.pulse.live.TestShadowMixin";
        String internal = "dev/pulse/live/TestShadowMixin";
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internal, null, "java/lang/Object", null);
        cw.visitField(Opcodes.ACC_PRIVATE, "seed", "Ljava/lang/String;", null, null)
                .visitAnnotation("Lorg/spongepowered/asm/mixin/Shadow;", false).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "derived", "Ljava/lang/String;", null, null).visitEnd();
        var ctor = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitFieldInsn(Opcodes.GETFIELD, internal, "seed", "Ljava/lang/String;");
        ctor.visitFieldInsn(Opcodes.PUTFIELD, internal, "derived", "Ljava/lang/String;");
        ctor.visitInsn(Opcodes.RETURN);
        ctor.visitMaxs(2, 1);
        ctor.visitEnd();
        cw.visitEnd();
        byte[] bytes = cw.toByteArray();
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        IMixinInfo info = new IMixinInfo() {
            @Override public IMixinConfig getConfig() { return null; }
            @Override public String getName() { return name; }
            @Override public String getClassName() { return name; }
            @Override public String getClassRef() { return internal; }
            @Override public byte[] getClassBytes() { return bytes; }
            @Override public boolean isDetachedSuper() { return false; }
            @Override public ClassNode getClassNode(int pass) { return node; }
            @Override public List<String> getTargetClasses() { return List.of(ShadowTarget.class.getName()); }
            @Override public int getPriority() { return 0; }
            @Override public MixinEnvironment.Phase getPhase() { return MixinEnvironment.Phase.DEFAULT; }
        };
        ShadowTarget target = new ShadowTarget();
        Field seedField = ShadowTarget.class.getDeclaredField("seed");
        seedField.setAccessible(true);
        seedField.set(target, "live-seed");
        LateMixinCompat.initializeInstanceFields(ShadowTarget.class, List.of(ShadowTarget.class.getDeclaredField("derived")),
                List.of(info), LivePool.containing(target), true);
        assertEquals("live-seed", target.derived, "the alias constructor must read the target's @Shadow instance field");
    }

    public static class StaticHookTarget {
        public static int calls;

        public static void handler$0$test$onStaticInit(CallbackInfo ci) {
            calls++;
        }
    }

    static class StaticInitMixin {
        @Inject(method = "<clinit>", at = @At("RETURN"))
        private static void onStaticInit(CallbackInfo ci) {
            // raw mixin body is not used; the merged handler on the target is replayed
        }
    }

    @Test
    void staticInitializerInjectionIsReplayedOnAlreadyLoadedTarget() {
        try {
            byte[] classBytes = StaticInitMixin.class.getClassLoader()
                    .getResourceAsStream(StaticInitMixin.class.getName().replace('.', '/') + ".class").readAllBytes();
            ClassNode node = new ClassNode();
            new ClassReader(classBytes).accept(node, 0);
            IMixinInfo info = new IMixinInfo() {
                @Override public IMixinConfig getConfig() { return null; }
                @Override public String getName() { return StaticInitMixin.class.getName(); }
                @Override public String getClassName() { return StaticInitMixin.class.getName(); }
                @Override public String getClassRef() { return StaticInitMixin.class.getName().replace('.', '/'); }
                @Override public byte[] getClassBytes() { return classBytes; }
                @Override public boolean isDetachedSuper() { return false; }
                @Override public ClassNode getClassNode(int pass) { return node; }
                @Override public List<String> getTargetClasses() { return List.of(StaticHookTarget.class.getName()); }
                @Override public int getPriority() { return 0; }
                @Override public MixinEnvironment.Phase getPhase() { return MixinEnvironment.Phase.DEFAULT; }
            };
            StaticHookTarget.calls = 0;
            LateMixinCompat.replayStaticInitializers(StaticHookTarget.class, List.of(info));
            assertEquals(1, StaticHookTarget.calls, "the <clinit> @Inject handler must be invoked once");
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    public record StaticRecordTarget(int x) {
        public static String value;
    }

    @Test
    void recordStaticFieldIsInitializedThroughReflectionFallback() throws Exception {
        String name = "dev.pulse.live.TestRecordMixin";
        String internal = "dev/pulse/live/TestRecordMixin";
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internal, null, "java/lang/Object", null);
        cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "value", "Ljava/lang/String;", null, null).visitEnd();
        var clinit = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        clinit.visitLdcInsn("record-value");
        clinit.visitFieldInsn(Opcodes.PUTSTATIC, internal, "value", "Ljava/lang/String;");
        clinit.visitInsn(Opcodes.RETURN);
        clinit.visitMaxs(1, 0);
        clinit.visitEnd();
        cw.visitEnd();
        byte[] bytes = cw.toByteArray();
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        IMixinInfo info = new IMixinInfo() {
            @Override public IMixinConfig getConfig() { return null; }
            @Override public String getName() { return name; }
            @Override public String getClassName() { return name; }
            @Override public String getClassRef() { return internal; }
            @Override public byte[] getClassBytes() { return bytes; }
            @Override public boolean isDetachedSuper() { return false; }
            @Override public ClassNode getClassNode(int pass) { return node; }
            @Override public List<String> getTargetClasses() { return List.of(StaticRecordTarget.class.getName()); }
            @Override public int getPriority() { return 0; }
            @Override public MixinEnvironment.Phase getPhase() { return MixinEnvironment.Phase.DEFAULT; }
        };
        StaticRecordTarget.value = null;
        LateMixinCompat.initializeStaticFields(StaticRecordTarget.class, Set.of(), List.of(info), new ArrayList<>());
        assertEquals("record-value", StaticRecordTarget.value);
    }

    @Test
    void reactivationOnlyTouchesObjectsWithDefaultFields() throws Exception {
        byte[] bytes = mixinBytes();
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        IMixinInfo info = fakeInfo(node);

        Target fresh = new Target();
        Target alreadySet = new Target();
        Object marker = new Object();
        alreadySet.value = marker;
        Field field = Target.class.getDeclaredField("value");

        // Non-first load: only objects whose kept field is still default get caught up.
        LateMixinCompat.initializeInstanceFields(Target.class, List.of(field), List.of(info), LivePool.containing(fresh), false);
        assertSame(fresh, fresh.value);
        LateMixinCompat.initializeInstanceFields(Target.class, List.of(field), List.of(info), LivePool.containing(alreadySet), false);
        assertSame(marker, alreadySet.value, "a non-default field value must not be overwritten");
        assertEquals(marker, alreadySet.value);
    }
    public static class InnerStaticTarget {
        public static Object value;
    }

    public static class InnerInitMixin {
        public static final Object value = new SupplierImpl();

        private static final class SupplierImpl {
            @Override
            public String toString() {
                return "inner";
            }
        }
    }

    @Test
    void staticFieldInitializerUsingMixinInnerClassIsAliased() throws Exception {
        String className = InnerInitMixin.class.getName();
        byte[] classBytes = InnerInitMixin.class.getClassLoader()
                .getResourceAsStream(className.replace('.', '/') + ".class").readAllBytes();
        ClassNode node = new ClassNode();
        new ClassReader(classBytes).accept(node, 0);
        IMixinInfo info = new IMixinInfo() {
            @Override public IMixinConfig getConfig() { return null; }
            @Override public String getName() { return className; }
            @Override public String getClassName() { return className; }
            @Override public String getClassRef() { return className.replace('.', '/'); }
            @Override public byte[] getClassBytes() { return classBytes; }
            @Override public boolean isDetachedSuper() { return false; }
            @Override public ClassNode getClassNode(int pass) { return node; }
            @Override public List<String> getTargetClasses() { return List.of(InnerStaticTarget.class.getName()); }
            @Override public int getPriority() { return 0; }
            @Override public MixinEnvironment.Phase getPhase() { return MixinEnvironment.Phase.DEFAULT; }
        };
        List<String> errors = new ArrayList<>();
        InnerStaticTarget.value = null;
        LateMixinCompat.initializeStaticFields(InnerStaticTarget.class, Set.of(), List.of(info), errors);
        assertTrue(errors.isEmpty(), "unexpected errors: " + errors);
        assertTrue(InnerStaticTarget.value != null);
        assertEquals("inner", InnerStaticTarget.value.toString());
        assertTrue(InnerStaticTarget.value.getClass().getName().startsWith("dev.pulse.lateinit."),
                "inner class should be the remapped alias, was " + InnerStaticTarget.value.getClass().getName());
    }

}
