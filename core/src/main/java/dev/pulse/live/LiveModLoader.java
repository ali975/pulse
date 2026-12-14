package dev.pulse.live;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.impl.lib.classtweaker.api.ClassTweaker;
import net.fabricmc.loader.impl.lib.classtweaker.api.ClassTweakerReader;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.LanguageAdapter;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.ModContainerImpl;
import net.fabricmc.loader.impl.entrypoint.EntrypointStorage;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.loader.impl.metadata.EntrypointMetadata;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.metadata.ModMetadataParser;
import net.fabricmc.loader.impl.metadata.NestedJarEntry;
import net.fabricmc.loader.impl.metadata.VersionOverrides;
import org.spongepowered.asm.mixin.transformer.Config;

import dev.pulse.PulseLog;

/**
 * Loads Fabric mod jars into the running game.
 *
 * <p>Order of operations, mirroring what Fabric Loader does at startup:
 * <ol>
 * <li>parse fabric.mod.json with Fabric's own parser, including nested jars (jar-in-jar libraries)</li>
 * <li>check environment and dependencies, sort the batch so dependencies load first</li>
 * <li>put the jars on Knot's class path and register real {@link ModContainerImpl}s, so
 *     {@code FabricLoader.getModContainer(id)}, entrypoint lookups and mod resource packs all see them</li>
 * <li>apply class tweakers (access wideners) and mixins, rebuilding classes that are already loaded</li>
 * <li>open the registries, run preLaunch/main/client entrypoints, replay lifecycle events, close the registries</li>
 * </ol>
 * Client-side refresh (resources, key bindings, creative tabs) is done afterwards by the caller on the client.
 */
public final class LiveModLoader {
    private static final Map<String, LiveMod> LOADED = new LinkedHashMap<>();
    /** The mod whose initializer is running, so objects it registers (key mappings) can be attributed to it. */
    private static volatile LiveMod initializing;

    /** Records a client object (a key mapping) that the currently initializing live mod created. */
    public static void attribute(Object created) {
        LiveMod mod = initializing;
        if (mod != null) mod.contributions.add(created);
    }

    private LiveModLoader() {
    }

    public static Collection<LiveMod> loaded() {
        return LOADED.values();
    }

    public static LiveMod loadedById(String id) {
        return LOADED.get(id);
    }

    public record Report(List<LiveMod> mods, LiveMixins.Outcome mixins, Map<String, List<net.minecraft.resources.Identifier>> registered,
                         List<String> errors, long millis) {
        public boolean ok() {
            return errors.isEmpty();
        }
    }

    /** Reads a jar's metadata without loading it. */
    public static LiveMod inspect(Path jar) throws IOException {
        try (FileSystem fs = FileSystems.newFileSystem(jar)) {
            Path json = fs.getPath("fabric.mod.json");
            if (!Files.exists(json)) throw new IOException(jar.getFileName() + " is not a Fabric mod (no fabric.mod.json)");
            try (InputStream in = Files.newInputStream(json)) {
                LoaderModMetadata metadata = ModMetadataParser.parseMetadata(in, jar.toString(), List.of(), new VersionOverrides(),
                        FabricLoaderImpl.INSTANCE.getDependencyOverrides(), FabricLoader.getInstance().isDevelopmentEnvironment());
                return new LiveMod(jar, sha256(jar), metadata);
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("Invalid fabric.mod.json in " + jar.getFileName() + ": " + e.getMessage(), e);
            }
        }
    }

    /**
     * Loads a batch of jars. Must run on the game thread (client render thread, or server thread on a dedicated server).
     *
     * @param progress receives human readable progress lines
     */
    public static synchronized Report load(List<Path> jars, Path nestedCache, Consumer<String> progress) {
        long start = System.nanoTime();
        List<String> errors = new ArrayList<>();
        EnvType env = FabricLoader.getInstance().getEnvironmentType();

        // 1. metadata, including nested jars
        Map<String, LiveMod> batch = new LinkedHashMap<>();
        List<LiveMod> revive = new ArrayList<>();
        for (Path jar : jars) {
            try {
                collect(inspect(jar), nestedCache, batch, errors, false, revive);
            } catch (IOException e) {
                errors.add(e.getMessage());
            }
        }

        // 2. environment, conflicts, dependencies
        batch.values().removeIf(mod -> {
            if (!mod.metadata.loadsInEnvironment(env)) {
                progress.accept("Skipping " + mod + " (not for " + env + ")");
                return true;
            }
            return false;
        });
        for (LiveMod mod : batch.values()) {
            for (ModDependency dep : mod.metadata.getDependencies()) {
                if (dep.getKind() != ModDependency.Kind.DEPENDS) continue;
                String id = dep.getModId();
                var present = FabricLoader.getInstance().getModContainer(id);
                if (present.isPresent()) {
                    if (!dep.matches(present.get().getMetadata().getVersion())) {
                        errors.add(mod.id() + " needs " + id + " " + dep.getVersionRequirements() + " but "
                                + present.get().getMetadata().getVersion().getFriendlyString() + " is installed");
                    }
                } else if (!batch.containsKey(id) && !providedInBatch(batch, id) && revive.stream().noneMatch(r -> r.id().equals(id))) {
                    errors.add(mod.id() + " needs " + id + ", which is not available");
                }
            }
        }
        // Mods that need things a running game cannot get (new constants in an enum the game already loaded) are
        // refused before anything is touched: applying the rest of their mixins would crash the game later.
        if (env != null) {
            for (LiveMod mod : batch.values()) {
                String why = StartupOnly.reason(mod.path, mod.metadata.getMixinConfigs(env));
                if (why != null) errors.add(mod.name() + " can only be loaded when Minecraft starts: " + why);
            }
        }
        if (!errors.isEmpty()) {
            return new Report(List.of(), null, Map.of(), errors, elapsed(start));
        }
        List<LiveMod> ordered = sort(batch);
        if (!revive.isEmpty()) {
            progress.accept("Switching on " + revive.size() + " mods loaded earlier");
            errors.addAll(LiveSession.reactivate(revive).errors());
        }
        if (ordered.isEmpty()) {
            // Only switched-on mods: their initializers already ran once, nothing must be replayed.
            EventReplay.clearLatest();
            long ms = elapsed(start);
            PulseLog.LOG.info("Switched on {} in {} ms, {} errors", revive, ms, errors.size());
            return new Report(new ArrayList<>(revive), new LiveMixins.Outcome(0, 0, Set.of(), List.of()), Map.of(), errors, ms);
        }

        FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
        Map<String, ModContainerImpl> modMap = Reflect.get(loader, "modMap");
        List<ModContainerImpl> mods = Reflect.get(loader, "mods");
        Map<String, LanguageAdapter> adapters = Reflect.get(loader, "adapterMap");
        EntrypointStorage entrypoints = Reflect.get(loader, "entrypointStorage");

        // 3. class path + containers
        for (LiveMod mod : ordered) {
            progress.accept("Adding " + mod.name() + " " + mod.version());
            FabricLauncherBase.getLauncher().addToClassPath(mod.path);
            Object candidate = Reflect.callStatic(Reflect.type("net.fabricmc.loader.impl.discovery.ModCandidateImpl"), "createPlain",
                    new Class<?>[]{List.class, LoaderModMetadata.class, boolean.class, Collection.class},
                    List.of(mod.path), mod.metadata, false, List.of());
            mod.container = Reflect.construct(ModContainerImpl.class, new Class<?>[]{candidate.getClass()}, candidate);
            mods.add(mod.container);
            modMap.put(mod.id(), mod.container);
            for (String provided : mod.metadata.getProvides()) modMap.putIfAbsent(provided, mod.container);
        }

        // 4a. class tweakers (access wideners)
        Set<String> tweakTargets = new LinkedHashSet<>();
        ClassTweaker tweaker = loader.getClassTweaker();
        for (LiveMod mod : ordered) {
            String location = mod.metadata.getClassTweaker();
            if (location == null) continue;
            Set<String> before = new HashSet<>(tweaker.getTargets());
            Path file = mod.container.findPath(location).orElse(null);
            if (file == null) {
                errors.add(mod.id() + ": missing class tweaker " + location);
                continue;
            }
            try (BufferedReader reader = Files.newBufferedReader(file)) {
                ClassTweakerReader.create(tweaker).read(reader, FabricLauncherBase.getLauncher().getMappingConfiguration().getRuntimeNamespace());
            } catch (Exception e) {
                errors.add(mod.id() + ": class tweaker failed: " + e.getMessage());
            }
            for (String t : tweaker.getTargets()) if (!before.contains(t)) tweakTargets.add(t.replace('/', '.'));
            // A class that was already a target (of Fabric API's wideners, say) gets new entries too: rebuild every
            // class the file names, not only classes that became targets just now.
            try {
                for (String line : Files.readAllLines(file)) {
                    String[] parts = line.trim().split("\\s+");
                    if (parts.length >= 3 && !parts[0].startsWith("#") && !parts[0].equals("accessWidener") && !parts[0].equals("classTweaker")) {
                        tweakTargets.add(parts[2].replace('/', '.'));
                    }
                }
            } catch (IOException e) {
                errors.add(mod.id() + ": cannot list class tweaker targets: " + e.getMessage());
            }
        }

        // 4b. language adapters and entrypoint registration
        for (LiveMod mod : ordered) {
            for (Map.Entry<String, String> la : mod.metadata.getLanguageAdapterDefinitions().entrySet()) {
                if (adapters.containsKey(la.getKey())) continue;
                try {
                    adapters.put(la.getKey(), (LanguageAdapter) Class.forName(la.getValue(), true,
                            FabricLauncherBase.getLauncher().getTargetClassLoader()).getDeclaredConstructor().newInstance());
                } catch (ReflectiveOperationException e) {
                    errors.add(mod.id() + ": language adapter " + la.getKey() + " failed: " + e.getMessage());
                }
            }
            try {
                for (String key : mod.metadata.getEntrypointKeys()) {
                    for (EntrypointMetadata ep : mod.metadata.getEntrypoints(key)) {
                        entrypoints.add(mod.container, key, ep, adapters);
                    }
                }
            } catch (Exception e) {
                errors.add(mod.id() + ": entrypoint setup failed: " + e.getMessage());
            }
        }

        // 4c. mixins
        boolean lateRenderer = env == EnvType.CLIENT && prepareRenderer(ordered);
        progress.accept("Applying mixins");
        List<Config> added = new ArrayList<>();
        for (LiveMod mod : ordered) {
            Collection<String> configs = mod.metadata.getMixinConfigs(env);
            if (configs.isEmpty()) continue;
            mod.mixinConfigs.addAll(configs);
            int compat = Reflect.callStatic(Reflect.type("net.fabricmc.loader.impl.launch.FabricMixinBootstrap$MixinConfigDecorator"),
                    "getMixinCompat", new Class<?>[]{ModContainerImpl.class}, mod.container);
            try {
                List<Config> own = LiveMixins.register(mod.id(), compat, configs);
                mod.mixinHandles.addAll(own);
                added.addAll(own);
            } catch (Throwable t) {
                errors.add(mod.id() + ": mixin config failed: " + LiveMixins.describe(t));
            }
        }
        LiveMixins.Outcome mixins = LiveMixins.apply(added, tweakTargets);
        errors.addAll(mixins.errors());
        progress.accept("Mixins: " + mixins.newMixins() + " in " + mixins.newConfigs() + " configs, rebuilt " + mixins.redefined().size() + " loaded classes");

        // 5. entrypoints inside an open registry session
        if (lateRenderer) replaceIndigoRenderer();
        Map<String, List<net.minecraft.resources.Identifier>> registered;
        EventReplay replay = EventReplay.snapshot();
        try (LatePictureInPicture pip = LatePictureInPicture.open(); LiveRegistries registries = LiveRegistries.open()) {
            for (LiveMod mod : ordered) {
                progress.accept("Initializing " + mod.name());
                run(mod, "preLaunch", PreLaunchEntrypoint.class, PreLaunchEntrypoint::onPreLaunch);
                run(mod, "main", ModInitializer.class, ModInitializer::onInitialize);
                if (env == EnvType.CLIENT) {
                    run(mod, "client", ClientModInitializer.class, ClientModInitializer::onInitializeClient);
                } else {
                    run(mod, "server", DedicatedServerModInitializer.class, DedicatedServerModInitializer::onInitializeServer);
                }
            }
            registered = registries.added();
        }
        replay.replayNewListeners(errors);
        for (LiveMod mod : ordered) {
            errors.addAll(mod.errors);
            Map<String, List<net.minecraft.resources.Identifier>> own = new LinkedHashMap<>();
            registered.forEach((reg, ids) -> {
                List<net.minecraft.resources.Identifier> mine = ids.stream().filter(i -> i.getNamespace().equals(mod.id())).toList();
                if (!mine.isEmpty()) own.put(reg, mine);
            });
            mod.registered = own;
            LOADED.put(mod.id(), mod);
        }
        long ms = elapsed(start);
        PulseLog.LOG.info("Live-loaded {} in {} ms: {} registry entries, {} classes rebuilt, {} errors",
                ordered, ms, registered.values().stream().mapToInt(List::size).sum(), mixins.redefined().size(), errors.size());
        errors.forEach(e -> PulseLog.LOG.warn("  {}", e));
        List<LiveMod> reported = new ArrayList<>(revive);
        reported.addAll(ordered);
        return new Report(reported, mixins, registered, errors, ms);
    }

    /** Replays Fabric's renderer-selection decision now that a late rendering plugin is present. */
    private static boolean prepareRenderer(List<LiveMod> ordered) {
        boolean present = ordered.stream().anyMatch(mod -> mod.metadata.containsCustomValue("fabric-renderer-api-v1:contains_renderer"));
        if (!present || FabricLoader.getInstance().getModContainer("fabric-renderer-indigo").isEmpty()) return false;
        Class<?> plugin = Reflect.type("net.fabricmc.fabric.impl.client.indigo.IndigoMixinConfigPlugin");
        Reflect.setStatic(plugin, "indigoApplicable", false);
        Reflect.setStatic(plugin, "needsLoad", false);
        PulseLog.LOG.info("Late rendering plugin detected; Indigo will not be reapplied during class rebuilds");
        return true;
    }

    private static void replaceIndigoRenderer() {
        Class<?> manager = Reflect.type("net.fabricmc.fabric.impl.client.renderer.RendererManager");
        Object active = Reflect.getStatic(manager, "activeRenderer");
        if (active == null) return;
        if (active.getClass().getName().equals("net.fabricmc.fabric.impl.client.indigo.renderer.IndigoRenderer")) {
            Reflect.setStatic(manager, "activeRenderer", null);
            PulseLog.LOG.info("Released Indigo's renderer registration for the late rendering plugin");
        } else {
            PulseLog.LOG.warn("Another renderer is already active: {}", active.getClass().getName());
        }
    }

    private static <T> void run(LiveMod mod, String key, Class<T> type, Consumer<T> action) {
        for (EntrypointContainer<T> c : FabricLoader.getInstance().getEntrypointContainers(key, type)) {
            if (c.getProvider() != mod.container) continue;
            LivePump.tick();
            initializing = mod;
            try {
                action.accept(c.getEntrypoint());
                mod.entrypoints++;
            } catch (Throwable t) {
                mod.errors.add(mod.id() + ": " + key + " entrypoint " + c.getDefinition() + " failed: " + LiveMixins.describe(t));
                PulseLog.LOG.error("Entrypoint {} of {} failed", key, mod.id(), t);
            } finally {
                initializing = null;
            }
        }
    }

    private static void collect(LiveMod mod, Path nestedCache, Map<String, LiveMod> batch, List<String> errors,
            boolean nested, List<LiveMod> revive) {
        LiveMod prior = LOADED.get(mod.id());
        if (prior != null && !prior.active) {
            // Loaded earlier in this game and switched off: the same file is switched back on, never loaded twice.
            if (prior.sha256.equals(mod.sha256)) {
                if (!revive.contains(prior)) revive.add(prior);
            } else if (!nested) {
                errors.add(mod.id() + " " + mod.version() + " conflicts with " + prior.version() + " loaded earlier in this game (restart to switch)");
            }
            return;
        }
        var existing = FabricLoader.getInstance().getModContainer(mod.id());
        if (existing.isPresent()) {
            LiveMod live = LOADED.get(mod.id());
            boolean same = live != null ? live.sha256.equals(mod.sha256)
                    : existing.get().getMetadata().getVersion().getFriendlyString().equals(mod.version());
            // Fabric normally selects one version of a nested library. An already present copy satisfies that
            // nested entry; only a conflicting top-level mod is an error. Dependencies are checked below.
            if (!same && !nested) {
                errors.add(mod.id() + " " + mod.version() + " conflicts with installed "
                        + existing.get().getMetadata().getVersion().getFriendlyString());
            }
            return;
        }
        if (batch.containsKey(mod.id())) return;
        batch.put(mod.id(), mod);
        for (NestedJarEntry nestedJar : mod.metadata.getJars()) {
            try (FileSystem fs = FileSystems.newFileSystem(mod.path)) {
                Path inner = fs.getPath(nestedJar.getFile());
                Files.createDirectories(nestedCache);
                Path tmp = Files.createTempFile(nestedCache, "nested", ".jar");
                Files.copy(inner, tmp, StandardCopyOption.REPLACE_EXISTING);
                Path target = nestedCache.resolve(sha256(tmp) + ".jar");
                if (Files.exists(target)) Files.delete(tmp);
                else Files.move(tmp, target);
                collect(inspect(target), nestedCache, batch, errors, true, revive);
            } catch (IOException e) {
                errors.add(mod.id() + ": nested jar " + nestedJar.getFile() + " failed: " + e.getMessage());
            }
        }
    }

    private static boolean providedInBatch(Map<String, LiveMod> batch, String id) {
        for (LiveMod m : batch.values()) if (m.metadata.getProvides().contains(id)) return true;
        return false;
    }

    private static List<LiveMod> sort(Map<String, LiveMod> batch) {
        List<LiveMod> out = new ArrayList<>();
        Set<String> done = new HashSet<>();
        Set<String> visiting = new HashSet<>();
        for (LiveMod mod : batch.values()) visit(mod, batch, done, visiting, out);
        return out;
    }

    private static void visit(LiveMod mod, Map<String, LiveMod> batch, Set<String> done, Set<String> visiting, List<LiveMod> out) {
        if (done.contains(mod.id()) || !visiting.add(mod.id())) return;
        for (ModDependency dep : mod.metadata.getDependencies()) {
            if (dep.getKind() != ModDependency.Kind.DEPENDS && dep.getKind() != ModDependency.Kind.RECOMMENDS) continue;
            LiveMod d = batch.get(dep.getModId());
            if (d != null) visit(d, batch, done, visiting, out);
        }
        visiting.remove(mod.id());
        done.add(mod.id());
        out.add(mod);
    }

    public static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) md.update(buf, 0, n);
            return HexFormat.of().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
