package dev.pulse.client;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;

import dev.pulse.PulseLog;
import dev.pulse.live.LiveMod;
import dev.pulse.live.LiveModLoader;

/**
 * Automated in-game checks, enabled only with -Dpulse.test.dir=...:
 * after joining a world it records what the live-loaded mods actually changed in the running game
 * (registry entries, non-vanilla blocks and entities around the player, values published by the test mods),
 * takes a screenshot and optionally quits. With -Dpulse.test.localLoad=dir it loads jars at the title screen
 * without any server, which isolates the loader from networking.
 */
final class TestHarness {
    private static Path out;
    private static int joinedTicks = -1;
    private static int titleTicks;
    private static int consentTicks;
    private static boolean localDone;
    /** Servers to visit one after another after the first join (-Dpulse.test.hops=host:port,host:port). */
    private static List<String> hops = List.of();
    private static int hop;
    private static int leftTicks = -1;
    private static boolean initialized;
    private static boolean joinFailed;
    private static int failedTicks;
    private static int retriesLeft;
    private static String retryAddress;

    private TestHarness() {
    }

    /** A configuration-phase rejection never fires JOIN; let automated runs still exit and be classified. */
    static void notifyJoinFailed() {
        if (!initialized) return;
        joinFailed = true;
        failedTicks = 0;
    }

    static void init() {
        String dir = System.getProperty("pulse.test.dir");
        if (dir == null) return;
        initialized = true;
        out = Path.of(dir);
        int wait = Integer.getInteger("pulse.test.ticks", 120);
        boolean quit = Boolean.getBoolean("pulse.test.quit");
        boolean consent = Boolean.getBoolean("pulse.test.consent");
        boolean inventory = Boolean.getBoolean("pulse.test.inventory");
        String local = System.getProperty("pulse.test.localLoad");
        String hopList = System.getProperty("pulse.test.hops", "");
        if (!hopList.isBlank()) hops = List.of(hopList.split(","));
        retriesLeft = Integer.getInteger("pulse.test.retries", 0);
        retryAddress = System.getProperty("pulse.test.retryAddress");

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            joinedTicks = 0;
            joinFailed = false;
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (consent && mc.gui.overlay() == null && mc.gui.screen() instanceof ConsentScreen screen) {
                consentTicks++;
                if (consentTicks == 20) {
                    System.setProperty("pulsetest.consent.shown", "true");
                    try {
                        Files.createDirectories(out.resolve("screenshots"));
                    } catch (IOException e) {
                        PulseLog.LOG.error("Cannot create screenshot directory", e);
                    }
                    Screenshot.grab(out.toFile(), "shot-consent.png", mc.gameRenderer.mainRenderTarget(), 1,
                            msg -> PulseLog.LOG.info("[test] screenshot: {}", msg.getString()));
                } else if (consentTicks == 40) {
                    for (var child : screen.children()) {
                        if (child instanceof Button button && button.getMessage().getString().equals("Load and join")) {
                            System.setProperty("pulsetest.consent.accepted", "true");
                            button.onPress(null); // The button callback does not consume the input object.
                            break;
                        }
                    }
                }
            }
            if (local != null && !localDone && mc.level == null && mc.gui.overlay() == null) {
                if (++titleTicks == 40) {
                    localDone = true;
                    localLoad(mc, Path.of(local));
                }
            }
            if (leftTicks >= 0 && mc.level == null && mc.gui.overlay() == null) {
                leftTicks++;
                if (leftTicks == 60) {
                    reportUnloaded(mc, "left-" + hop);
                } else if (leftTicks == 80) {
                    leftTicks = -1;
                    String address = hops.get(hop - 1);
                    var data = new net.minecraft.client.multiplayer.ServerData("Pulse hop " + hop, address,
                            net.minecraft.client.multiplayer.ServerData.Type.OTHER);
                    net.minecraft.client.gui.screens.ConnectScreen.startConnecting(new TitleScreen(), mc,
                            net.minecraft.client.multiplayer.resolver.ServerAddress.parseString(address), data, false, null);
                }
            }
            if (joinedTicks < 0) {
                if (joinFailed && ++failedTicks == 60) {
                    if (retriesLeft > 0 && retryAddress != null && !retryAddress.isBlank()) {
                        retriesLeft--;
                        joinFailed = false;
                        failedTicks = 0;
                        PulseLog.LOG.info("[test] join failed during configuration; retrying {}", retryAddress);
                        var data = new net.minecraft.client.multiplayer.ServerData("Pulse retry", retryAddress,
                                net.minecraft.client.multiplayer.ServerData.Type.OTHER);
                        net.minecraft.client.gui.screens.ConnectScreen.startConnecting(new TitleScreen(), mc,
                                net.minecraft.client.multiplayer.resolver.ServerAddress.parseString(retryAddress), data, false, null);
                    } else if (Boolean.getBoolean("pulse.test.quit")) {
                        PulseLog.LOG.info("[test] join failed during configuration; quitting for the test harness");
                        mc.stop();
                    }
                }
                return;
            }
            joinedTicks++;
            if (inventory && joinedTicks == wait - 20 && mc.player != null) {
                mc.gui.setScreen(new InventoryScreen(mc.player));
            }
            if (Boolean.getBoolean("pulse.test.reloadInGame") && joinedTicks == wait / 2) {
                PulseLog.LOG.info("[test] forcing a resource reload in game");
                mc.reloadResourcePacks();
            }
            if (joinedTicks == wait) {
                report(mc, hop == 0 ? "join" : "hop" + hop);
            } else if (joinedTicks == wait + 40 && hop < hops.size()) {
                // Leave and go to the next server in the list.
                hop++;
                joinedTicks = -1;
                leftTicks = 0;
                mc.disconnectFromWorld(net.minecraft.network.chat.Component.literal("Pulse hop test"));
            } else if (joinedTicks == wait + 40 && quit) {
                mc.stop();
            }
        });
    }

    private static void localLoad(Minecraft mc, Path dir) {
        List<Path> jars = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            s.filter(p -> p.toString().endsWith(".jar")).sorted().forEach(jars::add);
        } catch (IOException e) {
            PulseLog.LOG.error("localLoad: cannot list {}", dir, e);
            return;
        }
        var report = LiveModLoader.load(jars, JoinFlow.dir().resolve("nested"), line -> PulseLog.LOG.info("[local] {}", line));
        System.setProperty("pulse.lastJoin", (report.ok() ? "ok: " : "failed: ") + report.errors());
        ClientRefresh.afterLoad(mc).whenComplete((v, t) -> mc.execute(() -> {
            report(mc, "local");
            if (Boolean.getBoolean("pulse.test.world")) {
                // A brand-new singleplayer world: the integrated server starts after the mods were loaded live.
                var settings = new LevelSettings("Pulse Test", GameType.CREATIVE,
                        new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT);
                String folder = "PulseTest-" + System.currentTimeMillis();
                mc.createWorldOpenFlows().createFreshLevel(folder, settings, new WorldOptions(42L, false, false),
                        registries -> registries.lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                        new TitleScreen());
            } else if (Boolean.getBoolean("pulse.test.quit")) {
                joinedTicks = Integer.getInteger("pulse.test.ticks", 120);
            }
        }));
    }

    /** Calls the vanilla enum pattern switch Sodium's meshing trips over, once per Direction constant. */
    static String probeDirectionSwitch() {
        StringBuilder out = new StringBuilder();
        for (var d : net.minecraft.core.Direction.values()) {
            try {
                net.minecraft.client.resources.model.geometry.QuadCollection.EMPTY.getQuads(d);
            } catch (Throwable t) {
                out.append(d).append("(ordinal ").append(d.ordinal()).append(")->").append(t.getClass().getSimpleName()).append(' ');
            }
        }
        if (!out.isEmpty()) {
            try {
                out.append("| valueOf==NORTH ").append(net.minecraft.core.Direction.valueOf("NORTH") == net.minecraft.core.Direction.NORTH);
            } catch (Throwable t) { out.append("| valueOf threw ").append(t); }
            try {
                var lookup = java.lang.invoke.MethodHandles.privateLookupIn(net.minecraft.client.resources.model.geometry.QuadCollection.class, java.lang.invoke.MethodHandles.lookup());
                Object r = Enum.EnumDesc.of(java.lang.constant.ClassDesc.of("net.minecraft.core.Direction"), "NORTH").resolveConstantDesc(lookup);
                out.append(" | EnumDesc resolve same=").append(r == net.minecraft.core.Direction.NORTH).append(" class=").append(r.getClass().getClassLoader());
            } catch (Throwable t) { out.append(" | EnumDesc resolve threw ").append(t); }
            try {
                var D = net.minecraft.core.Direction.class;
                out.append(" | values=").append(D.getEnumConstants() == null ? "null" : java.util.Arrays.toString(java.util.Arrays.stream(D.getEnumConstants()).map(Enum::name).toArray()));
                out.append(" values()=").append(net.minecraft.core.Direction.values().length).append(" NORTH.name()=").append(net.minecraft.core.Direction.NORTH.name());
                java.util.List<String> statics = new java.util.ArrayList<>();
                for (var fl : D.getDeclaredFields()) if (fl.isEnumConstant() || fl.getName().contains("VALUES")) statics.add(fl.getName());
                out.append(" fields=").append(statics);
            } catch (Throwable t) { out.append(" | enum probe threw ").append(t); }
            out.append(" | Direction loader=").append(net.minecraft.core.Direction.class.getClassLoader());
        }
        return out.isEmpty() ? "ok" : out.toString();
    }

    /** After leaving: what is still connected to the game from the switched-off mods. */
    private static void reportUnloaded(Minecraft mc, String tag) {
        List<String> lines = new ArrayList<>();
        lines.add("unload: " + System.getProperty("pulse.lastUnload", "(none)"));
        for (LiveMod mod : LiveModLoader.loaded()) {
            lines.add("live mod: " + mod + " active=" + mod.active + " FabricLoader.isModLoaded=" + net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded(mod.id()));
        }
        boolean field = false;
        for (var f : net.minecraft.client.gui.Hud.class.getDeclaredFields()) if (f.getName().contains("pulsetest")) field = true;
        lines.add("Hud has live-mixin field: " + field);
        lines.add("glow_cube still registered: " + BuiltInRegistries.BLOCK.containsKey(Identifier.fromNamespaceAndPath("pulse_blocktest", "glow_cube")));
        lines.add("glow_cube texture in resources: " + mc.getResourceManager().getResource(
                Identifier.fromNamespaceAndPath("pulse_blocktest", "textures/block/glow_cube.png")).isPresent());
        lines.add("key mappings: " + mc.options.keyMappings.length);
        lines.add("direction switch probe: " + probeDirectionSwitch());
        try {
            Files.createDirectories(out);
            Files.write(out.resolve("report-" + tag + ".txt"), lines);
        } catch (IOException e) {
            PulseLog.LOG.error("Cannot write report", e);
        }
        lines.forEach(l -> PulseLog.LOG.info("[test] {}", l));
    }

    private static void report(Minecraft mc, String tag) {
        List<String> lines = new ArrayList<>();
        lines.add("result: " + System.getProperty("pulse.lastJoin", "(no pulse join)"));
        for (LiveMod mod : LiveModLoader.loaded()) {
            lines.add("live mod: " + mod + " entrypoints=" + mod.entrypoints + " mixinConfigs=" + mod.mixinConfigs + " registered=" + mod.registered);
            mod.registered.values().forEach(ids -> ids.forEach(id ->
                    lines.add("  in BLOCK? " + BuiltInRegistries.BLOCK.containsKey(id) + " ITEM? " + BuiltInRegistries.ITEM.containsKey(id)
                            + " ENTITY? " + BuiltInRegistries.ENTITY_TYPE.containsKey(id) + " -> " + id)));
        }
        Map<Object, Object> props = new TreeMap<>();
        System.getProperties().forEach((k, v) -> {
            if (k.toString().startsWith("pulsetest.")) props.put(k, v);
        });
        props.forEach((k, v) -> lines.add("prop " + k + " = " + v));
        if (Boolean.getBoolean("pulse.test.directionScan")) try {
            java.util.Set<Object> real = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            real.addAll(java.util.Arrays.asList(net.minecraft.core.Direction.values()));
            int bad = 0;
            var instr = (java.lang.instrument.Instrumentation) System.getProperties().get("pulse.instrumentation");
            Class<?>[] all = instr != null ? instr.getAllLoadedClasses() : new Class<?>[0];
            for (Class<?> c : all) {
                if (c.getName().startsWith("java.") || c.getName().startsWith("jdk.") || c.getName().startsWith("sun.")) continue;
                java.lang.reflect.Field[] fs;
                try { fs = c.getDeclaredFields(); } catch (Throwable t) { continue; }
                for (var f : fs) {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    if (f.getType() != net.minecraft.core.Direction.class && f.getType() != net.minecraft.core.Direction[].class) continue;
                    try {
                        f.setAccessible(true);
                        Object v = f.get(null);
                        java.util.List<Object> vals = v instanceof Object[] arr ? java.util.Arrays.asList(arr) : java.util.Collections.singletonList(v);
                        for (Object o : vals) if (o != null && !real.contains(o)) {
                            if (bad++ < 8) lines.add("foreign Direction in " + c.getName() + "#" + f.getName() + " loader=" + c.getClassLoader());
                            break;
                        }
                    } catch (Throwable ignored) {}
                }
            }
            lines.add("foreign Direction fields = " + bad + " (classes scanned " + all.length + ")");
        } catch (Throwable t) { lines.add("direction scan failed: " + t); }
        lines.add("direction switch probe: " + probeDirectionSwitch());
        lines.add("runtime namespace = " + net.fabricmc.loader.impl.launch.FabricLauncherBase.getLauncher().getMappingConfiguration().getRuntimeNamespace()
                + ", tweaker targets HolderSet$Named = " + net.fabricmc.loader.impl.FabricLoaderImpl.INSTANCE.getClassTweaker().getTargets().contains("net/minecraft/core/HolderSet$Named"));
        for (var ctor : net.minecraft.core.HolderSet.Named.class.getDeclaredConstructors()) {
            lines.add("access HolderSet$Named" + java.util.Arrays.toString(ctor.getParameterTypes()) + " = " + java.lang.reflect.Modifier.toString(ctor.getModifiers()));
        }

        if (mc.player != null && mc.level != null) {
            BlockPos p = mc.player.blockPosition();
            lines.add("player at " + p + " yaw " + mc.player.getYRot());
            Map<String, Integer> blocks = new TreeMap<>();
            for (BlockPos q : BlockPos.betweenClosed(p.offset(-6, -3, -6), p.offset(6, 4, 6))) {
                BlockState state = mc.level.getBlockState(q);
                Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                if (!id.getNamespace().equals("minecraft")) blocks.merge(id + " @" + q.immutable(), 1, Integer::sum);
            }
            blocks.keySet().forEach(b -> lines.add("block " + b));
            for (Entity e : mc.level.entitiesForRendering()) {
                Identifier id = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
                if (!id.getNamespace().equals("minecraft")) {
                    lines.add("entity " + id + " at " + e.blockPosition() + " renderer=" + mc.getEntityRenderDispatcher().getRenderer(e).getClass().getName());
                }
            }
        }
        try {
            Files.createDirectories(out);
            Files.write(out.resolve("report-" + tag + ".txt"), lines);
        } catch (IOException e) {
            PulseLog.LOG.error("Cannot write report", e);
        }
        lines.forEach(l -> PulseLog.LOG.info("[test] {}", l));
        File dir = out.toFile();
        Screenshot.grab(dir, "shot-" + tag + ".png", mc.gameRenderer.mainRenderTarget(), 1, msg -> PulseLog.LOG.info("[test] screenshot: {}", msg.getString()));
    }
}
