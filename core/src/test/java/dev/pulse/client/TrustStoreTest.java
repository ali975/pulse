package dev.pulse.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.pulse.net.PulsePayloads;

class TrustStoreTest {
    @TempDir
    Path temp;

    private static final String HASH_A = "a".repeat(64);
    private static final String HASH_B = "b".repeat(64);

    @Test
    void trustIsPerServerAndPersists() {
        Path file = temp.resolve("trust.json");
        TrustStore store = new TrustStore(file);
        assertFalse(store.isTrusted("server:example.com:25565", List.of(HASH_A)));
        store.trust("server:example.com:25565", List.of(HASH_A));
        assertTrue(store.isTrusted("server:example.com:25565", List.of(HASH_A)));
        assertTrue(store.isTrusted("server:example.com:25565", List.of())); // containsAll on empty
        assertFalse(store.isTrusted("server:other.example:25565", List.of(HASH_A)));
        assertFalse(store.isTrusted("server:example.com:25565", List.of(HASH_B)));

        TrustStore reloaded = new TrustStore(file);
        assertTrue(reloaded.isTrusted("server:example.com:25565", List.of(HASH_A)));
        assertFalse(reloaded.isTrusted("server:example.com:25565", List.of(HASH_B)));
    }

    @Test
    void serverAddressNormalization() {
        assertEquals("localhost:25565", JoinFlow.ServerIdentity.normalizeAddress("localhost"));
        assertEquals("localhost:25565", JoinFlow.ServerIdentity.normalizeAddress("LOCALHOST:25565"));
        assertEquals("play.example.com:25570", JoinFlow.ServerIdentity.normalizeAddress("play.example.com:25570"));
    }

    @Test
    void manifestVersionTruncationMatchesPrefix() {
        String longVersion = "v".repeat(PulsePayloads.MAX_VERSION) + "-build.42";
        String wire = longVersion.substring(0, PulsePayloads.MAX_VERSION);
        assertTrue(JoinFlow.versionMatches(longVersion, wire));
        assertTrue(JoinFlow.versionMatches("1.0", "1.0"));
        assertFalse(JoinFlow.versionMatches("1.1", "1.0"));
        assertFalse(JoinFlow.versionMatches("1.0-extra", "1.0"), "short versions still require an exact match");
    }

    @Test
    void corruptTrustFileFailsSafeToEmpty() throws Exception {
        Path file = temp.resolve("trust.json");
        Files.writeString(file, "{ this is not json");
        TrustStore store = new TrustStore(file);
        assertFalse(store.isTrusted("server:x:1", List.of(HASH_A)));
        store.trust("server:x:1", List.of(HASH_A));
        assertTrue(new TrustStore(file).isTrusted("server:x:1", List.of(HASH_A)));
    }
}
