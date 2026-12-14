package dev.pulse.client;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import dev.pulse.PulseLog;

/** Remembers which mod files (by hash) the player accepted for which server. */
final class TrustStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path file;
    private final Map<String, Set<String>> trusted = new HashMap<>();

    TrustStore(Path file) {
        this.file = file;
        if (Files.exists(file)) {
            try (Reader r = Files.newBufferedReader(file)) {
                Map<String, Set<String>> data = GSON.fromJson(r, new TypeToken<Map<String, Set<String>>>() {
                }.getType());
                if (data != null) trusted.putAll(data);
            } catch (IOException | RuntimeException e) {
                PulseLog.LOG.warn("Ignoring unreadable {}", file, e);
            }
        }
    }

    boolean isTrusted(String server, Collection<String> hashes) {
        Set<String> known = trusted.get(server);
        return known != null && known.containsAll(hashes);
    }

    void trust(String server, Collection<String> hashes) {
        trusted.computeIfAbsent(server, k -> new HashSet<>()).addAll(hashes);
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), "trust", ".tmp");
            try {
                try (Writer w = Files.newBufferedWriter(temp)) {
                    GSON.toJson(trusted, w);
                }
                try {
                    Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            PulseLog.LOG.warn("Cannot save {}", file, e);
        }
    }
}
