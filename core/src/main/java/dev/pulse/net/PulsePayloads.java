package dev.pulse.net;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;

/**
 * Configuration-phase protocol. The server holds the player in the configuration phase until the client has
 * the server's mods loaded, which is before Fabric's registry sync runs.
 *
 * <pre>
 * S -> C  manifest   every mod the client must have: id, version, name, sha256, size
 * C -> S  request    accepted?, sha256 of the files the client does not have cached
 * S -> C  file       one jar per payload (split by Fabric's large payload support)
 * C -> S  result     loaded or the reason it failed
 * </pre>
 */
public final class PulsePayloads {
    public static final int MAX_FILE = 256 * 1024 * 1024;

    private PulsePayloads() {
    }

    public record ModEntry(String id, String version, String name, String sha256, long size) {
    }

    public record Manifest(String serverName, List<ModEntry> mods) implements CustomPacketPayload {
        public static final Type<Manifest> TYPE = new Type<>(Identifier.fromNamespaceAndPath("pulse", "manifest"));
        public static final StreamCodec<FriendlyByteBuf, Manifest> CODEC = CustomPacketPayload.codec(Manifest::write, Manifest::read);

        private void write(FriendlyByteBuf buf) {
            buf.writeUtf(serverName);
            buf.writeVarInt(mods.size());
            for (ModEntry m : mods) {
                buf.writeUtf(m.id());
                buf.writeUtf(m.version());
                buf.writeUtf(m.name());
                buf.writeUtf(m.sha256());
                buf.writeVarLong(m.size());
            }
        }

        private static Manifest read(FriendlyByteBuf buf) {
            String server = buf.readUtf();
            int n = buf.readVarInt();
            List<ModEntry> mods = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                mods.add(new ModEntry(buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readVarLong()));
            }
            return new Manifest(server, mods);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Request(boolean accepted, List<String> missing) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(Identifier.fromNamespaceAndPath("pulse", "request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = CustomPacketPayload.codec(Request::write, Request::read);

        private void write(FriendlyByteBuf buf) {
            buf.writeBoolean(accepted);
            buf.writeVarInt(missing.size());
            missing.forEach(buf::writeUtf);
        }

        private static Request read(FriendlyByteBuf buf) {
            boolean accepted = buf.readBoolean();
            int n = buf.readVarInt();
            List<String> list = new ArrayList<>(n);
            for (int i = 0; i < n; i++) list.add(buf.readUtf());
            return new Request(accepted, list);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record FileData(String sha256, byte[] data) implements CustomPacketPayload {
        public static final Type<FileData> TYPE = new Type<>(Identifier.fromNamespaceAndPath("pulse", "file"));
        public static final StreamCodec<FriendlyByteBuf, FileData> CODEC = CustomPacketPayload.codec(FileData::write, FileData::read);

        private void write(FriendlyByteBuf buf) {
            buf.writeUtf(sha256);
            buf.writeByteArray(data);
        }

        private static FileData read(FriendlyByteBuf buf) {
            return new FileData(buf.readUtf(), buf.readByteArray(MAX_FILE));
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Result(boolean ok, String message) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(Identifier.fromNamespaceAndPath("pulse", "result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = CustomPacketPayload.codec(Result::write, Result::read);

        private void write(FriendlyByteBuf buf) {
            buf.writeBoolean(ok);
            buf.writeUtf(message, 32767);
        }

        private static Result read(FriendlyByteBuf buf) {
            return new Result(buf.readBoolean(), buf.readUtf(32767));
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static void register() {
        PayloadTypeRegistry.clientboundConfiguration().register(Manifest.TYPE, Manifest.CODEC);
        PayloadTypeRegistry.clientboundConfiguration().registerLarge(FileData.TYPE, FileData.CODEC, MAX_FILE + 1024);
        PayloadTypeRegistry.serverboundConfiguration().register(Request.TYPE, Request.CODEC);
        PayloadTypeRegistry.serverboundConfiguration().register(Result.TYPE, Result.CODEC);
    }
}
