package dev.pulse.live;

import java.lang.instrument.ClassDefinition;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.fabricmc.loader.impl.launch.FabricLauncher;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.FabricUtil;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.Config;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

import dev.pulse.PulseLog;

/**
 * Applies the mixins of a mod that arrives after the game has started.
 *
 * <p>Mixin normally only accepts configurations before the first class is transformed, and it refuses targets
 * that are already loaded. Pulse works around both: it forces the processor to select the new configurations,
 * and for every target class that is already in memory it rebuilds the class from its original bytes with
 * every mixin (old and new) applied, then swaps the class in place through enhanced class redefinition.
 */
public final class LiveMixins {
    /** Pre-mixin bytes of every class Pulse has redefined, so the original can be restored. */
    private static final Map<String, byte[]> ORIGINALS = new HashMap<>();
    /** Configs Pulse registered that are currently enabled in Mixin's processor. */
    private static final Set<Config> ACTIVE = new HashSet<>();

    private LiveMixins() {
    }

    public record Outcome(int newConfigs, int newMixins, Set<String> redefined, List<String> errors) {
    }

    /** Registers the configs, prepares them and returns the configs that were added. */
    public static List<Config> register(String modId, int compatibility, Collection<String> configNames) {
        Set<Config> before = new HashSet<>(Mixins.getConfigs());
        for (String name : configNames) {
            Mixins.addConfiguration(name);
        }
        List<Config> added = new ArrayList<>();
        for (Config handle : Mixins.getConfigs()) {
            if (before.contains(handle)) continue;
            IMixinConfig config = handle.getConfig();
            config.decorate(FabricUtil.KEY_MOD_ID, modId);
            config.decorate(FabricUtil.KEY_COMPATIBILITY, compatibility);
            added.add(handle);
        }
        for (String name : configNames) {
            boolean present = Mixins.getConfigs().stream().anyMatch(handle -> {
                String configured = handle.getName();
                return configured != null && (configured.equals(name) || configured.endsWith("/" + name));
            });
            if (!present) {
                forget(added);
                throw new IllegalStateException("mixin config was not accepted (missing or unreadable): " + name);
            }
        }
        return added;
    }

    /**
     * Selects all pending configs and re-transforms already loaded targets.
     *
     * @param added        configs returned by {@link #register}
     * @param extraTargets classes that must be rebuilt for other reasons (new class tweaker entries)
     */
    public static Outcome apply(List<Config> added, Set<String> extraTargets) {
        List<String> errors = new ArrayList<>();
        IMixinTransformer transformer = transformer();
        Object processor = Reflect.get(transformer, "processor");
        Field requiredField = Reflect.field(Reflect.type("org.spongepowered.asm.mixin.transformer.MixinConfig"), "required");

        Set<String> targets = new LinkedHashSet<>(extraTargets);
        int mixinCount = 0;

        // Lock order matters: MixinTransformer.transformClass (which background game threads use while loading
        // classes) locks the transformer first and the processor second. Taking the processor lock alone here
        // deadlocks as soon as a mod's config plugin starts a worker thread that loads a class: the worker holds
        // the transformer and waits for the processor while this thread, holding the processor, needs the
        // transformer to load the next plugin class. Always take the transformer lock first.
        synchronized (transformer) {
            synchronized (processor) {
                Map<Object, Boolean> required = new HashMap<>();
                try {
                    // A target that is already loaded makes a "required" config throw during prepare. Pulse handles those
                    // targets itself, so prepare with required=false and restore the flag before applying.
                    for (Config handle : added) {
                        Object config = handle.getConfig();
                        required.put(config, requiredField.getBoolean(config));
                        requiredField.setBoolean(config, false);
                    }
                    Reflect.call(processor, "select", new Class<?>[]{MixinEnvironment.class}, MixinEnvironment.getCurrentEnvironment());
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                } finally {
                    required.forEach((config, value) -> {
                        try {
                            requiredField.setBoolean(config, value);
                        } catch (IllegalAccessException e) {
                            throw new IllegalStateException(e);
                        }
                    });
                }
                clearErrorState(processor, errors, "prepare");
                if (!added.isEmpty()) {
                    PulseLog.LOG.info("Mixin may report targets 'loaded too early' above; that is expected, Pulse rebuilds those classes now");
                }

                for (Config handle : added) {
                    checkPrepared(handle);
                    IMixinConfig config = handle.getConfig();
                    Set<String> configTargets = config.getTargets();
                    targets.addAll(configTargets);
                    mixinCount += Reflect.<Integer>call(config, "getMixinCount", new Class<?>[0]);
                }
                ACTIVE.addAll(added);
            }
        }

        Map<String, List<IMixinInfo>> guardSources = mixinSources(ACTIVE, targets);
        Map<String, List<IMixinInfo>> changeSources = mixinSources(added, targets);
        Set<String> redefined = retransform(targets, transformer, processor, guardSources, changeSources, errors, true, true);
        return new Outcome(added.size(), mixinCount, redefined, errors);
    }

    /**
     * Mixin drops invalid mixins quietly while a non-required config is being prepared. Compare the declared count
     * with the number that survived preparation so the drop is visible in the log. This is only a warning: optional
     * compatibility mixins whose target class is absent (JEI's Amecs hook, for example) are legitimately dropped.
     */
    private static void checkPrepared(Config handle) {
        Object config = handle.getConfig();
        try {
            if (((IMixinConfig) config).getPlugin() != null) return; // plugins can legitimately filter mixins
            int expected = sizeOf(Reflect.get(config, "mixinClasses"));
            String side = String.valueOf(MixinEnvironment.getCurrentEnvironment().getSide());
            if (side.equals("CLIENT")) expected += sizeOf(Reflect.get(config, "mixinClassesClient"));
            else if (side.equals("SERVER")) expected += sizeOf(Reflect.get(config, "mixinClassesServer"));
            int actual = sizeOf(Reflect.get(config, "mixins"));
            if (actual < expected) {
                PulseLog.LOG.warn("{}: {} of {} declared mixins were not prepared (optional targets or invalid injectors; see log)",
                        handle.getName(), expected - actual, expected);
            }
        } catch (Throwable t) {
            PulseLog.LOG.debug("Cannot check prepared mixins of {}: {}", handle.getName(), t.toString());
        }
    }

    private static int sizeOf(Object list) {
        return list instanceof Collection<?> collection ? collection.size() : 0;
    }

    /**
     * Takes configs out of (enable=false) or puts them back into (enable=true) Mixin's processor, then rebuilds
     * every loaded target so the classes match the new set of active mixins.
     */
    @SuppressWarnings("unchecked")
    public static Outcome toggle(List<Config> handles, boolean enable) {
        return toggle(handles, enable, false);
    }

    /**
     * @param force ignore the structural "stay on" guard; used when rolling back a failed first load so the
     *              batch's mixins are taken out again
     */
    @SuppressWarnings("unchecked")
    public static Outcome toggle(List<Config> handles, boolean enable, boolean force) {
        List<String> errors = new ArrayList<>();
        IMixinTransformer transformer = transformer();
        Object processor = Reflect.get(transformer, "processor");
        Set<String> targets = new LinkedHashSet<>();
        int mixinCount = 0;
        List<Config> changed = new ArrayList<>();
        synchronized (transformer) {
            synchronized (processor) {
                List<Object> configs = (List<Object>) Reflect.get(processor, "configs");
                for (Config handle : handles) {
                    Object config = handle.getConfig();
                    if (enable) {
                        if (!REMOVED.remove(handle)) continue; // was kept in place, nothing to put back
                        if (!configs.contains(config)) configs.add(config);
                        ACTIVE.add(handle);
                    } else {
                        if (REMOVED.contains(handle)) continue;
                        String reason = force ? null : structural(handle);
                        if (reason != null) {
                            PulseLog.LOG.info("Keeping {} applied while its mod is off: {}", handle.getName(), reason);
                            continue;
                        }
                        configs.remove(config);
                        REMOVED.add(handle);
                        ACTIVE.remove(handle);
                    }
                    changed.add(handle);
                    // getTargets() is wider than this config's own mixins; rebuild only classes it really mixes into.
                    for (String target : handle.getConfig().getTargets()) {
                        List<IMixinInfo> own = Reflect.call(config, "getMixinsFor", new Class<?>[]{String.class}, target);
                        if (own != null && !own.isEmpty()) targets.add(target);
                    }
                    mixinCount += Reflect.<Integer>call(config, "getMixinCount", new Class<?>[0]);
                }
            }
        }
        // Guards must consider every mixin that is still active on a rebuilt class (otherwise rebuilding for
        // another mod drops earlier guard code), but field/constructor catch-up belongs only to the configs whose
        // mixins were newly applied: other active mods already initialized the objects they care about.
        Map<String, List<IMixinInfo>> guardSources = mixinSources(ACTIVE, targets);
        Map<String, List<IMixinInfo>> changeSources = enable ? mixinSources(changed, targets) : Map.of();
        Set<String> redefined = retransform(targets, transformer, processor, guardSources, changeSources, errors, enable, false);
        return new Outcome(changed.size(), mixinCount, redefined, errors);
    }

    /** Configs taken out of the processor by {@link #toggle}. */
    private static final Set<Config> REMOVED = new HashSet<>();

    /** Null if every config can be taken out of the loaded classes, otherwise the first reason why not. */
    public static String keptReason(List<Config> handles) {
        for (Config handle : handles) {
            String reason = structural(handle);
            if (reason != null) return handle.getName() + ": " + reason;
        }
        return null;
    }

    private static String structural(Config handle) {
        FabricLauncher launcher = FabricLauncherBase.getLauncher();
        ClassLoader knot = launcher.getTargetClassLoader();
        Set<String> targets = handle.getConfig().getTargets();
        Object config = handle.getConfig();
        for (Class<?> c : Instr.get().getAllLoadedClasses()) {
            if (c.getClassLoader() != knot || !targets.contains(c.getName())) continue;
            try {
                List<IMixinInfo> infos = Reflect.call(config, "getMixinsFor", new Class<?>[]{String.class}, c.getName());
                if (infos == null || infos.isEmpty()) continue;
                boolean tracked = CURRENT.containsKey(c.getName());
                if (!KEEP_STRUCTURAL) {
                    // keepShape only has an earlier shape for classes Pulse itself redefined. A target Mixin
                    // transformed lazily on load has none, so leave the mod on rather than risk a shrinking redefinition.
                    if (!tracked) return c.getName() + " loaded after its mixins were applied";
                    continue; // tracked classes without added members can be rebuilt through keepShape()
                }
                if (c.isEnum()) return c.getName() + " is an enum";
                byte[] original = launcher.getClassByteArray(c.getName(), true);
                if (original == null) return c.getName() + ": original bytes unavailable";
                Set<String> originalFields = new HashSet<>();
                new ClassReader(original).accept(new org.objectweb.asm.ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public org.objectweb.asm.FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                        originalFields.add(name);
                        return null;
                    }
                }, ClassReader.SKIP_CODE);
                Set<String> present = new HashSet<>();
                for (Field f : c.getDeclaredFields()) present.add(f.getName());
                // Only fields this config's own mixins add (fields declared in the mixin class that are not @Shadow).
                for (IMixinInfo info : infos) {
                    for (FieldNode field : info.getClassNode(0).fields) {
                        boolean shadow = field.visibleAnnotations != null && field.visibleAnnotations.stream()
                                .anyMatch(a -> a.desc.endsWith("/Shadow;"));
                        if (field.invisibleAnnotations != null && field.invisibleAnnotations.stream().anyMatch(a -> a.desc.endsWith("/Shadow;"))) shadow = true;
                        if (shadow || originalFields.contains(field.name)) continue;
                        if (present.contains(field.name)) return c.getName() + " has field " + field.name + " added by " + info.getName();
                        // Mixin can rename a unique field on conflict; any unknown added field then counts.
                        for (String name : present) {
                            if (!originalFields.contains(name) && name.contains(field.name)) {
                                return c.getName() + " has field " + name + " added by " + info.getName();
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                return c.getName() + ": cannot inspect (" + describe(t) + ")";
            }
        }
        return null;
    }

    private static Map<String, List<IMixinInfo>> mixinSources(Collection<Config> configs, Set<String> targets) {
        Map<String, List<IMixinInfo>> sources = new HashMap<>();
        for (Config handle : configs) {
            Object config = handle.getConfig();
            for (String target : targets) {
                List<IMixinInfo> infos = Reflect.call(config, "getMixinsFor", new Class<?>[]{String.class}, target);
                if (infos != null && !infos.isEmpty()) sources.computeIfAbsent(target, k -> new ArrayList<>()).addAll(infos);
            }
        }
        return sources;
    }

    /** Rebuilds the given classes if they are loaded. Classes that are not loaded yet pick the changes up on load. */
    public static Set<String> retransform(Set<String> targets, IMixinTransformer transformer, Object processor,
            Map<String, List<IMixinInfo>> guardSources, Map<String, List<IMixinInfo>> changeSources,
            List<String> errors, boolean catchUp, boolean firstLoad) {
        Set<String> redefined = new LinkedHashSet<>();
        if (targets.isEmpty()) return redefined;
        FabricLauncher launcher = FabricLauncherBase.getLauncher();
        ClassLoader knot = launcher.getTargetClassLoader();

        Map<String, Class<?>> loaded = new HashMap<>();
        for (Class<?> c : Instr.get().getAllLoadedClasses()) {
            if (c.getClassLoader() == knot && targets.contains(c.getName())) loaded.put(c.getName(), c);
        }

        List<ClassDefinition> definitions = new ArrayList<>();
        Map<String, Set<String>> fieldsBefore = new HashMap<>();
        for (Map.Entry<String, Class<?>> e : loaded.entrySet()) {
            String name = e.getKey();
            LivePump.tick();
            try {
                byte[] original = launcher.getClassByteArray(name, true);
                if (original == null) {
                    errors.add(name + ": original bytes not found");
                    continue;
                }
                byte[] rebuilt = transformer.transformClassBytes(name, name, original);
                rebuilt = LateMixinCompat.addInstanceGuards(name, original, rebuilt, guardSources.getOrDefault(name, List.of()));
                rebuilt = keepAccess(e.getValue(), rebuilt);
                rebuilt = keepShape(name, rebuilt, e.getValue());
                rebuilt = relaxRecordStatics(e.getValue(), rebuilt);
                if (e.getValue().isEnum() && changesFields(e.getValue(), rebuilt)) {
                    // Redefining an enum with a new field layout corrupts its constants (seen: Direction.NORTH.name()
                    // became "north", which broke every switch over Direction). Leave such enums as they are; the
                    // mixin stays unapplied until restart (expected for Sodium/Lithium's Direction mixins).
                    PulseLog.LOG.warn("Not rebuilding enum {}: its mixins would add fields to a loaded enum; those mixins stay unapplied until restart", name);
                    continue;
                }
                ORIGINALS.putIfAbsent(name, original);
                fieldsBefore.put(name, LateMixinCompat.declaredFields(e.getValue()));
                definitions.add(new ClassDefinition(e.getValue(), rebuilt));
            } catch (Throwable t) {
                errors.add(name + ": " + describe(t));
                PulseLog.LOG.error("Rebuilding {} failed", name, t);
                clearErrorState(processor, errors, name);
            }
        }

        // One batch first: every redefinition is a VM-wide safepoint that throws away compiled code, so a batch
        // of 200 classes is far faster and far gentler on the VM than 200 single redefinitions. If the batch is
        // rejected, fall back to one by one so a single bad class cannot block the rest.
        List<ClassDefinition> done = new ArrayList<>();
        LivePump.tick();
        try {
            Instr.redefine(definitions);
            done.addAll(definitions);
            for (ClassDefinition d : definitions) CURRENT.put(d.getDefinitionClass().getName(), d.getDefinitionClassFile());
        } catch (Throwable batch) {
            PulseLog.LOG.warn("Batch redefinition of {} classes failed ({}); retrying one by one", definitions.size(), describe(batch));
            for (ClassDefinition definition : definitions) {
                LivePump.tick();
                try {
                    Instr.redefine(List.of(definition));
                    done.add(definition);
                    CURRENT.put(definition.getDefinitionClass().getName(), definition.getDefinitionClassFile());
                } catch (Throwable t) {
                    errors.add(definition.getDefinitionClass().getName() + ": redefinition failed: " + describe(t));
                    PulseLog.LOG.error("Redefining {} failed", definition.getDefinitionClass().getName(), t);
                }
            }
        }
        LivePump.tick();
        // Late static fields: an initializer can read another rebuilt class's late static field, so the order
        // matters and is not known. Retry the failures in further passes while each pass makes progress.
        List<ClassDefinition> pending = new ArrayList<>(done);
        Map<ClassDefinition, List<String>> failures = new HashMap<>();
        for (int pass = 0; pass < 10 && !pending.isEmpty(); pass++) {
            List<ClassDefinition> failed = new ArrayList<>();
            failures.clear();
            for (ClassDefinition definition : pending) {
                String name = definition.getDefinitionClass().getName();
                List<String> own = new ArrayList<>();
                LateMixinCompat.initializeStaticFields(definition.getDefinitionClass(), fieldsBefore.getOrDefault(name, Set.of()),
                        changeSources.getOrDefault(name, List.of()), own);
                if (!own.isEmpty()) {
                    failed.add(definition);
                    failures.put(definition, own);
                }
            }
            if (failed.size() == pending.size()) break; // no progress: report what is left
            pending = failed;
        }
        failures.values().forEach(errors::addAll);
        if (firstLoad) {
            // @Inject(method = "<clinit>") handlers ran (for startup classes) before the mixin was applied; the JVM
            // never reruns <clinit> on redefinition, so replay those handlers once on the newly mixed-in targets.
            for (ClassDefinition definition : done) {
                String name = definition.getDefinitionClass().getName();
                List<IMixinInfo> own = changeSources.getOrDefault(name, List.of());
                if (!own.isEmpty()) LateMixinCompat.replayStaticInitializers(definition.getDefinitionClass(), own);
            }
        }
        if (catchUp) {
            LivePool pool = null;
            for (ClassDefinition definition : done) {
                String name = definition.getDefinitionClass().getName();
                Class<?> clazz = definition.getDefinitionClass();
                Set<String> before = fieldsBefore.getOrDefault(name, Set.of());
                List<IMixinInfo> own = changeSources.getOrDefault(name, List.of());
                List<Field> added = LateMixinCompat.addedInstanceFields(clazz, before);
                List<Field> watch;
                if (firstLoad) {
                    watch = added;
                    if (watch.isEmpty() && !LateMixinCompat.hasConstructorInjections(own)) continue;
                } else {
                    // Reactivation with kept-shape fields: those fields are already declared, but objects
                    // constructed while the mod was off still hold defaults and need catch-up.
                    watch = LateMixinCompat.mixinInstanceFields(clazz, own);
                    if (watch.isEmpty() && added.isEmpty()) continue;
                    if (watch.isEmpty()) watch = added;
                }
                if (pool == null) pool = LivePool.collect(); // walked once, only when catch-up is needed
                LateMixinCompat.initializeInstanceFields(clazz, watch, own, pool, firstLoad);
            }
        }
        for (ClassDefinition definition : done) redefined.add(definition.getDefinitionClass().getName());
        return redefined;
    }

    /**
     * Never narrows access: code that already linked against a public/protected member of the running class
     * (an access widener applied when the class first loaded, or another mod's mixin) must keep working after a rebuild.
     */
    private static byte[] keepAccess(Class<?> loaded, byte[] rebuilt) {
        Map<String, Integer> current = new HashMap<>();
        for (var m : loaded.getDeclaredMethods()) current.put(m.getName() + Type.getMethodDescriptor(m), m.getModifiers());
        for (var c : loaded.getDeclaredConstructors()) current.put("<init>" + Type.getConstructorDescriptor(c), c.getModifiers());
        for (var f : loaded.getDeclaredFields()) current.put("F" + f.getName(), f.getModifiers());
        ClassReader reader = new ClassReader(rebuilt);
        ClassNode node = new ClassNode();
        reader.accept(node, 0);
        boolean[] changed = {false};
        java.util.function.BiFunction<Integer, Integer, Integer> widen = (access, live) -> {
            int liveRank = rank(live), newRank = rank(access);
            if (liveRank <= newRank) return access;
            changed[0] = true;
            int cleared = access & ~(Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED | Opcodes.ACC_PRIVATE);
            return cleared | (liveRank == 3 ? Opcodes.ACC_PUBLIC : liveRank == 2 ? Opcodes.ACC_PROTECTED : 0);
        };
        for (var m : node.methods) {
            Integer live = current.get(m.name + m.desc);
            if (live != null) m.access = widen.apply(m.access, live);
        }
        for (var f : node.fields) {
            Integer live = current.get("F" + f.name);
            if (live != null) f.access = widen.apply(f.access, live);
        }
        if (!changed[0]) return rebuilt;
        ClassWriter writer = new ClassWriter(reader, 0);
        node.accept(writer);
        PulseLog.LOG.info("Kept the running access level of members in {}", loaded.getName());
        return writer.toByteArray();
    }

    /**
     * Default: keep a mod on until restart when its mixins added members to loaded classes (the long-tested
     * behaviour). -Dpulse.keepStructuralMixins=false opts into keepShape(), which preserves the member shape and
     * switches such mods off; classes loaded lazily after the mixins arrived still keep their mod on.
     */
    private static final boolean KEEP_STRUCTURAL = Boolean.parseBoolean(System.getProperty("pulse.keepStructuralMixins", "true"));

    /** The bytes Pulse last gave each class it redefined. */
    private static final Map<String, byte[]> CURRENT = new HashMap<>();

    /**
     * A running class never loses members: fields, methods and interfaces that the previous version had (added by
     * mixins of a mod that is now being switched off) are carried over unchanged. Only the behaviour the mixins
     * injected into existing methods goes away. Removing members from a class with live objects and compiled code
     * crashed the VM in testing; keeping the shape makes the change an ordinary method-body redefinition.
     */
    static byte[] keepShape(String name, byte[] rebuilt, Class<?> loaded) {
        byte[] previous = CURRENT.get(name);
        if (previous == null) {
            // First time this class is rebuilt: there is no earlier Pulse shape to carry over. A class that
            // Mixin transformed lazily on load has no snapshot either; field-adding mods are kept on by
            // structural()/keptReason() before switch-off instead of relying on redefinition to shrink them.
            return rebuilt;
        }
        ClassNode before = new ClassNode();
        new ClassReader(previous).accept(before, 0);
        ClassReader reader = new ClassReader(rebuilt);
        ClassNode after = new ClassNode();
        reader.accept(after, 0);
        int kept = 0;
        Set<String> fields = new HashSet<>();
        for (var f : after.fields) fields.add(f.name + f.desc);
        for (var f : before.fields) {
            if (fields.add(f.name + f.desc)) {
                // No initial value: a kept static keeps its current value through the redefinition.
                after.fields.add(new FieldNode(f.access, f.name, f.desc, f.signature, null));
                kept++;
            }
        }
        Set<String> methods = new HashSet<>();
        for (var m : after.methods) methods.add(m.name + m.desc);
        for (var m : before.methods) {
            if (!m.name.equals("<clinit>") && methods.add(m.name + m.desc)) {
                after.methods.add(m);
                kept++;
            }
        }
        for (String i : before.interfaces) {
            if (!after.interfaces.contains(i)) {
                after.interfaces.add(i);
                kept++;
            }
        }
        if (kept == 0) return rebuilt;
        ClassWriter writer = new ClassWriter(0);
        after.accept(writer);
        PulseLog.LOG.debug("Kept {} member(s) of {} that its switched-off mixins had added", kept, name);
        return writer.toByteArray();
    }

    /**
     * Static fields newly added by a late mixin to an already loaded record class cannot be written with
     * Unsafe.staticFieldBase (the JVM refuses it for record classes) and reflection refuses final fields.
     * Clearing ACC_FINAL on only those newly added static fields lets initializeStaticFields write their value.
     */
    private static byte[] relaxRecordStatics(Class<?> loaded, byte[] rebuilt) {
        if (!loaded.isRecord()) return rebuilt;
        Set<String> live = new HashSet<>();
        for (Field field : loaded.getDeclaredFields()) live.add(field.getName() + ":" + Type.getDescriptor(field.getType()));
        ClassNode node = new ClassNode();
        new ClassReader(rebuilt).accept(node, 0);
        boolean changed = false;
        for (FieldNode field : node.fields) {
            if ((field.access & Opcodes.ACC_STATIC) == 0 || (field.access & Opcodes.ACC_FINAL) == 0) continue;
            if (live.contains(field.name + ":" + field.desc)) continue;
            field.access &= ~Opcodes.ACC_FINAL;
            changed = true;
        }
        if (!changed) return rebuilt;
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        PulseLog.LOG.info("Relaxed final static field(s) added to record {}", loaded.getName());
        return writer.toByteArray();
    }

    private static boolean changesFields(Class<?> loaded, byte[] rebuilt) {
        Set<String> now = new HashSet<>();
        for (Field f : loaded.getDeclaredFields()) now.add(f.getName() + ":" + Type.getDescriptor(f.getType()));
        Set<String> next = new HashSet<>();
        new ClassReader(rebuilt).accept(new org.objectweb.asm.ClassVisitor(Opcodes.ASM9) {
            @Override
            public org.objectweb.asm.FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                next.add(name + ":" + descriptor);
                return null;
            }
        }, ClassReader.SKIP_CODE);
        return !now.equals(next);
    }

    /** 3 public, 2 protected, 1 package, 0 private (works for both reflection modifiers and ASM flags). */
    private static int rank(int access) {
        if ((access & Opcodes.ACC_PUBLIC) != 0) return 3;
        if ((access & Opcodes.ACC_PROTECTED) != 0) return 2;
        if ((access & Opcodes.ACC_PRIVATE) != 0) return 0;
        return 1;
    }

    public static IMixinTransformer transformer() {
        return Reflect.getStatic(Reflect.type("net.fabricmc.loader.impl.launch.knot.MixinServiceKnot"), "transformer");
    }

    public static Object processor() {
        return Reflect.get(transformer(), "processor");
    }

    public static boolean hasOriginal(String className) {
        return ORIGINALS.containsKey(className);
    }

    /**
     * Fully forgets configs that were registered in a batch which is being rolled back. Mixin keeps a process-wide
     * {@code registeredConfigs} set, a pending {@code getConfigs()} queue and a {@code Config.allConfigs} cache, so
     * merely removing a config from the processor would make every later retry's {@code addConfiguration} a no-op.
     * Clearing all three lets the same mixin configs be registered and selected again on the next join attempt.
     */
    @SuppressWarnings("deprecation")
    public static void forget(List<Config> handles) {
        if (handles == null || handles.isEmpty()) return;
        try {
            Set<?> registered = Reflect.getStatic(Mixins.class, "registeredConfigs");
            Map<?, ?> allConfigs = Reflect.getStatic(Config.class, "allConfigs");
            List<String> envConfigs = null;
            try {
                MixinEnvironment environment = MixinEnvironment.getCurrentEnvironment();
                if (environment != null) envConfigs = environment.getMixinConfigs();
            } catch (Throwable ignored) {
                // environment list cleanup is best effort
            }
            Set<?> globalMixinList = null;
            try {
                globalMixinList = Reflect.getStatic(Reflect.type("org.spongepowered.asm.mixin.transformer.MixinConfig"), "globalMixinList");
            } catch (Throwable ignored) {
                // best effort
            }
            Set<Config> pending = Mixins.getConfigs();
            for (Config handle : handles) {
                if (handle == null) continue;
                String name = handle.getName();
                pending.remove(handle);
                if (registered != null) registered.remove(name);
                if (allConfigs != null) allConfigs.remove(name);
                if (envConfigs != null) envConfigs.remove(name);
                if (globalMixinList != null) globalMixinList.removeAll(mixinClassNames(handle.getConfig()));
                ACTIVE.remove(handle);
                REMOVED.remove(handle);
            }
        } catch (Throwable t) {
            PulseLog.LOG.warn("Could not forget rolled-back mixin configs: {}", describe(t));
        }
    }

    /** Fully-qualified mixin class names a config owns, so Mixin's global duplicate guard can be reset on retry. */
    private static Set<String> mixinClassNames(Object config) {
        Set<String> names = new HashSet<>();
        try {
            String pkg = "";
            try {
                Object packageName = Reflect.get(config, "mixinPackage");
                if (packageName instanceof String s && !s.isEmpty()) pkg = s + ".";
            } catch (Throwable ignored) {
                // package is only a convenience prefix
            }
            for (String field : List.of("mixinClasses", "mixinClassesClient", "mixinClassesServer")) {
                try {
                    if (Reflect.get(config, field) instanceof Collection<?> list) {
                        for (Object cls : list) if (cls instanceof String s) names.add(pkg + s);
                    }
                } catch (Throwable ignored) {
                    // field absent in another Mixin version
                }
            }
            try {
                if (Reflect.get(config, "mixins") instanceof Collection<?> prepared) {
                    for (Object info : prepared) {
                        if (info instanceof IMixinInfo mixin) names.add(mixin.getClassName());
                    }
                }
            } catch (Throwable ignored) {
                // best effort
            }
        } catch (Throwable t) {
            PulseLog.LOG.debug("Cannot list mixin classes for rollback cleanup: {}", t.toString());
        }
        return names;
    }

    private static void clearErrorState(Object processor, List<String> errors, String where) {
        Field f = Reflect.field(processor.getClass(), "errorState");
        try {
            if (f.getBoolean(processor)) {
                f.setBoolean(processor, false);
                errors.add("mixin error during " + where + " (see log)");
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static String describe(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }
}
