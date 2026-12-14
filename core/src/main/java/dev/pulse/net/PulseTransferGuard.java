package dev.pulse.net;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks the files the client has actually requested during one join.
 *
 * <p>File payloads are large and are decoded on the network thread before any receiver runs. Fabric asks this
 * guard (through the payload decode predicate) whether a file payload may be decoded at all, so a malicious
 * server cannot make the client buffer a 64 MB payload before it has even seen a manifest and the player has
 * consented. The declared entry size is also the hard limit for the decoded array.
 */
public final class PulseTransferGuard {
    private static final Map<String, Integer> EXPECTED = new ConcurrentHashMap<>();

    private PulseTransferGuard() {
    }

    public static void expect(String sha256, long size) {
        if (!PulsePayloads.isValidSha256(sha256)) return;
        if (size < 0 || size > PulsePayloads.MAX_FILE) return;
        EXPECTED.put(sha256, (int) size);
    }

    /** Called once a file has been verified and stored, so duplicates are rejected at decode time. */
    public static void received(String sha256) {
        EXPECTED.remove(sha256);
    }

    public static void clear() {
        EXPECTED.clear();
    }

    public static boolean active() {
        return !EXPECTED.isEmpty();
    }

    /** Maximum byte length accepted for this hash, or -1 when the client is not waiting for it. */
    public static int allowedSize(String sha256) {
        Integer size = EXPECTED.get(sha256);
        return size == null ? -1 : Math.min(size, PulsePayloads.MAX_FILE);
    }
}
