package dev.pulse.installer;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Installs an isolated Pulse profile into the official Minecraft launcher. */
final class Installer {
    static final String MINECRAFT_VERSION = buildInfo("minecraft", "26.3");
    static final String LOADER_VERSION = buildInfo("loader", "0.20.1");
    static final String INSTALLER_VERSION = buildInfo("version", "0.2.0");
    static final String PROFILE_ID = "pulse-" + MINECRAFT_VERSION;
    static final String PROFILE_NAME = "Pulse " + MINECRAFT_VERSION;
    static final String FABRIC_VERSION_ID = "fabric-loader-" + LOADER_VERSION + "-" + MINECRAFT_VERSION;

    private static final String FABRIC_PROFILE_URL = "https://meta.fabricmc.net/v2/versions/loader/"
            + MINECRAFT_VERSION + "/" + LOADER_VERSION + "/profile/json";
    private static final String JBR_BASE_URL = "https://cache-redirector.jetbrains.com/intellij-jbr/";
    private static final String FABRIC_MAIN_CLASS = "net.fabricmc.loader.impl.launch.knot.KnotClient";
    private static final long MAX_DOWNLOAD_BYTES = 512L * 1024 * 1024;
    private static final long MAX_EXTRACT_BYTES = 2L * 1024 * 1024 * 1024;
    private static final long MAX_METADATA_BYTES = 16L * 1024 * 1024;
    private static final int MAX_ARCHIVE_ENTRIES = 200_000;
    private static final Set<String> ALLOWED_LIBRARY_HOSTS = Set.of(
            "maven.fabricmc.net", "libraries.minecraft.net", "repo.maven.apache.org", "repo1.maven.org");
    private static final Set<String> ALLOWED_PROFILE_KEYS = Set.of(
            "id", "inheritsFrom", "releaseTime", "time", "type", "mainClass", "arguments", "libraries", "complianceLevel");
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Pulse-Installer-Watchdog");
        t.setDaemon(true);
        return t;
    });

    private static final List<Platform> PLATFORMS = List.of(
            new Platform("windows-x64", "jbr-25.0.4-windows-x64-b508.27",
                    "jbr-25.0.4-windows-x64-b508.27.zip",
                    "b4a66887873d42c26a070b9f9cba36f923306880fddfede4a50874014284e30f9f64cf90caddfb2bfbea71c3c9c1fbfcb70c621c86edfd1d2318348ef8c98188",
                    "bin/javaw.exe"),
            new Platform("windows-aarch64", "jbr-25.0.4-windows-aarch64-b508.27",
                    "jbr-25.0.4-windows-aarch64-b508.27.zip",
                    "204dd559df5eeb74c74d563bb47fa859681c6cc8e1e6012f6c5e53d1733f1adb4ba0d1a79b454288769a452f4f2afba5fecb00a1b67bc59189565aa2fc580c14",
                    "bin/javaw.exe"),
            new Platform("linux-x64", "jbr-25.0.4-linux-x64-b508.27",
                    "jbr-25.0.4-linux-x64-b508.27.tar.gz",
                    "443dd35bef2bc18ae8fb8a64c257a73ca5a3636079b7de079509dc5fddd23ed58b6015110f64e0226e7d71be1fb363f6e83589a272b7e6b5fde16f6037466eae",
                    "bin/java"),
            new Platform("linux-aarch64", "jbr-25.0.4-linux-aarch64-b508.27",
                    "jbr-25.0.4-linux-aarch64-b508.27.tar.gz",
                    "6d8bb267890f83f57ed0a6d9b21885f2dd75416229cc78c2d8d7e75705daf6e7bc707c5df93aacbe4709a0a07cef5a4e07863358965f4d524321eb2f7e2861e6",
                    "bin/java"),
            new Platform("osx-x64", "jbr-25.0.4-osx-x64-b508.27",
                    "jbr-25.0.4-osx-x64-b508.27.tar.gz",
                    "28f9069c44b760f0663ae47777604977f9380b47ff04eef57d2b0aeb2ee27af451e9bae59698bc57802f31cdd995793d5227b770cc77741d42fba73d070e1cd4",
                    "Contents/Home/bin/java"),
            new Platform("osx-aarch64", "jbr-25.0.4-osx-aarch64-b508.27",
                    "jbr-25.0.4-osx-aarch64-b508.27.tar.gz",
                    "12906496b3a4f98ed189085d92256ad4eff088774dc45bb246995afa103a9fd09627d483e1493d34bfd033aa4de170f7dba085de8c0187c1e30c50b28221136b",
                    "Contents/Home/bin/java"));

    private final Consumer<String> log;
    private final Platform platform;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    Installer(Consumer<String> log) {
        this(log, detect());
    }

    Installer(Consumer<String> log, Platform platform) {
        this.log = log;
        this.platform = platform;
    }

    private static String buildInfo(String key, String fallback) {
        try (Reader reader = new java.io.InputStreamReader(
                Installer.class.getResourceAsStream("/pulse-installer.properties"), StandardCharsets.UTF_8)) {
            Properties props = new Properties();
            props.load(reader);
            String value = props.getProperty(key);
            return value == null || value.isBlank() ? fallback : value;
        } catch (IOException | RuntimeException e) {
            return fallback;
        }
    }

    Result install(Path minecraftDir, Path localRuntimeArchive) throws Exception {
        minecraftDir = minecraftDir.toAbsolutePath().normalize();
        Path gameDir = minecraftDir.resolve("pulse");
        Path mods = gameDir.resolve("mods");
        Path runtimeDir = minecraftDir.resolve("runtime");
        Files.createDirectories(runtimeDir);

        // Validate and install everything remote/expensive before replacing files in the live game directory.
        Path java = runtimeDir.resolve(platform.directory()).resolve(platform.javaPath());
        if (!Files.isRegularFile(java)) {
            installRuntime(runtimeDir, localRuntimeArchive);
        } else {
            log.accept("JetBrains Runtime zaten kurulu; yeniden indirilmiyor.");
            if (localRuntimeArchive != null) verifyArchive(localRuntimeArchive, "Runtime archive");
        }
        if (!Files.isRegularFile(java)) throw new IOException("JetBrains Runtime executable was not installed: " + java);

        log.accept("Fabric " + LOADER_VERSION + " / Minecraft " + MINECRAFT_VERSION + " profili hazırlanıyor…");
        installFabricVersion(minecraftDir);

        Files.createDirectories(mods);
        log.accept("Pulse çekirdeği ve Fabric API kuruluyor…");
        Path agent = gameDir.resolve("pulse-agent.jar");
        extractResource("pulse-agent.jar", agent);
        extractResource("pulse-core.jar", mods.resolve("pulse-core.jar"));
        extractResource("fabric-api.jar", mods.resolve("fabric-api.jar"));

        updateLauncherProfiles(minecraftDir, gameDir, agent, java);

        Result result = new Result(minecraftDir, gameDir, java, PROFILE_ID);
        verify(result);
        log.accept("Kurulum doğrulandı. Resmî launcher'da ‘" + PROFILE_NAME + "’ profilini seçebilirsin.");
        return result;
    }

    private Path verifyArchive(Path archive, String what) throws IOException {
        if (!Files.isRegularFile(archive)) throw new IOException(what + " does not exist: " + archive);
        String actual = sha512(archive);
        if (!actual.equals(platform.sha512())) {
            throw new IOException("JetBrains Runtime SHA-512 mismatch. Expected " + platform.sha512() + ", got " + actual);
        }
        return archive;
    }

    static Platform detect() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String osId;
        if (os.contains("win")) {
            osId = "windows";
        } else if (os.contains("mac") || os.contains("darwin")) {
            osId = "osx";
        } else if (os.contains("linux")) {
            osId = "linux";
        } else {
            throw new IllegalStateException("Desteklenmeyen işletim sistemi: " + os + " / " + arch
                    + ". Desteklenen platformlar: " + supportedIds());
        }
        String archId;
        if (arch.equals("amd64") || arch.equals("x86_64")) {
            archId = "x64";
        } else if (arch.equals("aarch64") || arch.equals("arm64")) {
            archId = "aarch64";
        } else {
            throw new IllegalStateException("Desteklenmeyen mimari: " + os + " / " + arch
                    + ". Desteklenen platformlar: " + supportedIds());
        }
        return byId(osId + "-" + archId);
    }

    static Platform byId(String id) {
        for (Platform platform : PLATFORMS) {
            if (platform.id().equals(id)) return platform;
        }
        throw new IllegalArgumentException("Bilinmeyen platform: " + id + ". Desteklenen platformlar: " + supportedIds());
    }

    private static String supportedIds() {
        StringBuilder ids = new StringBuilder();
        for (Platform platform : PLATFORMS) {
            if (ids.length() > 0) ids.append(", ");
            ids.append(platform.id());
        }
        return ids.toString();
    }

    private void installRuntime(Path runtimeDir, Path localArchive) throws Exception {
        Path archive = localArchive;
        boolean temporaryArchive = localArchive == null;
        boolean downloaded = false;
        if (archive == null) {
            archive = runtimeDir.resolve(platform.archive());
            if (!Files.isRegularFile(archive) || !sha512(archive).equals(platform.sha512())) {
                log.accept("JetBrains Runtime 25 indiriliyor (" + platform.id() + ")…");
                download(URI.create(platform.url()), archive);
                downloaded = true;
            }
        }
        archive = archive.toAbsolutePath().normalize();
        try {
            verifyArchive(archive, "Runtime archive");
        } catch (IOException e) {
            if (downloaded) Files.deleteIfExists(archive);
            throw e;
        }
        log.accept("JetBrains Runtime doğrulandı ve açılıyor…");
        deleteStaleTempDirs(runtimeDir);
        Path unpack = Files.createTempDirectory(runtimeDir, ".pulse-jbr-");
        boolean extracted = false;
        try {
            if (platform.archive().endsWith(".zip")) {
                unzip(archive, unpack);
            } else {
                untarGz(archive, unpack);
            }
            Path source = unpack.resolve(platform.directory());
            if (!Files.isDirectory(source)) throw new IOException("Unexpected JetBrains Runtime archive layout");
            Path target = runtimeDir.resolve(platform.directory());
            if (Files.exists(target)) deleteTree(target); // Clean up an interrupted earlier extraction.
            move(source, target);
            extracted = true;
        } finally {
            deleteTree(unpack);
            if (extracted && temporaryArchive) {
                try {
                    Files.deleteIfExists(archive);
                } catch (IOException e) {
                    log.accept("Geçici runtime arşivi silinemedi: " + archive);
                }
            }
        }
    }

    private void deleteStaleTempDirs(Path runtimeDir) {
        try (var entries = Files.list(runtimeDir)) {
            for (Path path : entries.filter(p -> p.getFileName().toString().startsWith(".pulse-jbr-")
                    && Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                try {
                    deleteTree(path);
                } catch (IOException e) {
                    log.accept("Eski geçici klasör silinemedi: " + path);
                }
            }
        } catch (IOException ignored) {
            // runtime directory is best effort
        }
    }

    void installFabricVersion(Path minecraftDir) throws Exception {
        Path versionDir = minecraftDir.resolve("versions").resolve(FABRIC_VERSION_ID);
        Files.createDirectories(versionDir);
        Path target = versionDir.resolve(FABRIC_VERSION_ID + ".json");
        if (Files.isRegularFile(target)) {
            try {
                validateFabricProfile(Json.object(Json.parse(Files.readString(target))));
                log.accept("Fabric profili zaten kurulu; yeniden indirilmiyor.");
                return;
            } catch (RuntimeException | IOException e) {
                log.accept("Kayıtlı Fabric profili geçersiz (" + e.getMessage() + "); yeniden indiriliyor…");
            }
        }
        Path temp = Files.createTempFile(versionDir, "profile", ".tmp");
        try {
            download(URI.create(FABRIC_PROFILE_URL), temp);
            Map<String, Object> profile = Json.object(Json.parse(Files.readString(temp)));
            validateFabricProfile(profile);
            move(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** Validates the downloaded Fabric Meta profile before it becomes a launcher version the official launcher runs. */
    static void validateFabricProfile(Map<String, Object> profile) throws IOException {
        for (String key : profile.keySet()) {
            if (!ALLOWED_PROFILE_KEYS.contains(key)) throw new IOException("Fabric profile has an unexpected field: " + key);
        }
        if (!FABRIC_VERSION_ID.equals(profile.get("id"))
                || !MINECRAFT_VERSION.equals(profile.get("inheritsFrom"))
                || !FABRIC_MAIN_CLASS.equals(profile.get("mainClass"))) {
            throw new IOException("Fabric Meta returned an unexpected profile");
        }
        if (profile.containsKey("type") && !"release".equals(profile.get("type"))) {
            throw new IOException("Fabric profile type is not release");
        }
        Object argsObject = profile.get("arguments");
        if (argsObject != null) {
            Map<String, Object> args;
            try {
                args = Json.object(argsObject);
            } catch (IllegalArgumentException e) {
                throw new IOException("Fabric profile arguments are malformed", e);
            }
            for (String key : args.keySet()) {
                if (!key.equals("game") && !key.equals("jvm")) {
                    throw new IOException("Fabric profile has an unexpected arguments section: " + key);
                }
            }
            Object jvmObject = args.get("jvm");
            if (jvmObject != null && !(jvmObject instanceof List<?>)) throw new IOException("Malformed profile JVM arguments");
            if (jvmObject instanceof List<?> jvm) {
                for (Object item : jvm) {
                    if (!(item instanceof String arg)) throw new IOException("Malformed profile JVM argument");
                    String lower = arg.toLowerCase(Locale.ROOT);
                    if (lower.startsWith("-javaagent") || lower.startsWith("-agentpath") || lower.startsWith("-agentlib")
                            || lower.startsWith("-xbootclasspath") || arg.startsWith("@") || lower.contains("javaagent")) {
                        throw new IOException("Fabric profile contains an unsafe JVM argument: " + arg);
                    }
                }
            }
            Object gameObject = args.get("game");
            if (gameObject != null && !(gameObject instanceof List<?>)) throw new IOException("Malformed profile game arguments");
        }
        Object librariesObject = profile.get("libraries");
        if (!(librariesObject instanceof List<?> libraries) || libraries.isEmpty()) {
            throw new IOException("Fabric profile has no libraries");
        }
        for (Object item : libraries) {
            Map<String, Object> library;
            try {
                library = Json.object(item);
            } catch (IllegalArgumentException e) {
                throw new IOException("Fabric profile library entry is malformed", e);
            }
            if (!(library.get("name") instanceof String name) || name.isBlank()) {
                throw new IOException("Fabric profile library has no name");
            }
            Object urlObject = library.get("url");
            if (urlObject != null) {
                if (!(urlObject instanceof String urlText)) throw new IOException("Fabric profile library URL is not a string");
                URI uri;
                try {
                    uri = URI.create(urlText);
                } catch (IllegalArgumentException e) {
                    throw new IOException("Malformed library URL: " + urlText, e);
                }
                String host = uri.getHost();
                if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null
                        || !ALLOWED_LIBRARY_HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
                    throw new IOException("Fabric profile library uses a disallowed URL: " + urlText);
                }
            }
            boolean loaderLibrary = ("net.fabricmc:fabric-loader:" + LOADER_VERSION).equals(name);
            if (!loaderLibrary && library.get("sha1") == null && library.get("sha256") == null) {
                throw new IOException("Fabric profile library has no checksum: " + name);
            }
        }
    }

    void updateLauncherProfiles(Path minecraftDir, Path gameDir, Path agent, Path java) throws Exception {
        Path file = minecraftDir.resolve("launcher_profiles.json");
        Path backup = minecraftDir.resolve("launcher_profiles.json.pulse-backup");
        Map<String, Object> root;
        if (Files.isRegularFile(file)) {
            root = Json.object(Json.parse(Files.readString(file)));
            // Keep the first pre-Pulse backup pristine across re-installs.
            if (!Files.exists(backup)) Files.copy(file, backup);
        } else {
            root = new LinkedHashMap<>();
            // Record that no launcher profile existed before Pulse, so a re-run does not back up a Pulse-only file.
            if (!Files.exists(backup)) Files.writeString(backup, "{}\n");
        }

        Map<String, Object> profiles;
        Object existingProfiles = root.get("profiles");
        if (existingProfiles == null) {
            profiles = new LinkedHashMap<>();
            root.put("profiles", profiles);
        } else {
            profiles = Json.object(existingProfiles);
        }

        Object old = profiles.get(PROFILE_ID);
        Map<String, Object> profile = old == null ? new LinkedHashMap<>() : new LinkedHashMap<>(Json.object(old));
        String now = Instant.now().toString();
        profile.putIfAbsent("created", now);
        profile.put("lastUsed", now);
        profile.put("name", PROFILE_NAME);
        profile.put("type", "custom");
        profile.put("lastVersionId", FABRIC_VERSION_ID);
        profile.put("gameDir", gameDir.toString());
        profile.put("javaDir", java.toString());
        profile.put("javaArgs", "-XX:+AllowEnhancedClassRedefinition -javaagent:\""
                + agent.toString().replace('\\', '/') + "\" -Xmx3G");
        profile.put("icon", "Furnace");
        profiles.put(PROFILE_ID, profile);
        root.putIfAbsent("version", new java.math.BigDecimal(3));
        atomicWrite(file, Json.write(root).getBytes(StandardCharsets.UTF_8));
    }

    private void verify(Result result) throws IOException {
        Path gameDir = result.gameDir();
        for (Path required : new Path[] {
                gameDir.resolve("pulse-agent.jar"), gameDir.resolve("mods/pulse-core.jar"),
                gameDir.resolve("mods/fabric-api.jar"), result.javaExecutable(),
                result.minecraftDir().resolve("versions/" + FABRIC_VERSION_ID + "/" + FABRIC_VERSION_ID + ".json")
        }) {
            if (!Files.isRegularFile(required) || Files.size(required) == 0) {
                throw new IOException("Installation verification failed: " + required);
            }
        }
        Map<String, Object> root = Json.object(Json.parse(Files.readString(
                result.minecraftDir().resolve("launcher_profiles.json"))));
        Map<String, Object> profile = Json.object(Json.object(root.get("profiles")).get(result.profileId()));
        if (!FABRIC_VERSION_ID.equals(profile.get("lastVersionId"))) {
            throw new IOException("Launcher profile points to the wrong version");
        }
        String args = String.valueOf(profile.get("javaArgs"));
        if (!args.contains("-XX:+AllowEnhancedClassRedefinition") || !args.contains("-javaagent:")) {
            throw new IOException("Launcher profile is missing the Pulse agent arguments");
        }
    }

    private void extractResource(String name, Path target) throws IOException {
        String resource = "/pulse/" + name;
        try (InputStream in = Installer.class.getResourceAsStream(resource)) {
            if (in == null) throw new IOException("Bundled file is missing: " + resource);
            atomicWrite(target, in.readAllBytes());
        }
    }

    private void download(URI uri, Path target) throws Exception {
        Files.createDirectories(target.toAbsolutePath().getParent());
        Path temp = Files.createTempFile(target.toAbsolutePath().getParent(), "download", ".tmp");
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(5))
                .header("User-Agent", "Pulse-Installer/" + INSTALLER_VERSION).GET().build();
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                // Closing releases the connection; the error body is not used.
                response.body().close();
                throw new IOException("HTTP " + response.statusCode() + " while downloading " + uri);
            }
            try (InputStream in = response.body(); OutputStream out = new BufferedOutputStream(Files.newOutputStream(temp))) {
                copyWithTimeout(in, out, Duration.ofSeconds(60), MAX_DOWNLOAD_BYTES, uri.toString());
            }
            move(temp, target);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * HttpRequest.timeout covers the response headers, not the body stream, so a stalled CDN body would hang
     * forever. A watchdog closes the stream after a period without bytes; a hard byte cap bounds the download.
     */
    static void copyWithTimeout(InputStream in, OutputStream out, Duration idle, long maxBytes, String what) throws IOException {
        AtomicBoolean stalled = new AtomicBoolean();
        AtomicLong lastActivity = new AtomicLong(System.nanoTime());
        long idleMillis = Math.max(1000, idle.toMillis());
        ScheduledFuture<?> watchdog = WATCHDOG.scheduleAtFixedRate(() -> {
            if (System.nanoTime() - lastActivity.get() > idle.toNanos()) {
                stalled.set(true);
                try {
                    in.close();
                } catch (IOException ignored) {
                    // the read below reports the interruption
                }
            }
        }, idleMillis, Math.max(500, idleMillis / 3), TimeUnit.MILLISECONDS);
        byte[] buffer = new byte[64 * 1024];
        try {
            long total = 0;
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read == 0) continue;
                total += read;
                if (total > maxBytes) throw new IOException("Download exceeds " + maxBytes + " bytes: " + what);
                out.write(buffer, 0, read);
                lastActivity.set(System.nanoTime());
            }
            if (stalled.get()) throw new IOException("Download stalled for " + idle.toSeconds() + "s: " + what);
        } catch (IOException e) {
            if (stalled.get()) throw new IOException("Download stalled for " + idle.toSeconds() + "s: " + what, e);
            throw e;
        } finally {
            watchdog.cancel(true);
        }
    }

    static void unzip(Path archive, Path destination) throws IOException {
        Path root = destination.toRealPath();
        int entries = 0;
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(Files.newInputStream(archive)))) {
            ZipEntry entry;
            byte[] buffer = new byte[64 * 1024];
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > MAX_ARCHIVE_ENTRIES) throw new IOException("ZIP has too many entries");
                String name = entry.getName();
                if (name.indexOf('\0') >= 0) throw new IOException("Unsafe ZIP entry");
                Path target = root.resolve(name).normalize();
                if (!target.startsWith(root)) throw new IOException("Unsafe ZIP entry: " + name);
                if (entry.isDirectory()) {
                    if (target.equals(root)) continue;
                    ensureParent(root, target);
                    rejectSymlinkTarget(target, "ZIP directory " + name);
                    Files.createDirectories(target);
                } else {
                    if (target.equals(root)) throw new IOException("Unsafe ZIP entry: " + name);
                    ensureParent(root, target);
                    rejectSymlinkTarget(target, "ZIP entry " + name);
                    try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(target))) {
                        int n;
                        while ((n = zip.read(buffer)) >= 0) {
                            if (n == 0) continue;
                            total += n;
                            if (total > MAX_EXTRACT_BYTES) throw new IOException("ZIP expands beyond " + MAX_EXTRACT_BYTES + " bytes");
                            out.write(buffer, 0, n);
                        }
                    }
                }
                zip.closeEntry();
            }
        }
    }

    void untarGz(Path archive, Path destination) throws IOException {
        Path root = destination.toRealPath();
        try (InputStream in = new GZIPInputStream(new BufferedInputStream(Files.newInputStream(archive)))) {
            String longName = null;
            int skippedLinks = 0;
            int entries = 0;
            long total = 0;
            List<String[]> pendingSymlinks = new ArrayList<>();
            List<String[]> pendingHardlinks = new ArrayList<>();
            Map<String, String> pax = Map.of();
            byte[] header = new byte[512];
            while (true) {
                int read = in.readNBytes(header, 0, header.length);
                if (read == 0) break; // EOF ends the archive.
                if (read < header.length) throw new IOException("Truncated TAR header in " + archive);
                if (isZeroBlock(header)) {
                    // Two zero blocks end the archive; some writers emit only one before EOF.
                    if (in.readNBytes(header, 0, header.length) < header.length || isZeroBlock(header)) break;
                    throw new IOException("Malformed TAR archive: data after the end-of-archive marker");
                }
                if (++entries > MAX_ARCHIVE_ENTRIES) throw new IOException("TAR archive has too many entries");
                String name = cString(header, 0, 100);
                long mode = octal(header, 100, 8);
                long size = octal(header, 124, 12);
                char type = (char) (header[156] & 0xff);
                String linkName = cString(header, 157, 100);
                if (isUstar(header)) {
                    String prefix = cString(header, 345, 155);
                    if (!prefix.isEmpty()) name = prefix + "/" + name;
                }
                if (type == 0) type = '0';
                if (size < 0 || size > MAX_EXTRACT_BYTES) throw new IOException("TAR entry too large: " + name);
                long padded = (size + 511) / 512 * 512;

                if (type == 'L' || type == 'x' || type == 'g') {
                    if (size > MAX_METADATA_BYTES) throw new IOException("TAR metadata entry too large: " + name);
                    byte[] data = readData(in, size, name);
                    in.skipNBytes(padded - size);
                    if (type == 'L') {
                        longName = stripTrailingNuls(data);
                    } else if (type == 'x') {
                        pax = parsePax(data);
                    }
                    continue;
                }

                if (longName != null) {
                    name = longName;
                    longName = null;
                }
                name = pax.getOrDefault("path", name);
                linkName = pax.getOrDefault("linkpath", linkName);
                pax = Map.of();

                if (name.isEmpty() || name.indexOf('\0') >= 0) throw new IOException("Unsafe TAR entry");
                Path target;
                try {
                    if (Path.of(name).isAbsolute()) throw new IOException("Unsafe TAR entry: " + name);
                    target = root.resolve(name).normalize();
                } catch (java.nio.file.InvalidPathException e) {
                    throw new IOException("Unsafe TAR entry: " + name, e);
                }
                if (!target.startsWith(root)) throw new IOException("Unsafe TAR entry: " + name);

                switch (type) {
                    case '0' -> {
                        if (target.equals(root)) throw new IOException("Unsafe TAR entry: " + name);
                        if (size > MAX_EXTRACT_BYTES - total) throw new IOException("TAR expands beyond " + MAX_EXTRACT_BYTES + " bytes");
                        ensureParent(root, target);
                        rejectSymlinkTarget(target, "TAR entry " + name);
                        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(target))) {
                            copyExactly(in, out, size, name);
                        }
                        total += size;
                        applyMode(target, mode);
                        in.skipNBytes(padded - size);
                    }
                    case '5' -> {
                        if (!target.equals(root)) {
                            ensureParent(root, target);
                            rejectSymlinkTarget(target, "TAR directory " + name);
                            Files.createDirectories(target);
                        }
                        in.skipNBytes(padded);
                    }
                    case '2' -> {
                        // Symlinks are created after every regular entry so no later file can be written through
                        // an attacker-planted link, and each link target is fully resolved before creation.
                        if (linkName.indexOf('\0') >= 0) throw new IOException("Unsafe TAR symbolic link: " + name);
                        if (target.equals(root)) throw new IOException("Unsafe TAR symbolic link: " + name);
                        pendingSymlinks.add(new String[]{name, linkName});
                        in.skipNBytes(padded);
                    }
                    case '1' -> {
                        if (linkName.indexOf('\0') >= 0) throw new IOException("Unsafe TAR hard link: " + name);
                        if (target.equals(root)) throw new IOException("Unsafe TAR hard link: " + name);
                        pendingHardlinks.add(new String[]{name, linkName});
                        in.skipNBytes(padded);
                    }
                    default -> in.skipNBytes(padded);
                }
            }
            for (String[] hardlink : pendingHardlinks) {
                String name = hardlink[0];
                String linkName = hardlink[1];
                Path existing;
                try {
                    existing = root.resolve(linkName).normalize();
                } catch (java.nio.file.InvalidPathException e) {
                    throw new IOException("Unsafe TAR hard link: " + name, e);
                }
                if (!existing.startsWith(root) || !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) continue;
                Path real = existing.toRealPath();
                if (!real.startsWith(root)) throw new IOException("Unsafe TAR hard link: " + name + " -> " + linkName);
                if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) continue;
                Path target = root.resolve(name).normalize();
                ensureParent(root, target);
                rejectSymlinkTarget(target, "TAR hard link " + name);
                long length = Files.size(real);
                if (length > MAX_EXTRACT_BYTES - total) throw new IOException("TAR expands beyond " + MAX_EXTRACT_BYTES + " bytes");
                Files.copy(real, target, StandardCopyOption.REPLACE_EXISTING);
                total += length;
            }
            for (String[] symlink : pendingSymlinks) {
                String name = symlink[0];
                String linkName = symlink[1];
                Path link;
                try {
                    link = Path.of(linkName);
                } catch (java.nio.file.InvalidPathException e) {
                    throw new IOException("Unsafe TAR symbolic link: " + name, e);
                }
                if (link.isAbsolute()) throw new IOException("Unsafe TAR symbolic link: " + name + " -> " + linkName);
                Path target = root.resolve(name).normalize();
                if (!target.startsWith(root) || target.equals(root)) {
                    throw new IOException("Unsafe TAR symbolic link: " + name);
                }
                ensureParent(root, target);
                rejectSymlinkTarget(target, "TAR symbolic link " + name);
                if (!resolvesInsideRoot(root, target.getParent(), link)) {
                    throw new IOException("Unsafe TAR symbolic link: " + name + " -> " + linkName);
                }
                try {
                    Files.createSymbolicLink(target, link);
                } catch (UnsupportedOperationException | IOException | SecurityException e) {
                    skippedLinks++;
                }
            }
            if (skippedLinks > 0) {
                log.accept(skippedLinks + " sembolik bağlantı bu dosya sisteminde oluşturulamadı ve atlandı.");
            }
        }
    }

    /**
     * Ensures the target's parent exists and resolves (after following every symlink already in place) inside the
     * extraction root. Writing through an attacker-planted symlink chain can then never escape the directory.
     */
    private static void ensureParent(Path root, Path target) throws IOException {
        if (target.equals(root)) return;
        Path parent = target.getParent();
        if (parent == null) throw new IOException("Unsafe path: " + target);
        Path probe = parent;
        while (probe != null && !Files.exists(probe, LinkOption.NOFOLLOW_LINKS)) probe = probe.getParent();
        if (probe == null || !probe.toRealPath().startsWith(root)) {
            throw new IOException("Unsafe path outside extraction root: " + target);
        }
        Files.createDirectories(parent);
        if (!parent.toRealPath().startsWith(root)) {
            throw new IOException("Unsafe path outside extraction root: " + target);
        }
    }

    /**
     * Resolves a relative symlink target component by component, following every symlink already present on disk,
     * and checks that the final location stays inside root. This catches chains such as b -> ".", a -> "b/.."
     * whose lexical normalization looks harmless.
     */
    static boolean resolvesInsideRoot(Path root, Path base, Path relative) {
        Path current;
        try {
            current = base.toRealPath();
        } catch (IOException e) {
            current = base.normalize();
        }
        if (!current.startsWith(root)) return false;
        for (Path part : relative) {
            String name = part.toString();
            if (name.isEmpty() || name.equals(".")) continue;
            if (name.equals("..")) {
                current = current.getParent();
                if (current == null || !current.startsWith(root)) return false;
                continue;
            }
            current = current.resolve(name);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    current = current.toRealPath();
                } catch (IOException e) {
                    return false;
                }
                if (!current.startsWith(root)) return false;
            }
        }
        return current.startsWith(root);
    }

    private static void rejectSymlinkTarget(Path target, String what) throws IOException {
        if (Files.isSymbolicLink(target)) throw new IOException("Refusing to replace a symbolic link: " + what);
    }

    private static byte[] readData(InputStream in, long size, String name) throws IOException {
        if (size > Integer.MAX_VALUE) throw new IOException("TAR entry too large: " + name);
        byte[] data = in.readNBytes((int) size);
        if (data.length != size) throw new IOException("Truncated TAR entry: " + name);
        return data;
    }

    private static void copyExactly(InputStream in, OutputStream out, long size, String name) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long remaining = size;
        while (remaining > 0) {
            int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read < 0) throw new IOException("Truncated TAR entry: " + name);
            out.write(buffer, 0, read);
            remaining -= read;
        }
    }

    private static Map<String, String> parsePax(byte[] data) {
        Map<String, String> records = new LinkedHashMap<>();
        int offset = 0;
        while (offset < data.length) {
            int space = offset;
            while (space < data.length && data[space] != ' ') space++;
            if (space >= data.length) break;
            int length;
            try {
                length = Integer.parseInt(new String(data, offset, space - offset, StandardCharsets.US_ASCII));
            } catch (NumberFormatException e) {
                break;
            }
            if (length <= 0 || length > data.length - offset) break;
            int end = offset + length;
            if (data[end - 1] == '\n') end--;
            String record = new String(data, space + 1, end - (space + 1), StandardCharsets.UTF_8);
            int equals = record.indexOf('=');
            if (equals > 0) records.put(record.substring(0, equals), record.substring(equals + 1));
            offset += length;
        }
        return records;
    }

    private static String stripTrailingNuls(byte[] data) {
        int end = data.length;
        while (end > 0 && data[end - 1] == 0) end--;
        return new String(data, 0, end, StandardCharsets.UTF_8);
    }

    private static boolean isZeroBlock(byte[] block) {
        for (byte b : block) {
            if (b != 0) return false;
        }
        return true;
    }

    private static boolean isUstar(byte[] block) {
        return block[257] == 'u' && block[258] == 's' && block[259] == 't'
                && block[260] == 'a' && block[261] == 'r';
    }

    private static String cString(byte[] block, int offset, int length) {
        int end = offset;
        int limit = offset + length;
        while (end < limit && block[end] != 0) end++;
        return new String(block, offset, end - offset, StandardCharsets.UTF_8);
    }

    private static long octal(byte[] block, int offset, int length) {
        long value = 0;
        int limit = offset + length;
        int i = offset;
        while (i < limit && (block[i] == ' ' || block[i] == 0)) i++; // fields may be space/NUL padded on the left
        for (; i < limit; i++) {
            int digit = block[i] & 0xff;
            if (digit < '0' || digit > '7') break;
            value = value * 8 + (digit - '0');
        }
        return value;
    }

    private static void applyMode(Path file, long mode) {
        if ((mode & 0111) == 0) return;
        try {
            if (Files.getFileAttributeView(file, PosixFileAttributeView.class) != null) {
                Files.setPosixFilePermissions(file, posixPermissions(mode));
            }
        } catch (IOException | UnsupportedOperationException ignored) {
            // Non-POSIX file systems (such as Windows) simply do not carry executable bits.
        }
    }

    private static Set<PosixFilePermission> posixPermissions(long mode) {
        PosixFilePermission[] bits = {
                PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
                PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE,
                PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE
        };
        Set<PosixFilePermission> permissions = EnumSet.noneOf(PosixFilePermission.class);
        for (int i = 0; i < bits.length; i++) {
            if ((mode & (0400 >> i)) != 0) permissions.add(bits[i]);
        }
        return permissions;
    }

    private static String sha512(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-512");
            try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
                byte[] buffer = new byte[1024 * 1024];
                int read;
                while ((read = in.read(buffer)) >= 0) digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void atomicWrite(Path target, byte[] data) throws IOException {
        Files.createDirectories(target.toAbsolutePath().getParent());
        Path temp = Files.createTempFile(target.toAbsolutePath().getParent(), "write", ".tmp");
        try {
            Files.write(temp, data);
            move(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    record Platform(String id, String directory, String archive, String sha512, String javaPath) {
        String url() {
            return JBR_BASE_URL + archive;
        }
    }

    record Result(Path minecraftDir, Path gameDir, Path javaExecutable, String profileId) {
    }
}
