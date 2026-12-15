package dev.pulse.client;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import it.unimi.dsi.fastutil.objects.Reference2ReferenceMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.level.block.Block;

import org.joml.Matrix4f;

import dev.pulse.PulseLog;
import dev.pulse.live.EventReplay;
import dev.pulse.live.LiveMod;
import dev.pulse.live.LiveModLoader;
import dev.pulse.live.Reflect;

/**
 * Client state that Minecraft builds once at startup and that late mods need rebuilt:
 * key mappings (controls list), creative tab contents and every resource-driven system (models, textures,
 * sounds, languages, entity/block-entity renderers, model layers, particles), which the resource reload rebuilds.
 */
final class ClientRefresh {
    private ClientRefresh() {
    }

    /** Key mappings that live mods added; taken out of the controls list when those mods are switched off. */
    private static final List<KeyMapping> LATE_KEYS = new ArrayList<>();
    private static boolean jeiInitialized;

    /** Removes the key mappings of switched-off mods from the controls list and from Fabric's own list. */
    static void removeKeys(Minecraft mc, Collection<LiveMod> mods) {
        java.util.Set<KeyMapping> gone = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (LiveMod mod : mods) for (Object o : mod.contributions) if (o instanceof KeyMapping k) gone.add(k);
        if (gone.isEmpty()) return;
        try {
            KeyMapping[] kept = java.util.Arrays.stream(mc.options.keyMappings).filter(k -> !gone.contains(k)).toArray(KeyMapping[]::new);
            Map<String, KeyMapping> all = Reflect.getStatic(KeyMapping.class, "ALL");
            all.values().removeIf(gone::contains);
            List<KeyMapping> modded = Reflect.getStatic(Class.forName("net.fabricmc.fabric.impl.client.keymapping.KeyMappingRegistryImpl"), "MODDED_KEY_BINDINGS");
            modded.removeIf(gone::contains);
            LATE_KEYS.removeIf(gone::contains);
            Reflect.field(mc.options.getClass(), "keyMappings").set(mc.options, kept);
            KeyMapping.resetMapping();
            PulseLog.LOG.info("Removed {} key mappings of switched-off mods", gone.size());
        } catch (ReflectiveOperationException | RuntimeException e) {
            PulseLog.LOG.warn("Cannot remove key mappings", e);
        }
    }

    /** Gives switched-on mods their key mappings back in Fabric's list; {@link #refreshKeyMappings} then merges them. */
    private static void restoreKeys() {
        try {
            List<KeyMapping> modded = Reflect.getStatic(Class.forName("net.fabricmc.fabric.impl.client.keymapping.KeyMappingRegistryImpl"), "MODDED_KEY_BINDINGS");
            for (LiveMod mod : LiveModLoader.loaded()) {
                if (!mod.active) continue;
                for (Object o : mod.contributions) if (o instanceof KeyMapping k && !modded.contains(k)) modded.add(k);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            PulseLog.LOG.warn("Cannot restore key mappings", e);
        }
    }

    /** After a switch-off with nothing loaded in its place: reload resources without the mods' packs. */
    static CompletableFuture<Void> afterUnload(Minecraft mc) {
        try {
            Reflect.field(CreativeModeTabs.class, "CACHED_PARAMETERS").set(null, null);
        } catch (IllegalAccessException e) {
            PulseLog.LOG.warn("Cannot reset creative tabs", e);
        }
        return mc.reloadResourcePacks();
    }

    static CompletableFuture<Void> afterLoad(Minecraft mc) {
        restoreKeys();
        refreshKeyMappings(mc);
        try {
            initializeJeiLifecycle(mc);
            initializeLateWorldRenderer(mc);
            initializeLateBlockColors(mc);
            initializeLateProjection(mc);
            Reflect.field(CreativeModeTabs.class, "CACHED_PARAMETERS").set(null, null);
        } catch (Throwable t) {
            return CompletableFuture.failedFuture(t);
        }
        clearFadingLoadingOverlay(mc);
        CompletableFuture<Void> reload = mc.reloadResourcePacks();
        List<String> lifecycleErrors = new ArrayList<>();
        // CLIENT_STARTED originally fires after the initial resource reload; replay late listeners at the same point,
        // after this reload has rebuilt models, textures, sounds and languages for the newly loaded mods.
        return reload.thenRun(() -> {
            EventReplay.replayLatest(lifecycleErrors);
            if (!lifecycleErrors.isEmpty()) {
                throw new IllegalStateException(String.join("\n", lifecycleErrors));
            }
        });
    }


    /**
     * Quick-play connections start while the initial LoadingOverlay is still fading out. Minecraft would then defer
     * {@link Minecraft#reloadResourcePacks()} until the overlay disappears, and a late mod's first client tick can
     * run (and look for its own resources) before that happens. The resource reload behind the overlay is already
     * finished when the overlay is fading ({@code fadeOutStart != -1}), so removing the visual overlay is safe.
     */
    private static void clearFadingLoadingOverlay(Minecraft mc) {
        if (!(mc.gui.overlay() instanceof LoadingOverlay overlay)) return;
        try {
            long fadeOutStart = (Long) Reflect.field(overlay.getClass(), "fadeOutStart").get(overlay);
            if (fadeOutStart == -1L) return; // still loading resources; Minecraft's normal deferral is correct
            mc.gui.setOverlay(null);
            PulseLog.LOG.info("Cleared the finished loading overlay so late-mod resources reload immediately");
        } catch (ReflectiveOperationException | RuntimeException e) {
            PulseLog.LOG.debug("Cannot inspect the loading overlay: {}", e.toString());
        }
    }

    /** Replays JEI's own constructor-time resource-listener event on the already-created Minecraft object. */
    private static void initializeJeiLifecycle(Minecraft mc) throws ReflectiveOperationException {
        if (LiveModLoader.loadedById("jei") == null || jeiInitialized) return;
        Object event = Reflect.getStatic(Reflect.type("mezz.jei.fabric.events.JeiLifecycleEvents"),
                "REGISTER_RESOURCE_RELOAD_LISTENER");
        Object listener = event.getClass().getMethod("invoker").invoke(event);
        Class<?> type = Reflect.type("mezz.jei.fabric.events.JeiLifecycleEvents$RegisterResourceReloadListener");
        type.getMethod("registerResourceReloadListener", ReloadableResourceManager.class, TextureManager.class)
                .invoke(listener, Reflect.get(mc, "resourceManager"), Reflect.get(mc, "textureManager"));
        jeiInitialized = true; // JEI's listener lives on after a switch-off; registering it twice throws
        PulseLog.LOG.info("Replayed JEI's resource-listener registration on the existing Minecraft object");
    }

    /** Replays constructor-time renderer setup on the LevelRenderer that existed before Sodium arrived. */
    private static void initializeLateWorldRenderer(Minecraft mc) throws ReflectiveOperationException {
        if (LiveModLoader.loadedById("sodium") == null) return;
        Object levelRenderer = mc.levelRenderer;
        var rendererField = Reflect.field(levelRenderer.getClass(), "renderer");
        if (rendererField.get(levelRenderer) != null) return;
        Object renderer = Reflect.construct(Reflect.type("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer"),
                new Class<?>[]{Minecraft.class}, mc);
        rendererField.set(levelRenderer, renderer);
        Reflect.field(levelRenderer.getClass(), "multiDrawIndirectAvailable").setBoolean(levelRenderer, false);
        PulseLog.LOG.info("Initialized Sodium's world renderer on the existing LevelRenderer");
    }

    private static void initializeLateProjection(Minecraft mc) throws IllegalAccessException {
        if (LiveModLoader.loadedById("sodium") == null) return;
        Object gameRenderer = mc.gameRenderer;
        var projection = Reflect.field(gameRenderer.getClass(), "projection");
        if (projection.get(gameRenderer) == null) projection.set(gameRenderer, new Matrix4f());

        Object fogRenderer = Reflect.get(gameRenderer, "fogRenderer");
        var parameters = Reflect.field(fogRenderer.getClass(), "parameters");
        if (parameters.get(fogRenderer) == null) {
            parameters.set(fogRenderer, Reflect.getStatic(Reflect.type("net.caffeinemc.mods.sodium.client.util.FogParameters"), "NONE"));
        }
        PulseLog.LOG.info("Initialized Sodium's projection and fog state on the existing GameRenderer");
    }

    @SuppressWarnings("unchecked")
    private static void initializeLateBlockColors(Minecraft mc) throws IllegalAccessException {
        if (LiveModLoader.loadedById("sodium") == null) return;
        BlockColors colors = mc.getBlockColors();
        var providersField = Reflect.field(colors.getClass(), "blocksToColor");
        var overridesField = Reflect.field(colors.getClass(), "overridenBlocks");
        if (providersField.get(colors) != null && overridesField.get(colors) != null) return;

        Reference2ReferenceMap<Block, BlockTintSource[]> providers = new Reference2ReferenceOpenHashMap<>();
        ReferenceSet<Block> overrides = new ReferenceOpenHashSet<>();
        Map<Block, List<BlockTintSource>> vanilla = (Map<Block, List<BlockTintSource>>) Reflect.get(colors, "sources");
        vanilla.forEach((block, layers) -> providers.put(block, layers.toArray(BlockTintSource[]::new)));
        providersField.set(colors, providers);
        overridesField.set(colors, overrides);
        PulseLog.LOG.info("Initialized Sodium's block color registry on the existing BlockColors ({} vanilla entries)", vanilla.size());
    }

    private static void refreshKeyMappings(Minecraft mc) {
        try {
            Class<?> registry = Class.forName("net.fabricmc.fabric.impl.client.keymapping.KeyMappingRegistryImpl");
            KeyMapping[] current = mc.options.keyMappings;
            KeyMapping[] merged = Reflect.callStatic(registry, "process", new Class<?>[]{KeyMapping[].class}, (Object) current);
            if (merged.length != current.length) {
                java.util.Set<KeyMapping> before = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                java.util.Collections.addAll(before, current);
                Map<String, KeyMapping> all = Reflect.getStatic(KeyMapping.class, "ALL");
                for (KeyMapping key : merged) {
                    if (before.contains(key)) continue;
                    LATE_KEYS.add(key);
                    all.put(key.getName(), key); // back in after a switch-off removed it
                }
                Reflect.field(mc.options.getClass(), "keyMappings").set(mc.options, merged);
                KeyMapping.resetMapping();
                PulseLog.LOG.info("Added {} key mappings", merged.length - current.length);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            PulseLog.LOG.warn("Cannot refresh key mappings", e);
        }
    }
}
