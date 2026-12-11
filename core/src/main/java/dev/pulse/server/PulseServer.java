package dev.pulse.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.function.Consumer;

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

import dev.pulse.PulseLog;
import dev.pulse.live.LiveModLoader;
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

    private static final Map<String, Path> FILES = new LinkedHashMap<>();
    private static List<ModEntry> manifest = List.of();

    private PulseServer() {
    }

    public static void init() {
        ServerLifecycleEvents.SERVER_STARTED.register(PulseServer::buildManifest);

        Event<ServerConfigurationConnectionEvents.Configure> before = ServerConfigurationConnectionEvents.BEFORE_CONFIGURE;
        before.addPhaseOrdering(EARLY, Event.DEFAULT_PHASE);
        before.register(EARLY, (listener, server) -> {
            if (manifest.isEmpty() || server.isSingleplayer()) return;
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
            for (String sha : payload.missing()) {
                Path file = FILES.get(sha);
                if (file == null) {
                    listener.disconnect(Component.literal("Pulse: unknown file requested"));
                    return;
                }
                try {
                    context.responseSender().sendPacket(new PulsePayloads.FileData(sha, Files.readAllBytes(file)));
                } catch (IOException e) {
                    PulseLog.LOG.error("Cannot send {}", file, e);
                    listener.disconnect(Component.literal("Pulse: server could not read " + file.getFileName()));
                    return;
                }
            }
        });

        ServerConfigurationNetworking.registerGlobalReceiver(PulsePayloads.Result.TYPE, (payload, context) -> {
            ServerConfigurationPacketListenerImpl listener = context.packetListener();
            if (payload.ok()) {
                PulseLog.LOG.info("Client finished loading content: {}", payload.message());
                listener.completeTask(SyncTask.TYPE);
            } else {
                listener.disconnect(Component.literal("Could not load this server's content:\n" + payload.message()));
            }
        });
    }

    private static void buildManifest(MinecraftServer server) {
        Path modsDir = FabricLoader.getInstance().getGameDir().resolve("mods").toAbsolutePath().normalize();
        List<ModEntry> entries = new ArrayList<>();
        // Scan the folder rather than the loaded mods: client-only mods are in mods/ but the server never loads them.
        List<Path> jars = new ArrayList<>();
        try (var files = Files.list(modsDir)) {
            files.filter(p -> p.toString().endsWith(".jar") && Files.isRegularFile(p)).sorted().forEach(jars::add);
        } catch (IOException e) {
            PulseLog.LOG.error("Cannot list {}", modsDir, e);
        }
        for (Path jar : jars) {
            try (FileSystem fs = FileSystems.newFileSystem(jar)) {
                Path json = fs.getPath("fabric.mod.json");
                if (!Files.exists(json)) continue;
                JsonObject meta = JsonParser.parseString(Files.readString(json)).getAsJsonObject();
                String id = meta.get("id").getAsString();
                String env = meta.has("environment") ? meta.get("environment").getAsString() : "*";
                if (BASE.contains(id) || id.startsWith("fabric-") || env.equals("server")) continue;
                String version = meta.has("version") ? meta.get("version").getAsString() : "0";
                String name = meta.has("name") ? meta.get("name").getAsString() : id;
                String sha = LiveModLoader.sha256(jar);
                FILES.put(sha, jar);
                entries.add(new ModEntry(id, version, name, sha, Files.size(jar)));
            } catch (IOException | RuntimeException e) {
                PulseLog.LOG.error("Skipping unreadable mod {}", jar, e);
            }
        }
        manifest = List.copyOf(entries);
        PulseLog.LOG.info("Pulse manifest: {} mods for clients {}", manifest.size(), manifest.stream().map(ModEntry::id).toList());
    }

    public static List<ModEntry> manifest() {
        return manifest;
    }

    private record SyncTask(MinecraftServer server) implements ConfigurationTask {
        static final Type TYPE = new Type("pulse:sync");

        @Override
        public void start(Consumer<Packet<?>> sender) {
            String name = server.getMotd() == null ? "server" : server.getMotd();
            sender.accept(ServerConfigurationNetworking.createClientboundPacket(new PulsePayloads.Manifest(name, manifest)));
        }

        @Override
        public Type type() {
            return TYPE;
        }
    }
}
