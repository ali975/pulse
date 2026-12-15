package dev.pulse.installer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstallerTest {
    @TempDir
    Path temp;

    @Test
    void jsonRoundTripPreservesData() {
        String input = "{\"profiles\":{\"keep\":{\"name\":\"Kéép \\\"me\\\"\",\"lastUsed\":\"2026-01-02T03:04:05Z\"}},\"version\":3,\"flag\":true,\"n\":null,\"list\":[1,\"two\",false]}";
        Object parsed = Json.parse(input);
        String written = Json.write(parsed);
        assertEquals(parsed, Json.parse(written));
        Map<String, Object> root = Json.object(Json.parse(written));
        assertEquals(3, ((Number) root.get("version")).intValue());
        assertTrue(written.contains("Kéép"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("{broken"));
    }

    private static Map<String, Object> validProfile() {
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", Installer.FABRIC_VERSION_ID);
        profile.put("inheritsFrom", Installer.MINECRAFT_VERSION);
        profile.put("releaseTime", "2026-12-09T10:29:11+0000");
        profile.put("time", "2026-12-09T10:29:11+0000");
        profile.put("type", "release");
        profile.put("mainClass", "net.fabricmc.loader.impl.launch.knot.KnotClient");
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("game", new ArrayList<>());
        arguments.put("jvm", List.of("-XX:+UnlockDiagnosticVMOptions", "-DFabricMcEmu= net.minecraft.client.main.Main "));
        profile.put("arguments", arguments);
        Map<String, Object> lib = new LinkedHashMap<>();
        lib.put("name", "net.fabricmc:fabric-loader:" + Installer.LOADER_VERSION);
        lib.put("url", "https://maven.fabricmc.net/");
        lib.put("sha1", "0".repeat(40));
        profile.put("libraries", List.of(lib));
        return profile;
    }

    @Test
    @SuppressWarnings("unchecked")
    void fabricProfileValidationRejectsTampering() throws Exception {
        Installer.validateFabricProfile(validProfile());

        Map<String, Object> badAgent = validProfile();
        ((Map<String, Object>) badAgent.get("arguments")).put("jvm", List.of("-javaagent:/tmp/evil.jar"));
        assertThrows(IOException.class, () -> Installer.validateFabricProfile(badAgent));

        Map<String, Object> badArgFile = validProfile();
        ((Map<String, Object>) badArgFile.get("arguments")).put("jvm", List.of("@/tmp/args.txt"));
        assertThrows(IOException.class, () -> Installer.validateFabricProfile(badArgFile));

        Map<String, Object> badHost = validProfile();
        Map<String, Object> lib = new LinkedHashMap<>();
        lib.put("name", "x:y:1");
        lib.put("url", "https://evil.example/");
        lib.put("sha1", "0".repeat(40));
        badHost.put("libraries", List.of(lib));
        assertThrows(IOException.class, () -> Installer.validateFabricProfile(badHost));

        Map<String, Object> extraKey = validProfile();
        extraKey.put("logging", Map.of());
        assertThrows(IOException.class, () -> Installer.validateFabricProfile(extraKey));

        Map<String, Object> wrongId = validProfile();
        wrongId.put("id", "other");
        assertThrows(IOException.class, () -> Installer.validateFabricProfile(wrongId));
    }

    @Test
    void fabricProfileIsReusedWhenValid() throws Exception {
        Path versionDir = temp.resolve("versions").resolve(Installer.FABRIC_VERSION_ID);
        Files.createDirectories(versionDir);
        Map<String, Object> profile = validProfile();
        profile.put("releaseTime", "reused-marker");
        Path file = versionDir.resolve(Installer.FABRIC_VERSION_ID + ".json");
        Files.writeString(file, Json.write(profile));
        Installer installer = new Installer(line -> { }, Installer.byId("windows-x64"));
        installer.installFabricVersion(temp);
        assertTrue(Files.readString(file).contains("reused-marker"));
    }

    @Test
    void launcherProfilesPreservedAndBackupIsPristine() throws Exception {
        Path minecraft = temp.resolve("mc");
        Files.createDirectories(minecraft);
        Path profiles = minecraft.resolve("launcher_profiles.json");
        String original = "{\"profiles\":{\"keep\":{\"name\":\"Keep me\",\"type\":\"custom\",\"lastUsed\":\"2020-01-01\"}},\"settings\":{\"locale\":\"tr\"}}";
        Files.writeString(profiles, original);
        Installer installer = new Installer(line -> { }, Installer.byId("windows-x64"));
        installer.updateLauncherProfiles(minecraft, minecraft.resolve("pulse"), minecraft.resolve("pulse/pulse-agent.jar"),
                minecraft.resolve("runtime/jbr/bin/java"));
        Map<String, Object> first = Json.object(Json.parse(Files.readString(profiles)));
        assertEquals("tr", Json.object(first.get("settings")).get("locale"));
        assertNotNull(Json.object(first.get("profiles")).get("keep"));
        Map<String, Object> pulse = Json.object(Json.object(first.get("profiles")).get(Installer.PROFILE_ID));
        assertTrue(String.valueOf(pulse.get("javaArgs")).contains("-javaagent:"));

        installer.updateLauncherProfiles(minecraft, minecraft.resolve("pulse"), minecraft.resolve("pulse/pulse-agent.jar"),
                minecraft.resolve("runtime/jbr/bin/java"));
        String backup = Files.readString(minecraft.resolve("launcher_profiles.json.pulse-backup"));
        assertEquals(original, backup, "the pre-Pulse backup must not be overwritten by a second run");
        Map<String, Object> second = Json.object(Json.parse(Files.readString(profiles)));
        assertEquals("2020-01-01", Json.object(Json.object(second.get("profiles")).get("keep")).get("lastUsed"));
    }

    @Test
    void zipSlipIsRejected() throws Exception {
        Path zipFile = temp.resolve("bad.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(zipFile))) {
            zip.putNextEntry(new ZipEntry("../escape.txt"));
            zip.write("evil".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        Path destination = Files.createDirectory(temp.resolve("out"));
        assertThrows(IOException.class, () -> Installer.unzip(zipFile, destination));
        assertFalse(Files.exists(temp.resolve("escape.txt")));
    }

    @Test
    void zipExtractsRegularFile() throws Exception {
        Path zipFile = temp.resolve("ok.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(zipFile))) {
            zip.putNextEntry(new ZipEntry("dir/hello.txt"));
            zip.write("hello".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        Path destination = Files.createDirectory(temp.resolve("ok-out"));
        Installer.unzip(zipFile, destination);
        assertEquals("hello", Files.readString(destination.resolve("dir/hello.txt")));
    }

    @Test
    void tarTraversalAndSymlinkChainCannotEscape() throws Exception {
        Installer installer = new Installer(line -> { }, Installer.byId("windows-x64"));
        Path destination = Files.createDirectory(temp.resolve("tar-out"));

        Path traversal = temp.resolve("traversal.tar.gz");
        writeTarGz(traversal, List.of(
                entry("0", "../escape.txt", null, null, "evil".getBytes(StandardCharsets.UTF_8))));
        assertThrows(IOException.class, () -> installer.untarGz(traversal, destination));
        assertFalse(Files.exists(temp.resolve("escape.txt")));

        // A chain that walks two levels above the extraction root: b -> ".", a -> "b/..", c -> "a/..".
        // With destination = sandbox/x/tar-out, the chain resolves to sandbox (two levels above root).
        Path sandbox = Files.createDirectory(temp.resolve("sandbox"));
        Files.createDirectory(sandbox.resolve("x"));
        Path chainRoot = Files.createDirectory(sandbox.resolve("x/tar-out"));
        Path secret = sandbox.resolve("outside.txt");
        Files.writeString(secret, "original");
        Path chain = temp.resolve("chain.tar.gz");
        writeTarGz(chain, List.of(
                entry("2", "b", null, ".", null),
                entry("2", "a", null, "b/..", null),
                entry("2", "c", null, "a/..", null),
                entry("0", "c/escaped.txt", null, null, "pwned".getBytes(StandardCharsets.UTF_8)),
                entry("1", "stolen.txt", null, "b/../outside.txt", null)));
        boolean linksSupported;
        try {
            Path probe = temp.resolve("probe-link");
            Files.createSymbolicLink(probe, Path.of("."));
            linksSupported = true;
            Files.deleteIfExists(probe);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            linksSupported = false;
        }
        if (linksSupported) {
            assertThrows(IOException.class, () -> installer.untarGz(chain, chainRoot),
                    "an escaping symlink chain must be rejected");
        } else {
            try {
                installer.untarGz(chain, chainRoot);
            } catch (IOException ignored) {
                // symlinks cannot be created on this host; extraction may still reject the chain
            }
        }
        assertFalse(Files.exists(sandbox.resolve("escaped.txt")), "a symlink chain must never write outside the root");
        assertFalse(Files.exists(sandbox.resolve("x/escaped.txt")), "a symlink chain must never write outside the root");
        assertFalse(Files.exists(chainRoot.resolve("stolen.txt")), "a hardlink must not copy an outside file into the root");
        assertEquals("original", Files.readString(secret));
    }

    @Test
    void symlinkResolutionCheckRejectsEscapingRelativeTargets() throws Exception {
        Path root = Files.createDirectory(temp.resolve("res-root")).toRealPath();
        Path sub = Files.createDirectory(root.resolve("sub")).toRealPath();
        assertTrue(Installer.resolvesInsideRoot(root, sub, Path.of("../other")));
        assertTrue(Installer.resolvesInsideRoot(root, sub, Path.of("child/file")));
        assertFalse(Installer.resolvesInsideRoot(root, sub, Path.of("../../outside")));
        assertFalse(Installer.resolvesInsideRoot(root, root, Path.of("../outside")));
        // If the host lets us create symlinks, verify a chain is resolved and rejected.
        try {
            Path b = root.resolve("b");
            Files.createSymbolicLink(b, Path.of("."));
            assertFalse(Installer.resolvesInsideRoot(root, root, Path.of("b/..")));
            assertFalse(Installer.resolvesInsideRoot(root, sub, Path.of("../b/..")));
        } catch (UnsupportedOperationException | IOException | SecurityException ignored) {
            // symlinks not available on this file system/user
        }
    }

    @Test
    void rootDirectoryEntriesNamedDotAreAccepted() throws Exception {
        Installer installer = new Installer(line -> { }, Installer.byId("windows-x64"));
        Path destination = Files.createDirectory(temp.resolve("dot-out"));
        Path archive = temp.resolve("dot.tar.gz");
        writeTarGz(archive, List.of(
                entry("5", "./", null, null, null),
                entry("5", "./sub/", null, null, null),
                entry("0", "./sub/a.txt", null, null, "ok".getBytes(StandardCharsets.UTF_8))));
        installer.untarGz(archive, destination);
        assertEquals("ok", Files.readString(destination.resolve("sub/a.txt")));

        Path zipFile = temp.resolve("dot.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(zipFile))) {
            zip.putNextEntry(new ZipEntry("./"));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("./b.txt"));
            zip.write("zip".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        Installer.unzip(zipFile, destination);
        assertEquals("zip", Files.readString(destination.resolve("b.txt")));
    }

    @Test
    void freshInstallBackupStaysPristine() throws Exception {
        Path minecraft = Files.createDirectory(temp.resolve("fresh-mc"));
        Installer installer = new Installer(line -> { }, Installer.byId("windows-x64"));
        installer.updateLauncherProfiles(minecraft, minecraft.resolve("pulse"), minecraft.resolve("pulse/pulse-agent.jar"),
                minecraft.resolve("runtime/jbr/bin/java"));
        Path backup = minecraft.resolve("launcher_profiles.json.pulse-backup");
        assertTrue(Files.exists(backup), "a fresh install still records the empty pre-Pulse state");
        assertFalse(Files.readString(backup).contains("pulse-26.3"));
        installer.updateLauncherProfiles(minecraft, minecraft.resolve("pulse"), minecraft.resolve("pulse/pulse-agent.jar"),
                minecraft.resolve("runtime/jbr/bin/java"));
        assertFalse(Files.readString(backup).contains("pulse-26.3"), "re-running must not back up a Pulse-modified file");
    }

    @Test
    void tarExtractsNormalEntries() throws Exception {
        Installer installer = new Installer(line -> { }, Installer.byId("windows-x64"));
        Path destination = Files.createDirectory(temp.resolve("tar-ok"));
        Path archive = temp.resolve("ok.tar.gz");
        writeTarGz(archive, List.of(
                entry("5", "top/", null, null, null),
                entry("0", "top/a.txt", null, null, "hello".getBytes(StandardCharsets.UTF_8))));
        installer.untarGz(archive, destination);
        assertEquals("hello", Files.readString(destination.resolve("top/a.txt")));
    }

    @Test
    void downloadCopyEnforcesLimitsAndTimeout() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        IOException tooBig = assertThrows(IOException.class, () ->
                Installer.copyWithTimeout(new ByteArrayInputStream(new byte[100]), out, Duration.ofSeconds(2), 10, "test"));
        assertTrue(tooBig.getMessage().contains("exceeds"));

        CountDownLatch closed = new CountDownLatch(1);
        InputStream stalled = new InputStream() {
            @Override
            public int read() throws IOException {
                try {
                    if (closed.await(10, TimeUnit.SECONDS)) return -1;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return -1;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return read();
            }

            @Override
            public void close() {
                closed.countDown();
            }
        };
        long before = System.nanoTime();
        IOException timeout = assertThrows(IOException.class, () ->
                Installer.copyWithTimeout(stalled, out, Duration.ofMillis(1000), 100, "slow"));
        long elapsedMs = (System.nanoTime() - before) / 1_000_000;
        assertTrue(timeout.getMessage().contains("stalled"), timeout.getMessage());
        assertTrue(elapsedMs < 8000, "watchdog must stop a stalled body promptly, took " + elapsedMs + " ms");
    }

    // ---- minimal TAR.GZ writer for the extraction tests ----------------------------------------------------

    private record TarEntry(char type, String name, String linkName, byte[] data) {
    }

    private static TarEntry entry(String type, String name, String unused, String linkName, byte[] data) {
        return new TarEntry(type.charAt(0), name, linkName, data);
    }

    private static void writeTarGz(Path file, List<TarEntry> entries) throws IOException {
        try (OutputStream raw = Files.newOutputStream(file); GZIPOutputStream gz = new GZIPOutputStream(raw)) {
            for (TarEntry entry : entries) {
                byte[] header = new byte[512];
                putString(header, 0, 100, entry.name());
                putOctal(header, 100, 8, entry.type() == '5' ? 0755 : 0644L);
                putOctal(header, 108, 8, 0);
                putOctal(header, 116, 8, 0);
                putOctal(header, 124, 12, entry.data() == null ? 0 : entry.data().length);
                putOctal(header, 136, 12, 0);
                for (int i = 148; i < 156; i++) header[i] = ' ';
                header[156] = (byte) entry.type();
                if (entry.linkName() != null) putString(header, 157, 100, entry.linkName());
                putString(header, 257, 6, "ustar");
                header[263] = '0';
                header[264] = '0';
                long sum = 0;
                for (byte b : header) sum += (b & 0xff);
                String checksum = String.format("%06o", sum);
                for (int i = 0; i < 6; i++) header[148 + i] = (byte) checksum.charAt(i);
                header[154] = 0;
                header[155] = ' ';
                gz.write(header);
                if (entry.data() != null && entry.data().length > 0) {
                    gz.write(entry.data());
                    int pad = (512 - entry.data().length % 512) % 512;
                    gz.write(new byte[pad]);
                }
            }
            gz.write(new byte[1024]);
        }
    }

    private static void putString(byte[] block, int offset, int length, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(bytes, 0, block, offset, Math.min(bytes.length, length));
    }

    private static void putOctal(byte[] block, int offset, int length, long value) {
        String text = String.format("%0" + (length - 1) + "o", value);
        for (int i = 0; i < length - 1; i++) block[offset + i] = (byte) text.charAt(i);
        block[offset + length - 1] = 0;
    }
}
