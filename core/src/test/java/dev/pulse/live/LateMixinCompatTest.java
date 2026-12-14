package dev.pulse.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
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
}
