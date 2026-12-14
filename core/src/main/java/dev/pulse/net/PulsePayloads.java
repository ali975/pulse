package dev.pulse.net;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.netty.handler.codec.DecoderException;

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
 *
 * <p>Every value in these payloads comes from the network, so decoding validates lengths and formats before
 * allocating: a small packet must never be able to make either side reserve a huge collection or byte array.
 */
public final class PulsePayloads {
    /** Largest mod jar Pulse will advertise or transfer. Real mods are a few MB; this bounds decoder memory. */
    public static final int MAX_FILE = 64 * 1024 * 1024;
    public static final int MAX_MODS = 4096;
    public static final int MAX_MISSING = 4096;
    public static final int MAX_ID = 128;
    public static final int MAX_VERSION = 128;
    public static final int MAX_NAME = 256;
    public static final int MAX_SERVER_NAME = 512;
    public static final int MAX_MESSAGE = 4096;
    public static final int SHA_LENGTH = 64;

    private PulsePayloads() {
    }

    public static boolean isValidSha256(String sha) {
        if (sha == null || sha.length() != SHA_LENGTH) return false;
        for (int i = 0; i < SHA_LENGTH; i++) {
            char c = sha.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    public static boolean isValidModId(String id) {
        if (id == null || id.isEmpty() || id.length() > MAX_ID) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
            if (!ok) return false;
        }
        return true;
    }

    public static String truncate(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static DecoderException invalid(String what) {
        return new DecoderException("pulse: invalid " + what);
    }

    public record ModEntry(String id, String version, String name, String sha256, long size) {
        public ModEntry {
            if (!isValidModId(id)) throw new IllegalArgumentException("invalid mod id");
            if (!isValidSha256(sha256)) throw new IllegalArgumentException("invalid sha256");
            if (size < 0 || size > MAX_FILE) throw new IllegalArgumentException("invalid size");
        }

        ModEntry sanitized() {
            return new ModEntry(truncate(id, MAX_ID), truncate(version, MAX_VERSION), truncate(name, MAX_NAME),
                    sha256.toLowerCase(Locale.ROOT), size);
        }
    }

    public record Manifest(String serverName, List<ModEntry> mods) implements CustomPacketPayload {
        public static final Type<Manifest> TYPE = new Type<>(Identifier.fromNamespaceAndPath("pulse", "manifest"));
        public static final StreamCodec<FriendlyByteBuf, Manifest> CODEC = CustomPacketPayload.codec(Manifest::write, Manifest::read);

        private void write(FriendlyByteBuf buf) {
            buf.writeUtf(truncate(serverName, MAX_SERVER_NAME), MAX_SERVER_NAME);
            buf.writeVarInt(mods.size());
            for (ModEntry entry : mods) {
                ModEntry m = entry.sanitized();
                buf.writeUtf(m.id(), MAX_ID);
                buf.writeUtf(m.version(), MAX_VERSION);
                buf.writeUtf(m.name(), MAX_NAME);
                buf.writeUtf(m.sha256(), SHA_LENGTH);
                buf.writeVarLong(m.size());
            }
        }

        private static Manifest read(FriendlyByteBuf buf) {
            String server = buf.readUtf(MAX_SERVER_NAME);
            int n = buf.readVarInt();
            if (n < 0 || n > MAX_MODS) throw invalid("manifest size " + n);
            if (n > buf.readableBytes()) throw invalid("manifest size " + n);
            List<ModEntry> mods = new ArrayList<>(Math.min(n, 256));
            for (int i = 0; i < n; i++) {
                String id = buf.readUtf(MAX_ID);
                String version = buf.readUtf(MAX_VERSION);
                String name = buf.readUtf(MAX_NAME);
                String sha = buf.readUtf(SHA_LENGTH);
                long size = buf.readVarLong();
                if (!isValidModId(id)) throw invalid("mod id");
                if (!isValidSha256(sha)) throw invalid("sha256");
                if (size < 0 || size > MAX_FILE) throw invalid("mod size");
                mods.add(new ModEntry(id, version, name, sha, size));
            }
            return new Manifest(server, List.copyOf(mods));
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
            for (String sha : missing) buf.writeUtf(truncate(sha, SHA_LENGTH), SHA_LENGTH);
        }

        private static Request read(FriendlyByteBuf buf) {
            boolean accepted = buf.readBoolean();
            int n = buf.readVarInt();
            if (n < 0 || n > MAX_MISSING) throw invalid("request size " + n);
            if (n > buf.readableBytes()) throw invalid("request size " + n);
            List<String> list = new ArrayList<>(Math.min(n, 64));
            for (int i = 0; i < n; i++) {
                String sha = buf.readUtf(SHA_LENGTH);
                if (!isValidSha256(sha)) throw invalid("requested sha256");
                list.add(sha);
            }
            return new Request(accepted, List.copyOf(list));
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
            buf.writeUtf(truncate(sha256, SHA_LENGTH), SHA_LENGTH);
            buf.writeByteArray(data);
        }

        private static FileData read(FriendlyByteBuf buf) {
            String sha = buf.readUtf(SHA_LENGTH);
            if (!isValidSha256(sha)) throw invalid("file sha256");
            // Only accept a file the client actually asked for, and never allocate more than it declared.
            int limit = PulseTransferGuard.allowedSize(sha);
            if (limit < 0) throw invalid("unrequested file");
            byte[] data = buf.readByteArray(limit);
            return new FileData(sha, data);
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
            buf.writeUtf(truncate(message, MAX_MESSAGE), MAX_MESSAGE);
        }

        private static Result read(FriendlyByteBuf buf) {
            return new Result(buf.readBoolean(), buf.readUtf(MAX_MESSAGE));
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static void register() {
        PayloadTypeRegistry.clientboundConfiguration().register(Manifest.TYPE, Manifest.CODEC);
        PayloadTypeRegistry.clientboundConfiguration().registerLarge(FileData.TYPE, FileData.CODEC, MAX_FILE + 1024,
                context -> PulseTransferGuard.active());
        PayloadTypeRegistry.serverboundConfiguration().register(Request.TYPE, Request.CODEC);
        PayloadTypeRegistry.serverboundConfiguration().register(Result.TYPE, Result.CODEC);
    }
}
