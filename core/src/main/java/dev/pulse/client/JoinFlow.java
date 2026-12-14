package dev.pulse.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;

import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import dev.pulse.PulseLog;
import dev.pulse.live.LiveMod;
import dev.pulse.live.LiveModLoader;
import dev.pulse.live.LiveSession;
import dev.pulse.net.PulsePayloads;
import dev.pulse.net.PulsePayloads.ModEntry;

/** One join attempt: manifest -> consent -> download -> live load -> resource reload -> done. */
final class JoinFlow {
    private static JoinFlow current;

    private final Minecraft mc = Minecraft.getInstance();
    private final PulsePayloads.Manifest manifest;
    private final Map<String, ModEntry> waiting = new LinkedHashMap<>();
    private final List<Path> toLoad = new ArrayList<>();
    private final AtomicInteger received = new AtomicInteger();
    private LoadingScreen screen;
    private long started;

    private JoinFlow(PulsePayloads.Manifest manifest) {
        this.manifest = manifest;
    }

    static Path dir() {
        return FabricLoader.getInstance().getGameDir().resolve(".pulse");
    }

    /** Whether the current connection is a Pulse server (it sent a manifest). */
    static boolean sawManifest;

    static void onManifest(PulsePayloads.Manifest manifest) {
        sawManifest = true;
        current = new JoinFlow(manifest);
        current.begin();
    }

    static void onFile(PulsePayloads.FileData file) {
        JoinFlow flow = current;
        if (flow != null) flow.receive(file);
    }

    static void reset() {
        current = null;
    }

    private String serverKey() {
        ServerData data = mc.getCurrentServer();
        return data != null ? data.ip : manifest.serverName();
    }

    private void begin() {
        started = System.nanoTime();
        List<ModEntry> needed = new ArrayList<>();
        List<String> conflicts = new ArrayList<>();
        for (ModEntry entry : manifest.mods()) {
            LiveMod live = LiveModLoader.loadedById(entry.id());
            if (live != null) {
                if (!live.sha256.equals(entry.sha256())) {
                    conflicts.add(entry.id() + " (version " + live.version() + " was loaded earlier in this game; restart Minecraft to switch)");
                } else if (!live.active) {
                    needed.add(entry); // switched off after an earlier server; comes back from the local cache
                }
                continue;
            }
            ModContainer installed = FabricLoader.getInstance().getModContainer(entry.id()).orElse(null);
            if (installed != null) {
                if (!installed.getMetadata().getVersion().getFriendlyString().equals(entry.version())) {
                    conflicts.add(entry.id() + " (you have " + installed.getMetadata().getVersion().getFriendlyString() + ", server has " + entry.version() + ")");
                }
                continue;
            }
            needed.add(entry);
        }
        if (!conflicts.isEmpty()) {
            finish(false, "Version conflicts: " + String.join(", ", conflicts));
            return;
        }
        if (needed.isEmpty()) {
            List<LiveMod> off = LiveSession.unwanted(wantedIds());
            if (off.isEmpty()) {
                finish(true, "all content already present");
                return;
            }
            screen = new LoadingScreen(manifest.serverName());
            mc.gui.setScreen(screen);
            String switched = switchOff(off);
            if (lastSwitchedOff == 0) {
                finish(true, "all content already present; " + switched);
                return;
            }
            ClientRefresh.afterUnload(mc).whenComplete((v, t) -> mc.execute(() ->
                    finish(t == null, t == null ? "all content already present; " + switched : "Resource reload failed: " + t)));
            return;
        }

        List<String> hashes = needed.stream().map(ModEntry::sha256).toList();
        TrustStore trust = new TrustStore(dir().resolve("trust.json"));
        if (Boolean.getBoolean("pulse.autoTrust") || trust.isTrusted(serverKey(), hashes)) {
            start(needed);
        } else {
            mc.gui.setScreen(new ConsentScreen(manifest.serverName(), needed, yes -> {
                if (yes) {
                    trust.trust(serverKey(), hashes);
                    start(needed);
                } else {
                    ClientConfigurationNetworking.send(new PulsePayloads.Request(false, List.of()));
                }
            }));
        }
    }

    private void start(List<ModEntry> needed) {
        screen = new LoadingScreen(manifest.serverName());
        mc.gui.setScreen(screen);
        List<String> missing = new ArrayList<>();
        for (ModEntry entry : needed) {
            LiveMod earlier = LiveModLoader.loadedById(entry.id());
            if (earlier != null && !earlier.active && Files.exists(earlier.path)) {
                toLoad.add(earlier.path);
                screen.line(entry.name() + " (loaded earlier, switching on)");
                continue;
            }
            Path cached = cache(entry.sha256());
            if (Files.exists(cached) && matches(cached, entry.sha256())) {
                toLoad.add(cached);
                screen.line(entry.name() + " (cached)");
            } else {
                waiting.put(entry.sha256(), entry);
                missing.add(entry.sha256());
            }
        }
        screen.stage(missing.isEmpty() ? "Loading content" : "Downloading " + missing.size() + " files", 0.05f);
        ClientConfigurationNetworking.send(new PulsePayloads.Request(true, missing));
        if (missing.isEmpty()) loadAll();
    }

    /** Netty thread. */
    private void receive(PulsePayloads.FileData file) {
        ModEntry entry = waiting.get(file.sha256());
        if (entry == null) return;
        String actual = sha256(file.data());
        if (!actual.equals(file.sha256())) {
            mc.execute(() -> finish(false, entry.name() + " failed its integrity check"));
            return;
        }
        try {
            Path target = cache(file.sha256());
            Files.createDirectories(target.getParent());
            Path tmp = Files.createTempFile(target.getParent(), "dl", ".tmp");
            Files.write(tmp, file.data());
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            int done = received.incrementAndGet();
            mc.execute(() -> {
                toLoad.add(target);
                screen.line(entry.name() + " " + entry.version() + " downloaded");
                screen.stage("Downloading " + done + "/" + waiting.size(), 0.05f + 0.45f * done / waiting.size());
                if (done == waiting.size()) loadAll();
            });
        } catch (IOException e) {
            PulseLog.LOG.error("Saving {} failed", entry.name(), e);
            mc.execute(() -> finish(false, "Could not save " + entry.name() + ": " + e.getMessage()));
        }
    }

    private java.util.Set<String> wantedIds() {
        java.util.Set<String> ids = new java.util.HashSet<>();
        manifest.mods().forEach(m -> ids.add(m.id()));
        return ids;
    }

    /** Switches off what the previous server needed and this one does not. */
    private int lastSwitchedOff;

    private String switchOff(List<LiveMod> off) {
        screen.stage("Switching off " + off.size() + " mods of the previous server", 0.5f);
        off.forEach(m -> screen.line("Switching off " + m.name()));
        LiveSession.Change change = LiveSession.deactivate(off);
        lastSwitchedOff = change.mods();
        ClientRefresh.removeKeys(mc, off.stream().filter(m -> !m.active).toList());
        String text = "switched off " + change.mods() + " mods (" + change.classes() + " classes, " + change.errors().size() + " errors)";
        PulseLog.LOG.info("Join: {}", text);
        System.setProperty("pulse.lastUnload", (change.ok() ? "ok: " : "failed: ") + text);
        return text;
    }

    private void loadAll() {
        List<LiveMod> off = LiveSession.unwanted(wantedIds());
        if (!off.isEmpty()) switchOff(off);
        screen.stage("Loading " + toLoad.size() + " mods into the game", 0.55f);
        LiveModLoader.Report report;
        try {
            report = LiveModLoader.load(toLoad, dir().resolve("nested"), line -> {
                PulseLog.LOG.info("[load] {}", line);
                screen.line(line);
                dev.pulse.live.LivePump.tick();
            });
        } catch (Throwable t) {
            PulseLog.LOG.error("Live load crashed", t);
            finish(false, "Loading crashed: " + t);
            return;
        }
        // Test only: stretch the blocking part of the load to check that the connection survives very long loads.
        long extra = Long.getLong("pulse.test.extraLoadMs", 0L);
        if (extra > 0) {
            PulseLog.LOG.info("[test] holding the render thread for {} ms more", extra);
            long until = System.currentTimeMillis() + extra;
            while (System.currentTimeMillis() < until) {
                try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                dev.pulse.live.LivePump.tick();
            }
        }
        if (!report.ok()) {
            // The mods' code is in the game even though something failed; client state must still be finished
            // (engine-part replacements such as Sodium's renderer), or the next rendered frame can crash.
            String message = String.join("\n", report.errors().subList(0, Math.min(6, report.errors().size())));
            ClientRefresh.afterLoad(mc).whenComplete((v, t) -> mc.execute(() -> finish(false, message)));
            return;
        }
        screen.stage("Reloading resources", 0.8f);
        int entries = report.registered().values().stream().mapToInt(List::size).sum();
        String summary = report.mods().size() + " mods, " + entries + " registry entries, "
                + report.mixins().redefined().size() + " classes rebuilt, load " + report.millis() + " ms";
        ClientRefresh.afterLoad(mc).whenComplete((v, t) -> mc.execute(() -> {
            long total = (System.nanoTime() - started) / 1_000_000;
            if (t != null) finish(false, "Resource reload failed: " + t);
            else finish(true, summary + ", total " + total + " ms");
        }));
    }

    private void finish(boolean ok, String message) {
        PulseLog.LOG.info("Join content {}: {}", ok ? "ready" : "FAILED", message);
        if (Boolean.getBoolean("pulse.test.probe")) PulseLog.LOG.info("[test] direction switch probe at finish: {}", TestHarness.probeDirectionSwitch());
        System.setProperty("pulse.lastJoin", (ok ? "ok: " : "failed: ") + message);
        ClientConfigurationNetworking.send(new PulsePayloads.Result(ok, message));
    }

    private static Path cache(String sha) {
        return dir().resolve("cache").resolve(sha + ".jar");
    }

    private static boolean matches(Path file, String sha) {
        try {
            return LiveModLoader.sha256(file).equals(sha);
        } catch (IOException e) {
            return false;
        }
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
