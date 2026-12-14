package dev.pulse.client;

import net.minecraft.client.Minecraft;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;

import dev.pulse.PulseLog;
import dev.pulse.live.LivePump;
import dev.pulse.live.LiveSession;
import dev.pulse.net.PulsePayloads;

/**
 * Client side of Pulse.
 *
 * <p>Session policy: leaving a server does nothing heavy, so going back to the same server is instant. Mods are
 * switched off only when the next connection does not need them: a Pulse server's manifest names what it wants
 * (see {@link JoinFlow}); a connection without a manifest (a normal server or singleplayer) wants none.
 */
public final class PulseClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientConfigurationNetworking.registerGlobalReceiver(PulsePayloads.Manifest.TYPE, (payload, context) -> {
            JoinFlow.ServerIdentity identity = JoinFlow.ServerIdentity.capture(context.packetListener());
            Minecraft.getInstance().execute(() -> JoinFlow.onManifest(payload, identity));
        });
        ClientConfigurationNetworking.registerGlobalReceiver(PulsePayloads.FileData.TYPE,
                (payload, context) -> JoinFlow.onFile(payload));
        ClientConfigurationConnectionEvents.INIT.register((handler, client) -> JoinFlow.onConnectionInit());
        ClientConfigurationConnectionEvents.COMPLETE.register((handler, client) -> {
            if (!JoinFlow.sawManifest) client.execute(() -> switchOffAll(client, "a server without Pulse content"));
        });
        ClientConfigurationConnectionEvents.DISCONNECT.register((handler, client) -> {
            JoinFlow.reset();
            if (Boolean.getBoolean("pulse.switchOffOnLeave")) client.execute(() -> switchOffAll(client, "leaving"));
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            if (Boolean.getBoolean("pulse.switchOffOnLeave")) client.execute(() -> switchOffAll(client, "leaving"));
        });

        // Long loads run on the window's thread: keep processing window events so Windows never marks the
        // game "Not responding" (and closes it) while large mods are being applied. pumpEvents drops keyboard
        // and mouse input and handles only window events, so nothing reaches game code mid-load. The handler is
        // read lazily: client entrypoints run while Minecraft's constructor is still filling its fields.
        LivePump.install(() -> {
            Object sdl = dev.pulse.live.Reflect.get(Minecraft.getInstance(), "sdlEventHandler");
            if (sdl != null) com.mojang.blaze3d.systems.RenderSystem.pumpEvents((com.mojang.blaze3d.platform.SDLEventHandler) sdl);
        });
        TestHarness.init();
        PulseLog.LOG.info("Pulse client ready");
    }

    private static void switchOffAll(Minecraft client, String reason) {
        var off = LiveSession.unwanted(java.util.Set.of());
        if (off.isEmpty()) return;
        PulseLog.LOG.info("Switching off {} live mods for {}", off.size(), reason);
        LiveSession.Change change = LiveSession.deactivate(off);
        ClientRefresh.removeKeys(client, off.stream().filter(m -> !m.active).toList());
        if (change.mods() == 0) return;
        ClientRefresh.afterUnload(client).whenComplete((v, t) -> {
            if (t != null) PulseLog.LOG.error("Resource reload after switching mods off failed", t);
            System.setProperty("pulse.lastUnload", (change.ok() && t == null ? "ok: " : "failed: ") + change.mods() + " mods, "
                    + change.classes() + " classes, " + change.listeners() + " listeners " + change.errors());
        });
    }
}
