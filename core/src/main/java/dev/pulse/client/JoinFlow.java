package dev.pulse.client;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import dev.pulse.PulseLog;
import dev.pulse.live.LiveMod;
import dev.pulse.live.LiveModLoader;
import dev.pulse.live.LiveSession;
import dev.pulse.live.Reflect;
import dev.pulse.net.PulsePayloads;
import dev.pulse.net.PulsePayloads.ModEntry;
import dev.pulse.net.PulseTransferGuard;

/** One join attempt: manifest -> consent -> download -> live load -> resource reload -> done. */
final class JoinFlow {
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Pulse-JoinWatchdog");
        t.setDaemon(true);
        return t;
    });
    private static final long DEFAULT_TRANSFER_TIMEOUT_MS = 120_000;
    private static final long FAILURE_DISCONNECT_GRACE_MS = 5_000;

    private static volatile JoinFlow current;
    /** Whether the current connection sent a Pulse manifest. Reset when a new connection starts configuration. */
    static volatile boolean sawManifest;

    /**
     * The server's real address in the configuration phase. Minecraft.getCurrentServer() is always null there
     * (the play listener does not exist yet), so it is read from the configuration listener's ServerData. Trust is
     * never keyed by the server-controlled MOTD.
     */
    record ServerIdentity(String key, String display, Connection connection) {
        static ServerIdentity capture(ClientConfigurationPacketListenerImpl listener) {
            Connection connection = null;
            ServerData data = null;
            if (listener != null) {
                try {
                    connection = Reflect.get(listener, "connection");
                } catch (Throwable ignored) {
                    // fall through to the socket address below
                }
                try {
                    data = Reflect.get(listener, "serverData");
                } catch (Throwable ignored) {
                    // real server address unavailable; the socket address is used instead
                }
            }
            String key = null;
            String display = null;
            if (data != null) {
                String ip = data.ip == null ? "" : data.ip.trim();
                String name = data.name == null ? "" : data.name.trim();
                if (!ip.isEmpty()) {
                    String normalized = normalizeAddress(ip);
                    String prefix = data.isRealm() ? "realm:" : data.isLan() ? "lan:" : "server:";
                    key = prefix + normalized;
                    display = name.isEmpty() || name.equals(ip) || name.equals(normalized) ? ip : name + " (" + ip + ")";
                } else if (!name.isEmpty()) {
                    display = name;
                }
            }
            if (key == null && connection != null) {
                SocketAddress remote = connection.getRemoteAddress();
                if (remote instanceof InetSocketAddress address && address.getHostString() != null) {
                    key = "socket:" + address.getHostString().toLowerCase(Locale.ROOT) + ":" + address.getPort();
                    if (display == null) display = address.getHostString() + ":" + address.getPort();
                } else if (remote != null) {
                    key = "socket:" + remote;
                    if (display == null) display = remote.toString();
                }
            }
            if (key == null) key = "unknown";
            if (display == null || display.isBlank()) display = "server";
            return new ServerIdentity(key, display, connection);
        }

        static String normalizeAddress(String ip) {
            try {
                ServerAddress address = ServerAddress.parseString(ip);
                String host = address.getHost().toLowerCase(Locale.ROOT);
                if (host.isEmpty()) return ip.toLowerCase(Locale.ROOT);
                return host + ":" + address.getPort();
            } catch (RuntimeException e) {
                return ip.toLowerCase(Locale.ROOT);
            }
        }
    }

    private record LoadItem(Path path, ModEntry entry) {
    }

    private final Minecraft mc = Minecraft.getInstance();
    private final PulsePayloads.Manifest manifest;
    private final ServerIdentity identity;
    private final Map<String, ModEntry> waiting = new ConcurrentHashMap<>();
    private final Set<String> receivedShas = ConcurrentHashMap.newKeySet();
    private final List<LoadItem> toLoad = new ArrayList<>();
    private final AtomicInteger received = new AtomicInteger();
    private LoadingScreen screen;
    private volatile ScheduledFuture<?> timeout;
    private long started;
    private int downloadsTotal;
    private int processedDownloads;
    private boolean loadStarted;
    private String pendingFailure;
    private String pendingFailureRemote;
    private boolean consentRequired;
    private List<String> acceptedHashes = List.of();
    private volatile boolean finished;
    private volatile boolean cancelled;
    private boolean declined;

    private JoinFlow(PulsePayloads.Manifest manifest, ServerIdentity identity) {
        this.manifest = manifest;
        this.identity = identity;
    }

    static Path dir() {
        return FabricLoader.getInstance().getGameDir().resolve(".pulse");
    }

    /** New connection: forget everything from the previous one. */
    static void onConnectionInit() {
        JoinFlow flow = current;
        current = null;
        sawManifest = false;
        PulseTransferGuard.clear();
        if (flow != null) flow.abort();
    }

    static void onManifest(PulsePayloads.Manifest manifest, ServerIdentity identity) {
        if (identity.connection() != null && !identity.connection().isConnected()) {
            PulseLog.LOG.info("Ignoring a manifest from a connection that is already closed");
            return;
        }
        if (sawManifest) {
            PulseLog.LOG.warn("Ignoring a duplicate manifest from {}", identity.display());
            return;
        }
        sawManifest = true;
        JoinFlow flow = new JoinFlow(manifest, identity);
        current = flow;
        flow.begin();
    }

    static void onFile(PulsePayloads.FileData file) {
        JoinFlow flow = current;
        if (flow != null) flow.receive(file);
    }

    static void reset() {
        JoinFlow flow = current;
        current = null;
        sawManifest = false;
        PulseTransferGuard.clear();
        if (flow != null) flow.abort();
    }

    /** Called on connection loss; never sends anything. */
    private void abort() {
        cancelled = true;
        finished = true;
        if (timeout != null) timeout.cancel(false);
        waiting.clear();
        PulseTransferGuard.clear();
    }

    private void begin() {
        started = System.nanoTime();
        List<ModEntry> needed = new ArrayList<>();
        List<String> conflicts = new ArrayList<>();
        List<String> conflictIds = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        Set<String> seenHashes = new HashSet<>();
        for (ModEntry entry : manifest.mods()) {
            if (!seenIds.add(entry.id())) {
                finish(false, "Manifest lists " + entry.id() + " twice", "Malformed mod manifest");
                return;
            }
            if (!seenHashes.add(entry.sha256())) {
                finish(false, "Manifest lists the same file hash for more than one mod", "Malformed mod manifest");
                return;
            }
            LiveMod live = LiveModLoader.loadedById(entry.id());
            if (live != null) {
                if (!live.sha256.equals(entry.sha256())) {
                    conflicts.add(entry.id() + " (version " + live.version() + " was loaded earlier in this game; restart Minecraft to switch)");
                    conflictIds.add(entry.id());
                } else if (!live.active) {
                    needed.add(entry); // switched off after an earlier server; comes back from the local cache
                }
                continue;
            }
            ModContainer installed = FabricLoader.getInstance().getModContainer(entry.id()).orElse(null);
            if (installed != null) {
                if (!versionMatches(installed.getMetadata().getVersion().getFriendlyString(), entry.version())) {
                    conflicts.add(entry.id() + " (you have " + installed.getMetadata().getVersion().getFriendlyString()
                            + ", server has " + entry.version() + ")");
                    conflictIds.add(entry.id());
                }
                continue;
            }
            needed.add(entry);
        }
        if (!conflicts.isEmpty()) {
            finish(false, "Version conflicts: " + String.join(", ", conflicts),
                    "Version conflict with installed or previously loaded mods: " + String.join(", ", conflictIds));
            return;
        }
        if (needed.isEmpty()) {
            List<LiveMod> off = LiveSession.unwanted(wantedIds());
            if (off.isEmpty()) {
                finish(true, "all content already present", "all content already present");
                return;
            }
            screen = new LoadingScreen(identity.display());
            screen.setCancelAction(this::cancelByUser);
            mc.gui.setScreen(screen);
            try {
                LiveSession.Change change = switchOff(off);
                if (!change.ok()) {
                    finish(false, "Switching off previous mods failed: " + change.errors(),
                            "Could not switch off the previous server's mods (see client log)");
                    return;
                }
                if (change.mods() == 0) {
                    String switched = "switched off 0 mods (" + change.classes() + " classes)";
                    finish(true, "all content already present; " + switched,
                            "all content already present; " + switched);
                    return;
                }
                String switched = "switched off " + change.mods() + " mods (" + change.classes() + " classes)";
                ClientRefresh.afterUnload(mc).whenComplete((v, t) -> mc.execute(() ->
                        finish(t == null, t == null ? "all content already present; " + switched : "Resource reload failed: " + t,
                                t == null ? "all content already present" : "Resource reload failed")));
            } catch (Throwable t) {
                PulseLog.LOG.error("Switching off previous mods crashed", t);
                finish(false, "Switching off previous mods crashed: " + t,
                        "Could not switch off the previous server's mods (see client log)");
            }
            return;
        }

        List<String> hashes = needed.stream().map(ModEntry::sha256).toList();
        TrustStore trust = new TrustStore(dir().resolve("trust.json"));
        if (Boolean.getBoolean("pulse.autoTrust") || trust.isTrusted(identity.key(), hashes)) {
            start(needed);
        } else {
            consentRequired = true;
            acceptedHashes = hashes;
            mc.gui.setScreen(new ConsentScreen(identity.display(), needed, yes -> {
                if (current != this || finished || cancelled) return;
                if (yes) {
                    start(needed);
                } else {
                    decline();
                }
            }));
        }
    }

    private void decline() {
        if (finished) return;
        declined = true;
        finished = true;
        if (timeout != null) timeout.cancel(false);
        PulseTransferGuard.clear();
        try {
            ClientConfigurationNetworking.send(new PulsePayloads.Request(false, List.of()));
        } catch (RuntimeException e) {
            PulseLog.LOG.info("Could not send decline (configuration ended): {}", e.toString());
        }
        PulseLog.LOG.info("Join content declined by player");
        System.setProperty("pulse.lastJoin", "failed: declined by player");
        disconnectLater("You declined the content this server needs.");
    }

    private void cancelByUser() {
        if (finished) return;
        finish(false, "Cancelled by player", "Cancelled by player");
    }

    private void start(List<ModEntry> needed) {
        toLoad.clear();
        waiting.clear();
        receivedShas.clear();
        received.set(0);
        downloadsTotal = 0;
        processedDownloads = 0;
        loadStarted = false;
        screen = new LoadingScreen(identity.display());
        screen.setCancelAction(this::cancelByUser);
        mc.gui.setScreen(screen);
        List<String> missing = new ArrayList<>();
        for (ModEntry entry : needed) {
            LiveMod earlier = LiveModLoader.loadedById(entry.id());
            if (earlier != null && !earlier.active && Files.exists(earlier.path)) {
                toLoad.add(new LoadItem(earlier.path, entry));
                screen.line(entry.name() + " (loaded earlier, switching on)");
                continue;
            }
            Path cached = cache(entry.sha256());
            if (Files.exists(cached) && matches(cached, entry.sha256())) {
                toLoad.add(new LoadItem(cached, entry));
                screen.line(entry.name() + " (cached)");
            } else {
                waiting.put(entry.sha256(), entry);
                PulseTransferGuard.expect(entry.sha256(), entry.size());
                missing.add(entry.sha256());
            }
        }
        downloadsTotal = missing.size();
        screen.stage(missing.isEmpty() ? "Loading content" : "Downloading " + missing.size() + " files", 0.05f);
        try {
            ClientConfigurationNetworking.send(new PulsePayloads.Request(true, missing));
        } catch (RuntimeException e) {
            PulseLog.LOG.info("Could not send file request (configuration ended): {}", e.toString());
            finish(false, "Connection closed before the mods could be requested", "Connection closed during configuration");
            return;
        }
        if (missing.isEmpty()) loadAll();
        else armTimeout();
    }

    private void armTimeout() {
        if (timeout != null) timeout.cancel(false);
        long ms = Long.getLong("pulse.transferTimeoutMs", DEFAULT_TRANSFER_TIMEOUT_MS);
        if (ms <= 0) ms = DEFAULT_TRANSFER_TIMEOUT_MS;
        timeout = WATCHDOG.schedule(() -> mc.execute(() -> {
            if (current == this && !finished && !cancelled) {
                finish(false, "Timed out waiting for " + waiting.size() + " mod file(s)",
                        "Timed out waiting for mod files");
            }
        }), ms, TimeUnit.MILLISECONDS);
    }

    /** Netty thread. */
    private void receive(PulsePayloads.FileData file) {
        if (finished || cancelled) return;
        ModEntry entry = waiting.get(file.sha256());
        if (entry == null) return;
        if (!receivedShas.add(file.sha256())) return;
        if (file.data().length != entry.size()) {
            failFile(entry, "failed its size check", entry.id() + " failed its size check");
            return;
        }
        String actual = sha256(file.data());
        if (!actual.equals(file.sha256())) {
            failFile(entry, "failed its integrity check", entry.id() + " failed its integrity check");
            return;
        }
        Path target = cache(file.sha256());
        try {
            Files.createDirectories(target.getParent());
            Path tmp = Files.createTempFile(target.getParent(), "dl", ".tmp");
            try {
                Files.write(tmp, file.data());
                try {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (FileAlreadyExistsException | java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            PulseLog.LOG.error("Saving {} failed", entry.id(), e);
            failFile(entry, "could not be saved", entry.id() + " could not be saved");
            return;
        }
        PulseTransferGuard.received(file.sha256());
        waiting.remove(file.sha256());
        if (timeout != null) timeout.cancel(false);
        int done = received.incrementAndGet();
        mc.execute(() -> {
            if (current != this || finished || cancelled) return;
            processedDownloads++;
            toLoad.add(new LoadItem(target, entry));
            screen.line(entry.name() + " " + entry.version() + " downloaded");
            int total = Math.max(1, downloadsTotal);
            screen.stage("Downloading " + done + "/" + total, 0.05f + 0.45f * done / total);
            if (processedDownloads >= downloadsTotal) {
                if (timeout != null) timeout.cancel(false);
                loadAll();
            } else {
                armTimeout();
            }
        });
    }

    private void failFile(ModEntry entry, String localReason, String remoteReason) {
        PulseTransferGuard.received(entry.sha256());
        waiting.remove(entry.sha256());
        mc.execute(() -> {
            if (current == this && !finished && !cancelled) {
                finish(false, entry.name() + " (" + entry.id() + ") " + localReason, remoteReason);
            }
        });
    }

    private Set<String> wantedIds() {
        Set<String> ids = new LinkedHashSet<>();
        manifest.mods().forEach(m -> ids.add(m.id()));
        return ids;
    }

    private LiveSession.Change switchOff(Collection<LiveMod> off) {
        screen.stage("Switching off " + off.size() + " mods of the previous server", 0.5f);
        off.forEach(m -> screen.line("Switching off " + m.name()));
        LiveSession.Change change = LiveSession.deactivate(off);
        ClientRefresh.removeKeys(mc, off.stream().filter(m -> !m.active).toList());
        String text = "switched off " + change.mods() + " mods (" + change.classes() + " classes, " + change.errors().size() + " errors)";
        PulseLog.LOG.info("Join: {}", text);
        change.errors().forEach(e -> PulseLog.LOG.warn("  {}", e));
        System.setProperty("pulse.lastUnload", (change.ok() ? "ok: " : "failed: ") + text);
        return change;
    }

    private void loadAll() {
        if (current != this || finished || cancelled || loadStarted) return;
        loadStarted = true;
        try {
            List<LiveMod> off = LiveSession.unwanted(wantedIds());
            if (!off.isEmpty()) {
                LiveSession.Change change = switchOff(off);
                if (!change.ok()) {
                    finish(false, "Switching off previous mods failed: " + change.errors(),
                            "Could not switch off the previous server's mods (see client log)");
                    return;
                }
            }
        } catch (Throwable t) {
            PulseLog.LOG.error("Switching off previous mods crashed", t);
            finish(false, "Switching off previous mods crashed: " + t,
                    "Could not switch off the previous server's mods (see client log)");
            return;
        }
        screen.stage("Verifying " + toLoad.size() + " mods", 0.5f);
        List<Path> paths = new ArrayList<>();
        for (LoadItem item : toLoad) {
            ModEntry entry = item.entry();
            try {
                if (!Files.isRegularFile(item.path()) || !matches(item.path(), entry.sha256())) {
                    finish(false, entry.id() + " changed on disk after it was verified",
                            entry.id() + " failed verification");
                    return;
                }
                LiveMod inspected = LiveModLoader.inspect(item.path());
                if (!inspected.id().equals(entry.id()) || !versionMatches(inspected.version(), entry.version())) {
                    finish(false, "Manifest says " + entry.id() + " " + entry.version() + " but the jar contains "
                                    + inspected.id() + " " + inspected.version(),
                            entry.id() + " does not match the jar it names");
                    return;
                }
                paths.add(item.path());
            } catch (Throwable t) {
                PulseLog.LOG.error("Verifying {} failed", entry.id(), t);
                finish(false, "Cannot verify " + entry.id() + ": " + t, "Could not verify a downloaded mod");
                return;
            }
        }
        screen.stage("Loading " + paths.size() + " mods into the game", 0.55f);
        LiveModLoader.Report report;
        try {
            report = LiveModLoader.load(paths, dir().resolve("nested"), line -> {
                PulseLog.LOG.info("[load] {}", line);
                screen.line(line);
                dev.pulse.live.LivePump.tick();
            });
        } catch (Throwable t) {
            PulseLog.LOG.error("Live load crashed", t);
            finish(false, "Loading crashed: " + t, "Could not load the server's mods (see client log)");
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
            // Rolled-back or engine-part changes can still alter client state; afterLoad finishes it cleanly.
            String details = String.join("\n", report.errors().subList(0, Math.min(8, report.errors().size())));
            PulseLog.LOG.warn("Live load reported {} error(s):\n{}", report.errors().size(), details);
            ClientRefresh.afterLoad(mc).whenComplete((v, t) -> mc.execute(() ->
                    finish(false, "Loading failed: " + details, "Could not load the server's mods (details in the client log)")));
            return;
        }
        screen.stage("Reloading resources", 0.8f);
        int entries = report.registered().values().stream().mapToInt(List::size).sum();
        String summary = report.mods().size() + " mods, " + entries + " registry entries, "
                + report.mixins().redefined().size() + " classes rebuilt, load " + report.millis() + " ms";
        ClientRefresh.afterLoad(mc).whenComplete((v, t) -> mc.execute(() -> {
            long total = (System.nanoTime() - started) / 1_000_000;
            if (t != null) finish(false, "Resource reload failed: " + t, "Resource reload failed");
            else finish(true, summary + ", total " + total + " ms", summary + ", total " + total + " ms");
        }));
    }

    private void finish(boolean ok, String message, String remoteMessage) {
        if (finished) return;
        if (current != this) {
            PulseLog.LOG.info("Ignoring a stale join result ({}): {}", ok ? "ok" : "failed", message);
            return;
        }
        finished = true;
        if (timeout != null) timeout.cancel(false);
        PulseTransferGuard.clear();
        waiting.clear();
        PulseLog.LOG.info("Join content {}: {}", ok ? "ready" : "FAILED", message);
        if (!ok) TestHarness.notifyJoinFailed();
        if (Boolean.getBoolean("pulse.test.probe")) PulseLog.LOG.info("[test] direction switch probe at finish: {}", TestHarness.probeDirectionSwitch());
        System.setProperty("pulse.lastJoin", (ok ? "ok: " : "failed: ") + message);
        if (ok && consentRequired && !declined && !acceptedHashes.isEmpty()) {
            try {
                new TrustStore(dir().resolve("trust.json")).trust(identity.key(), acceptedHashes);
            } catch (RuntimeException e) {
                PulseLog.LOG.warn("Could not remember accepted mods for {}", identity.display(), e);
            }
        }
        if (!declined) {
            try {
                ClientConfigurationNetworking.send(new PulsePayloads.Result(ok,
                        PulsePayloads.truncate(remoteMessage == null ? message : remoteMessage, PulsePayloads.MAX_MESSAGE)));
            } catch (RuntimeException e) {
                PulseLog.LOG.info("Could not send join result (configuration ended): {}", e.toString());
            }
        }
        if (!ok) disconnectLater("Pulse: " + message);
    }

    /** If the server does not close the connection after a failed join, free the player instead of hanging. */
    private void disconnectLater(String reason) {
        Connection connection = identity.connection();
        if (connection == null) return;
        WATCHDOG.schedule(() -> mc.execute(() -> {
            if (current == this && connection.isConnected()) {
                connection.disconnect(Component.literal(PulsePayloads.truncate(reason, PulsePayloads.MAX_MESSAGE)));
            }
        }), FAILURE_DISCONNECT_GRACE_MS, TimeUnit.MILLISECONDS);
    }

    /** Manifest version strings are capped at MAX_VERSION on the wire; accept the truncated prefix of a long version. */
    static boolean versionMatches(String actual, String manifestVersion) {
        return actual.equals(manifestVersion)
                || (manifestVersion.length() >= PulsePayloads.MAX_VERSION && actual.startsWith(manifestVersion));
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
