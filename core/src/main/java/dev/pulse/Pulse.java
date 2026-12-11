package dev.pulse;

import net.fabricmc.api.ModInitializer;

import dev.pulse.live.Instr;
import dev.pulse.net.PulsePayloads;
import dev.pulse.server.PulseServer;

public final class Pulse implements ModInitializer {
    @Override
    public void onInitialize() {
        PulsePayloads.register();
        PulseServer.init();
        PulseLog.LOG.info("Pulse ready (agent: {}, enhanced redefinition: {}, VM: {})",
                Instr.agentPresent(), Instr.enhancedRedefinition(), Instr.vm());
    }
}
