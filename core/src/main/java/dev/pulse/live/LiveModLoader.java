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
import java.util.zip.ZipFile;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.LanguageAdapter;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.ModContainerImpl;
import net.fabricmc.loader.impl.entrypoint.EntrypointStorage;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.loader.impl.lib.classtweaker.api.ClassTweaker;
import net.fabricmc.loader.impl.lib.classtweaker.api.ClassTweakerReader;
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
 * <li>check environment, dependencies, conflicts and startup-only cases, sort the batch so dependencies load first</li>
 * <li>put the jars on Knot's class path and register real {@link ModContainerImpl}s, so
 *     {@code FabricLoader.getModContainer(id)}, entrypoint lookups and mod resource packs all see them</li>
 * <li>apply class tweakers (access wideners) and mixins, rebuilding classes that are already loaded</li>
 * <li>open the registries, run preLaunch/main/client entrypoints, replay lifecycle events, close the registries</li>
 * </ol>
 * A batch that records any error is rolled back completely: no half-initialized mod stays registered, so a
 * reconnect retries the load instead of silently treating the broken mod as present.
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
                collect(inspect(jar), nestedCache, batch, errors, null, revive);
            } catch (IOException e) {
                errors.add(e.getMessage());
            }
        }

        // 2. environment, dependencies, conflicts, startup-only cases
        batch.values().removeIf(mod -> {
            if (!mod.metadata.loadsInEnvironment(env)) {
                progress.accept("Skipping " + mod + " (not for " + env + ")");
                return true;
            }
            return false;
        });
        for (LiveMod mod : batch.values()) validate(mod, batch, revive, env, errors);
        if (!errors.isEmpty()) {
            return new Report(List.of(), null, Map.of(), errors, elapsed(start));
        }
        List<LiveMod> ordered = sort(batch);
        LiveSession.Change revived = null;
        if (!revive.isEmpty()) {
            progress.accept("Switching on " + revive.size() + " mods loaded earlier");
            revived = LiveSession.reactivate(revive);
            if (!revived.ok()) {
                errors.addAll(revived.errors());
                return new Report(List.of(), null, Map.of(), errors, elapsed(start));
            }
        }
        if (ordered.isEmpty()) {
            // Only switched-on mods: their initializers already ran once, nothing must be replayed.
            EventReplay.clearLatest();
            long ms = elapsed(start);
            PulseLog.LOG.info("Switched on {} in {} ms, {} errors", revive, ms, errors.size());
            LiveMixins.Outcome outcome = new LiveMixins.Outcome(0, 0,
                    revived == null ? Set.of() : revived.redefined(), List.of());
            return new Report(new ArrayList<>(revive), outcome, Map.of(), errors, ms);
        }

        FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
        Map<String, ModContainerImpl> modMap = Reflect.get(loader, "modMap");
        List<ModContainerImpl> mods = Reflect.get(loader, "mods");
        Map<String, LanguageAdapter> adapters = Reflect.get(loader, "adapterMap");
        EntrypointStorage entrypoints = Reflect.get(loader, "entrypointStorage");

        LiveMixins.Outcome mixins = null;
        Map<String, List<net.minecraft.resources.Identifier>> registered = Map.of();
        try {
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
                try {
                    List<String> lines = Files.readAllLines(file);
                    try (BufferedReader reader = Files.newBufferedReader(file)) {
                        ClassTweakerReader.create(tweaker).read(reader, FabricLauncherBase.getLauncher().getMappingConfiguration().getRuntimeNamespace());
                    }
                    for (String t : tweaker.getTargets()) if (!before.contains(t)) tweakTargets.add(t.replace('/', '.'));
                    // A class that was already a target (of Fabric API's wideners, say) gets new entries too: rebuild every
                    // class the file names, not only classes that became targets just now.
                    for (String line : lines) {
                        String target = tweakerTarget(line);
                        if (target != null) tweakTargets.add(target);
                    }
                } catch (Exception e) {
                    errors.add(mod.id() + ": class tweaker failed: " + e.getMessage());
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
            if (!errors.isEmpty()) {
                rollback(ordered);
                return new Report(List.of(), null, Map.of(), errors, elapsed(start));
            }
            mixins = LiveMixins.apply(added, tweakTargets);
            errors.addAll(mixins.errors());
            progress.accept("Mixins: " + mixins.newMixins() + " in " + mixins.newConfigs() + " configs, rebuilt " + mixins.redefined().size() + " loaded classes");
            if (!errors.isEmpty()) {
                rollback(ordered);
                return new Report(List.of(), mixins, Map.of(), errors, elapsed(start));
            }

            // 5. entrypoints inside an open registry session
            if (lateRenderer) replaceIndigoRenderer();
            EventReplay replay = EventReplay.snapshot();
            LatePictureInPicture pip = LatePictureInPicture.open();
            try (LiveRegistries registries = LiveRegistries.open()) {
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
            } finally {
                pip.close();
            }
            for (LiveMod mod : ordered) errors.addAll(mod.errors);
            if (errors.isEmpty()) replay.replayNewListeners(errors);
            if (!errors.isEmpty()) {
                rollback(ordered);
                return new Report(List.of(), mixins, Map.of(), errors, elapsed(start));
            }
            for (LiveMod mod : ordered) {
                Map<String, List<net.minecraft.resources.Identifier>> own = new LinkedHashMap<>();
                registered.forEach((reg, ids) -> {
                    List<net.minecraft.resources.Identifier> mine = ids.stream().filter(i -> i.getNamespace().equals(mod.id())).toList();
                    if (!mine.isEmpty()) own.put(reg, mine);
                });
                mod.registered = own;
                LOADED.put(mod.id(), mod);
            }
            if (ordered.stream().anyMatch(mod -> mod.id().equals("ferritecore"))) {
                FerriteCoreCompat.initializeExistingStates();
            }
            if (env == EnvType.CLIENT && ordered.stream().anyMatch(mod -> mod.id().equals("sodium-extra"))) {
                SodiumExtraCompat.initializeExistingAnimations();
            }
        } catch (Throwable t) {
            String text = t.getMessage() == null ? t.getClass().getSimpleName() : t.getClass().getSimpleName() + ": " + t.getMessage();
            errors.add("live load failed: " + text);
            PulseLog.LOG.error("Live load failed", t);
            rollback(ordered);
            return new Report(List.of(), mixins, Map.of(), errors, elapsed(start));
        }
        long ms = elapsed(start);
        PulseLog.LOG.info("Live-loaded {} in {} ms: {} registry entries, {} classes rebuilt, {} errors",
                ordered, ms, registered.values().stream().mapToInt(List::size).sum(), mixins.redefined().size(), errors.size());
        errors.forEach(e -> PulseLog.LOG.warn("  {}", e));
        List<LiveMod> reported = new ArrayList<>(revive);
        reported.addAll(ordered);
        return new Report(reported, mixins, registered, errors, ms);
    }

    private static void rollback(List<LiveMod> ordered) {
        try {
            LiveSession.rollback(ordered);
        } catch (Throwable t) {
            PulseLog.LOG.error("Rollback of a failed live load failed", t);
        }
    }

    /** Parses one class-tweaker line and returns the target class name, or null for headers/comments. */
    static String tweakerTarget(String line) {
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return null;
        String[] parts = trimmed.split("\\s+");
        if (parts.length < 3) return null;
        String directive = parts[0];
        if (directive.equals("accessWidener") || directive.equals("classTweaker")) return null;
        // accessible/extendable/mutable [class|field|method] <className> ... -> parts[2]
        // inject-interface <className> <interface> and extend-enum <className> <constant> -> parts[1]
        if (directive.endsWith("inject-interface") || directive.endsWith("extend-enum")) {
            return parts[1].replace('/', '.');
        }
        return parts[2].replace('/', '.');
    }

    private static void validate(LiveMod mod, Map<String, LiveMod> batch, List<LiveMod> revive, EnvType env, List<String> errors) {
        for (String config : mod.metadata.getMixinConfigs(env)) {
            if (!jarHasEntry(mod.path, config)) errors.add(mod.id() + ": missing mixin config " + config);
        }
        String tweaker = mod.metadata.getClassTweaker();
        if (tweaker != null && !jarHasEntry(mod.path, tweaker)) errors.add(mod.id() + ": missing class tweaker " + tweaker);
        try {
            String why = StartupOnly.reason(mod, env);
            if (why != null) errors.add(mod.name() + " can only be loaded when Minecraft starts: " + why);
        } catch (Throwable t) {
            PulseLog.LOG.debug("Startup-only check of {} failed: {}", mod.id(), t.toString());
        }

        for (ModDependency dep : mod.metadata.getDependencies()) {
            if (dep.getKind() != ModDependency.Kind.DEPENDS) continue;
            Version version = availableVersion(dep.getModId(), mod.id(), batch, revive);
            if (version == null) {
                errors.add(mod.id() + " needs " + dep.getModId() + ", which is not available");
            } else if (!dep.matches(version)) {
                errors.add(mod.id() + " needs " + dep.getModId() + " " + dep.getVersionRequirements() + " but "
                        + version.getFriendlyString() + " is available");
            }
        }
        List<Available> others = availableMods(batch, revive);
        Set<String> modIds = new HashSet<>(mod.metadata.getProvides());
        modIds.add(mod.id());
        Version modVersion = mod.metadata.getVersion();
        for (ModDependency dep : mod.metadata.getDependencies()) {
            if (dep.getKind() != ModDependency.Kind.CONFLICTS && dep.getKind() != ModDependency.Kind.BREAKS) continue;
            for (Available other : others) {
                if (other.id.equals(mod.id()) || !other.ids.contains(dep.getModId())) continue;
                if (dep.matches(other.version)) {
                    addConflict(errors, mod.id(), dep.getKind(), other.id + " " + other.version.getFriendlyString());
                }
            }
        }
        // Conflicts/breaks declared by mods that are already present or coming back from the previous server count
        // too: Fabric Loader would refuse those combinations at startup as well.
        for (ModContainer container : FabricLoader.getInstance().getAllMods()) {
            checkDeclarations(container.getMetadata().getId(), container.getMetadata().getDependencies(), mod, modIds, modVersion, errors);
        }
        for (LiveMod revived : revive) {
            if (revived.id().equals(mod.id())) continue;
            checkDeclarations(revived.id(), revived.metadata.getDependencies(), mod, modIds, modVersion, errors);
        }
    }

    private static void checkDeclarations(String owner, Collection<ModDependency> dependencies, LiveMod newcomer,
                                          Set<String> newcomerIds, Version newcomerVersion, List<String> errors) {
        for (ModDependency dep : dependencies) {
            if (dep.getKind() != ModDependency.Kind.CONFLICTS && dep.getKind() != ModDependency.Kind.BREAKS) continue;
            if (!newcomerIds.contains(dep.getModId())) continue;
            if (dep.matches(newcomerVersion)) {
                addConflict(errors, owner, dep.getKind(), newcomer.id() + " " + newcomerVersion.getFriendlyString());
            }
        }
    }

    private static void addConflict(List<String> errors, String owner, ModDependency.Kind kind, String target) {
        String message = owner + (kind == ModDependency.Kind.BREAKS ? " breaks " : " conflicts with ") + target + ", which is present";
        if (!errors.contains(message)) errors.add(message);
    }

    private record Available(String id, Version version, Set<String> ids) {
    }

    private static List<Available> availableMods(Map<String, LiveMod> batch, List<LiveMod> revive) {
        List<Available> out = new ArrayList<>();
        for (ModContainer container : FabricLoader.getInstance().getAllMods()) {
            Set<String> ids = new HashSet<>(container.getMetadata().getProvides());
            ids.add(container.getMetadata().getId());
            out.add(new Available(container.getMetadata().getId(), container.getMetadata().getVersion(), ids));
        }
        for (LiveMod mod : batch.values()) {
            Set<String> ids = new HashSet<>(mod.metadata.getProvides());
            ids.add(mod.id());
            out.add(new Available(mod.id(), mod.metadata.getVersion(), ids));
        }
        for (LiveMod mod : revive) {
            Set<String> ids = new HashSet<>(mod.metadata.getProvides());
            ids.add(mod.id());
            out.add(new Available(mod.id(), mod.metadata.getVersion(), ids));
        }
        return out;
    }

    private static Version availableVersion(String id, String requester, Map<String, LiveMod> batch, List<LiveMod> revive) {
        for (ModContainer container : FabricLoader.getInstance().getAllMods()) {
            if (container.getMetadata().getId().equals(id) || container.getMetadata().getProvides().contains(id)) {
                return container.getMetadata().getVersion();
            }
        }
        for (LiveMod mod : batch.values()) {
            if (mod.id().equals(requester)) continue;
            if (mod.id().equals(id) || mod.metadata.getProvides().contains(id)) return mod.metadata.getVersion();
        }
        for (LiveMod mod : revive) {
            if (mod.id().equals(requester)) continue;
            if (mod.id().equals(id) || mod.metadata.getProvides().contains(id)) return mod.metadata.getVersion();
        }
        return null;
    }

    private static boolean jarHasEntry(Path jar, String name) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.getEntry(name) != null;
        } catch (IOException | RuntimeException e) {
            return false;
        }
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
            String parentId, List<LiveMod> revive) {
        if (parentId != null) mod.parentIds.add(parentId);
        LiveMod prior = LOADED.get(mod.id());
        if (prior != null && !prior.active) {
            // Loaded earlier in this game and switched off: the same file is switched back on, never loaded twice.
            if (prior.sha256.equals(mod.sha256)) {
                if (parentId != null) prior.parentIds.add(parentId);
                reviveTree(prior, revive);
            } else if (parentId == null) {
                errors.add(mod.id() + " " + mod.version() + " conflicts with " + prior.version() + " loaded earlier in this game (restart to switch)");
            }
            return;
        }
        if (prior != null && prior.sha256.equals(mod.sha256)) {
            // Already active. Bring any nested library that was left inactive back with it, and record the new parent
            // when this exact jar is shared by more than one mod.
            if (parentId != null) prior.parentIds.add(parentId);
            if (parentId == null) reviveInactiveChildren(prior, revive);
            return;
        }
        var existing = FabricLoader.getInstance().getModContainer(mod.id());
        if (existing.isPresent()) {
            LiveMod live = LOADED.get(mod.id());
            boolean same = live != null ? live.sha256.equals(mod.sha256)
                    : existing.get().getMetadata().getVersion().getFriendlyString().equals(mod.version());
            // Fabric normally selects one version of a nested library. An already present copy satisfies that
            // nested entry; only a conflicting top-level mod is an error. Dependencies are checked below.
            if (!same && parentId == null) {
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
                collect(inspect(target), nestedCache, batch, errors, mod.id(), revive);
            } catch (IOException e) {
                errors.add(mod.id() + ": nested jar " + nestedJar.getFile() + " failed: " + e.getMessage());
            }
        }
    }

    private static void reviveTree(LiveMod root, List<LiveMod> revive) {
        if (!root.active && !revive.contains(root)) revive.add(root);
        for (LiveMod child : LiveModLoader.loaded()) {
            if (child.parentIds.contains(root.id())) reviveTree(child, revive);
        }
    }

    private static void reviveInactiveChildren(LiveMod root, List<LiveMod> revive) {
        for (LiveMod child : LiveModLoader.loaded()) {
            if (child.parentIds.contains(root.id()) && !child.active) reviveTree(child, revive);
        }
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
            if (dep.getKind() != ModDependency.Kind.DEPENDS) continue;
            LiveMod d = batch.get(dep.getModId());
            if (d == null) {
                for (LiveMod candidate : batch.values()) {
                    if (candidate.metadata.getProvides().contains(dep.getModId())) {
                        d = candidate;
                        break;
                    }
                }
            }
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
