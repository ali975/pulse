package dev.pulse.agent;

import java.lang.instrument.Instrumentation;

/**
 * Tiny JVM agent. It runs before Minecraft and before Fabric Loader, and its only job is to hand the
 * {@link Instrumentation} instance to the Pulse core mod. The core lives in Fabric's Knot class loader and
 * cannot see this class directly, so the instance is published through the system properties table,
 * which every class loader shares.
 */
public final class PulseAgent {
    public static final String KEY = "pulse.instrumentation";

    private PulseAgent() {
    }

    public static void premain(String args, Instrumentation inst) {
        publish(inst);
    }

    public static void agentmain(String args, Instrumentation inst) {
        publish(inst);
    }

    private static void publish(Instrumentation inst) {
        System.getProperties().put(KEY, inst);
        System.setProperty("pulse.agent", "1");
    }
}
