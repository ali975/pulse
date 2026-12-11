package dev.pulse.test.mixin;

import net.fabricmc.api.ClientModInitializer;

public final class MixinTestClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        System.setProperty("pulsetest.mixin.init", "true");
    }
}
