package dev.pulse.live;

import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.management.ManagementFactory;
import java.util.List;

/**
 * Access to the JVM's class redefinition, published by the Pulse agent.
 * Structural redefinition (adding fields and methods to loaded classes) needs JetBrains Runtime started with
 * -XX:+AllowEnhancedClassRedefinition; without it only method bodies can change, which is not enough for mixins.
 */
public final class Instr {
    private static Instrumentation instrumentation;

    private Instr() {
    }

    public static synchronized Instrumentation get() {
        if (instrumentation == null) {
            Object value = System.getProperties().get("pulse.instrumentation");
            if (!(value instanceof Instrumentation inst)) {
                throw new IllegalStateException("Pulse agent is not attached (start the game with -javaagent:pulse-agent.jar)");
            }
            instrumentation = inst;
        }
        return instrumentation;
    }

    public static boolean agentPresent() {
        return System.getProperties().get("pulse.instrumentation") instanceof Instrumentation;
    }

    public static boolean enhancedRedefinition() {
        List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
        return args.contains("-XX:+AllowEnhancedClassRedefinition");
    }

    public static String vm() {
        return System.getProperty("java.vm.name") + " " + System.getProperty("java.runtime.version");
    }

    public static void redefine(List<ClassDefinition> definitions) throws Exception {
        if (definitions.isEmpty()) return;
        get().redefineClasses(definitions.toArray(ClassDefinition[]::new));
    }

    public static Class<?> loaded(String name, ClassLoader loader) {
        for (Class<?> c : get().getInitiatedClasses(loader)) {
            if (c.getName().equals(name)) return c;
        }
        return null;
    }
}
