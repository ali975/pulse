package dev.pulse.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PulsePayloadsTest {
    private static final String SHA = "0123456789abcdef".repeat(4);

    @AfterEach
    void clearGuard() {
        PulseTransferGuard.clear();
    }

    private static FriendlyByteBuf buffer() {
        return new FriendlyByteBuf(Unpooled.buffer());
    }

    @Test
    void manifestRoundTrip() {
        PulsePayloads.ModEntry entry = new PulsePayloads.ModEntry("example_mod", "1.2.3", "Example", SHA, 1234);
        PulsePayloads.Manifest in = new PulsePayloads.Manifest("My Server", List.of(entry));
        FriendlyByteBuf buf = buffer();
        PulsePayloads.Manifest.CODEC.encode(buf, in);
        PulsePayloads.Manifest out = PulsePayloads.Manifest.CODEC.decode(buf);
        assertEquals(in, out);
    }

    @Test
    void manifestRejectsHugeOrNegativeCounts() {
        FriendlyByteBuf huge = buffer();
        huge.writeUtf("server");
        huge.writeVarInt(500_000_000);
        assertThrows(DecoderException.class, () -> PulsePayloads.Manifest.CODEC.decode(huge));

        FriendlyByteBuf negative = buffer();
        negative.writeUtf("server");
        negative.writeVarInt(-1);
        assertThrows(DecoderException.class, () -> PulsePayloads.Manifest.CODEC.decode(negative));
    }

    @Test
    void manifestRejectsBadFields() {
        FriendlyByteBuf badSha = buffer();
        badSha.writeUtf("server");
        badSha.writeVarInt(1);
        badSha.writeUtf("ok");
        badSha.writeUtf("1");
        badSha.writeUtf("Ok");
        badSha.writeUtf("not-a-sha");
        badSha.writeVarLong(1);
        assertThrows(DecoderException.class, () -> PulsePayloads.Manifest.CODEC.decode(badSha));

        FriendlyByteBuf badSize = buffer();
        badSize.writeUtf("server");
        badSize.writeVarInt(1);
        badSize.writeUtf("ok");
        badSize.writeUtf("1");
        badSize.writeUtf("Ok");
        badSize.writeUtf(SHA);
        badSize.writeVarLong(PulsePayloads.MAX_FILE + 1L);
        assertThrows(DecoderException.class, () -> PulsePayloads.Manifest.CODEC.decode(badSize));
    }

    @Test
    void requestRoundTripAndLimits() {
        PulsePayloads.Request in = new PulsePayloads.Request(true, List.of(SHA));
        FriendlyByteBuf buf = buffer();
        PulsePayloads.Request.CODEC.encode(buf, in);
        assertEquals(in, PulsePayloads.Request.CODEC.decode(buf));

        FriendlyByteBuf huge = buffer();
        huge.writeBoolean(true);
        huge.writeVarInt(Integer.MAX_VALUE);
        assertThrows(DecoderException.class, () -> PulsePayloads.Request.CODEC.decode(huge));

        FriendlyByteBuf bad = buffer();
        bad.writeBoolean(true);
        bad.writeVarInt(1);
        bad.writeUtf("../../etc/passwd");
        assertThrows(DecoderException.class, () -> PulsePayloads.Request.CODEC.decode(bad));
    }

    @Test
    void fileDataOnlyDecodesRequestedFilesWithinDeclaredSize() {
        byte[] data = new byte[16];
        Arrays.fill(data, (byte) 7);
        java.util.function.Supplier<FriendlyByteBuf> encoded = () -> {
            FriendlyByteBuf buf = buffer();
            PulsePayloads.FileData.CODEC.encode(buf, new PulsePayloads.FileData(SHA, data));
            return buf;
        };

        // Not requested yet: rejected before any byte array is allocated.
        assertThrows(DecoderException.class, () -> PulsePayloads.FileData.CODEC.decode(encoded.get()));

        PulseTransferGuard.expect(SHA, 8);
        assertThrows(DecoderException.class, () -> PulsePayloads.FileData.CODEC.decode(encoded.get()));

        PulseTransferGuard.clear();
        PulseTransferGuard.expect(SHA, 16);
        PulsePayloads.FileData decoded = PulsePayloads.FileData.CODEC.decode(encoded.get());
        assertTrue(Arrays.equals(data, decoded.data()));

        PulseTransferGuard.received(SHA);
        assertThrows(DecoderException.class, () -> PulsePayloads.FileData.CODEC.decode(encoded.get()));
    }

    @Test
    void resultMessageIsBounded() {
        String longMessage = "x".repeat(PulsePayloads.MAX_MESSAGE + 500);
        FriendlyByteBuf buf = buffer();
        PulsePayloads.Result.CODEC.encode(buf, new PulsePayloads.Result(false, longMessage));
        PulsePayloads.Result out = PulsePayloads.Result.CODEC.decode(buf);
        assertFalse(out.ok());
        assertEquals(PulsePayloads.MAX_MESSAGE, out.message().length());
    }

    @Test
    void validatorsAndTruncate() {
        assertTrue(PulsePayloads.isValidSha256(SHA));
        assertFalse(PulsePayloads.isValidSha256(SHA.toUpperCase()));
        assertFalse(PulsePayloads.isValidSha256(SHA + "0"));
        assertTrue(PulsePayloads.isValidModId("fabric-language-kotlin"));
        assertFalse(PulsePayloads.isValidModId("Bad/Id"));
        assertFalse(PulsePayloads.isValidModId(""));
        assertEquals("abc", PulsePayloads.truncate("abcdef", 3));
        assertEquals("", PulsePayloads.truncate(null, 3));
        assertThrows(IllegalArgumentException.class, () -> new PulsePayloads.ModEntry("ok", "1", "n", "zz", 1));
    }
}
