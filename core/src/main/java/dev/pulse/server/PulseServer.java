package dev.pulse.server;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;

import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import dev.pulse.PulseLog;
import dev.pulse.live.LiveModLoader;
import dev.pulse.live.Reflect;
import dev.pulse.net.PulsePayloads;
import dev.pulse.net.PulsePayloads.ModEntry;

/**
 * Server side: publishes the jars in mods/ that clients need and streams them during the configuration phase.
 * The Pulse task runs before Fabric's registry sync, so the client has the content registered when the
 * server's id map arrives.
 */
public final class PulseServer {
    /** Mods every Pulse client already has from the installer profile. */
    private static final Set<String> BASE = Set.of("pulse", "fabricloader", "minecraft", "java", "mixinextras", "fabric-api");
    private static final Identifier EARLY = Identifier.fromNamespaceAndPath("pulse", "early");

    private static final Map<String, Path> FILES = new ConcurrentHashMap<>();
    private static final ExecutorService IO = Executors.newVirtualThreadPerTaskExecutor();
    /** Files already sent to a connection, so duplicate requests cannot amplify disk/network work. */
    private static final Map<ServerConfigurationPacketListenerImpl, Set<String>> SENT =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<ServerConfigurationPacketListenerImpl, Boolean> COMPLETED =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile List<ModEntry> manifest = List.of();
    private static volatile Set<String> advertised = Set.of();

    private PulseServer() {
    }

    public static void init() {
        ServerLifecycleEvents.SERVER_STARTED.register(PulseServer::buildManifest);

        Event<ServerConfigurationConnectionEvents.Configure> before = ServerConfigurationConnectionEvents.BEFORE_CONFIGURE;
        before.addPhaseOrdering(EARLY, Event.DEFAULT_PHASE);
        before.register(EARLY, (listener, server) -> {
            if (manifest.isEmpty() || singleplayerNotPublished(server)) return;
            if (!ServerConfigurationNetworking.canSend(listener, PulsePayloads.Manifest.TYPE)) {
                PulseLog.LOG.info("Client has no Pulse; it must already have the server's {} mods", manifest.size());
                return;
            }
            listener.addTask(new SyncTask(server));
        });

        ServerConfigurationNetworking.registerGlobalReceiver(PulsePayloads.Request.TYPE, (payload, context) -> {
            ServerConfigurationPacketListenerImpl listener = context.packetListener();
            if (!payload.accepted()) {
                listener.disconnect(Component.literal("You declined the content this server needs."));
                return;
            }
            Set<String> advertisedNow = advertised;
            LinkedHashSet<String> unique = new LinkedHashSet<>();
            for (String sha : payload.missing()) {
                if (!advertisedNow.contains(sha)) {
                    listener.disconnect(Component.literal("Pulse: unknown file requested"));
                    return;
                }
                unique.add(sha);
            }
            if (unique.isEmpty()) return;
            Set<String> sent = SENT.computeIfAbsent(listener, k -> ConcurrentHashMap.newKeySet());
            List<String> toSend = new ArrayList<>();
            for (String sha : unique) if (sent.add(sha)) toSend.add(sha);
            if (toSend.isEmpty()) return;
            // Reading and packing multi-megabyte jars must not run on the Netty event loop: it would stall
            // keepalives and every other connection sharing that loop. The send calls themselves are thread-safe.
            IO.execute(() -> {
                for (String sha : toSend) {
                    Path file = FILES.get(sha);
                    if (file == null) {
                        listener.disconnect(Component.literal("Pulse: unknown file requested"));
                        return;
                    }
                    try {
                        long size = Files.size(file);
                        if (size > PulsePayloads.MAX_FILE) {
                            PulseLog.LOG.error("Not sending {}: {} bytes exceeds the {} byte limit", file.getFileName(), size,
                                    PulsePayloads.MAX_FILE);
                            listener.disconnect(Component.literal("Pulse: server mod is too large to send"));
                            return;
                        }
                        byte[] data = Files.readAllBytes(file);
                        listener.send(ServerConfigurationNetworking.createClientboundPacket(new PulsePayloads.FileData(sha, data)));
                    } catch (IOException e) {
                        PulseLog.LOG.error("Cannot send {}", file.getFileName(), e);
                        listener.disconnect(Component.literal("Pulse: server could not read " + file.getFileName()));
                        return;
                    }
                }
            });
        });

        ServerConfigurationNetworking.registerGlobalReceiver(PulsePayloads.Result.TYPE, (payload, context) -> {
            ServerConfigurationPacketListenerImpl listener = context.packetListener();
            if (payload.ok()) {
                PulseLog.LOG.info("Client finished loading content: {}", payload.message());
                if (COMPLETED.putIfAbsent(listener, Boolean.TRUE) == null) {
                    // Task state belongs to the server thread; completeTask is not safe to call from Netty.
                    context.server().execute(() -> {
                        try {
                            listener.completeTask(SyncTask.TYPE);
                        } catch (RuntimeException e) {
                            PulseLog.LOG.warn("Completing the Pulse configuration task failed: {}", e.toString());
                        }
                    });
                }
            } else {
                PulseLog.LOG.warn("Client could not load content: {}", payload.message());
                listener.disconnect(Component.literal("Could not load this server's content:\n" + payload.message()));
            }
        });
    }

    private static boolean singleplayerNotPublished(MinecraftServer server) {
        if (!server.isSingleplayer()) return false;
        try {
            Object published = Reflect.call(server, "isPublished", new Class<?>[0]);
            return !Boolean.TRUE.equals(published);
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static void buildManifest(MinecraftServer server) {
        Path modsDir = FabricLoader.getInstance().getGameDir().resolve("mods").toAbsolutePath().normalize();
        List<ModEntry> entries = new ArrayList<>();
        Map<String, Path> files = new LinkedHashMap<>();
        Set<String> fabricApiIds = fabricApiModuleIds();
        // Scan the folder rather than the loaded mods: client-only mods are in mods/ but the server never loads them.
        List<Path> jars = new ArrayList<>();
        try (var stream = Files.list(modsDir)) {
            stream.filter(p -> p.toString().endsWith(".jar") && Files.isRegularFile(p)).sorted().forEach(jars::add);
        } catch (IOException e) {
            PulseLog.LOG.error("Cannot list {}", modsDir, e);
        }
        for (Path jar : jars) {
            try (FileSystem fs = FileSystems.newFileSystem(jar)) {
                Path json = fs.getPath("fabric.mod.json");
                if (!Files.exists(json)) continue;
                JsonObject meta = JsonParser.parseString(Files.readString(json)).getAsJsonObject();
                if (!meta.has("id")) continue;
                String id = meta.get("id").getAsString();
                String env = meta.has("environment") ? meta.get("environment").getAsString() : "*";
                // BASE holds the installer-provided parts; fabricApiIds are the modules bundled inside Fabric API's
                // jar (not every mod whose id happens to start with "fabric-", e.g. fabric-language-kotlin).
                if (BASE.contains(id) || fabricApiIds.contains(id) || env.equals("server")) continue;
                if (!PulsePayloads.isValidModId(id)) {
                    PulseLog.LOG.warn("Skipping {}: invalid mod id '{}'", jar.getFileName(), id);
                    continue;
                }
                long size = Files.size(jar);
                if (size <= 0 || size > PulsePayloads.MAX_FILE) {
                    PulseLog.LOG.warn("Skipping {}: size {} is outside 1..{} bytes", jar.getFileName(), size, PulsePayloads.MAX_FILE);
                    continue;
                }
                String version = meta.has("version") ? meta.get("version").getAsString() : "0";
                String name = meta.has("name") ? meta.get("name").getAsString() : id;
                String sha = LiveModLoader.sha256(jar);
                if (files.putIfAbsent(sha, jar) != null) continue;
                entries.add(new ModEntry(id, version, name, sha, size));
            } catch (IOException | RuntimeException e) {
                PulseLog.LOG.error("Skipping unreadable mod {}", jar.getFileName(), e);
            }
        }
        FILES.clear();
        FILES.putAll(files);
        List<ModEntry> built = List.copyOf(entries);
        manifest = built;
        Set<String> shas = new HashSet<>();
        for (ModEntry entry : built) shas.add(entry.sha256());
        advertised = Set.copyOf(shas);
        PulseLog.LOG.info("Pulse manifest: {} mods for clients {}", manifest.size(), manifest.stream().map(ModEntry::id).toList());
    }

    /**
     * Mod ids that belong to Fabric API (the fat jar itself and every nested module jar). The client installer
     * bundles the same Fabric API, so those jars never need to be sent. This deliberately does not match by
     * "fabric-" prefix: standalone mods such as fabric-language-kotlin must still be sent.
     */
    private static Set<String> fabricApiModuleIds() {
        Set<String> ids = new HashSet<>();
        ids.add("fabric-api");
        Optional<ModContainer> api = FabricLoader.getInstance().getModContainer("fabric-api");
        if (api.isEmpty()) return ids;
        try {
            for (ModContainer child : api.get().getContainedMods()) ids.add(child.getMetadata().getId());
        } catch (RuntimeException e) {
            PulseLog.LOG.debug("Cannot list Fabric API child mods: {}", e.toString());
        }
        for (Path path : api.get().getOrigin().getPaths()) {
            if (!Files.isRegularFile(path)) continue;
            try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(path))) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String entryName = entry.getName();
                    if (entry.isDirectory() || !entryName.startsWith("META-INF/jars/") || !entryName.endsWith(".jar")) continue;
                    byte[] nested = zip.readAllBytes();
                    ids.addAll(idsInJar(nested));
                }
            } catch (IOException | RuntimeException e) {
                PulseLog.LOG.debug("Cannot read nested Fabric API jars from {}: {}", path.getFileName(), e.toString());
            }
        }
        return ids;
    }

    private static Set<String> idsInJar(byte[] jar) {
        Set<String> ids = new HashSet<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(jar))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.getName().equals("fabric.mod.json")) continue;
                JsonObject meta = JsonParser.parseString(new String(zip.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                if (meta.has("id")) ids.add(meta.get("id").getAsString());
                break;
            }
        } catch (IOException | RuntimeException e) {
            PulseLog.LOG.debug("Cannot read nested fabric.mod.json: {}", e.toString());
        }
        return ids;
    }

    public static List<ModEntry> manifest() {
        return manifest;
    }

    private record SyncTask(MinecraftServer server) implements ConfigurationTask {
        static final Type TYPE = new Type("pulse:sync");

        @Override
        public void start(Consumer<Packet<?>> sender) {
            String name = server.getMotd() == null ? "server" : server.getMotd();
            sender.accept(ServerConfigurationNetworking.createClientboundPacket(
                    new PulsePayloads.Manifest(PulsePayloads.truncate(name, PulsePayloads.MAX_SERVER_NAME), manifest)));
        }

        @Override
        public Type type() {
            return TYPE;
        }
    }
}
