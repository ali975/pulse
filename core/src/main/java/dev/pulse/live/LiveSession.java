package dev.pulse.live;

import java.io.IOException;
import java.lang.reflect.Array;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.ModContainerImpl;
import net.minecraft.resources.Identifier;

import dev.pulse.PulseLog;

/**
 * Turns live-loaded mods off when the player leaves the server that needed them, and on again when a server
 * asks for exactly the same files.
 *
 * <p>The JVM cannot unload a single class from a running class loader, so "off" means disconnected: the mod's
 * mixins are taken out of every loaded class (the classes are rebuilt without them), its Fabric event listeners
 * are removed, its container disappears from {@code FabricLoader} (so its resource pack and assets go away on
 * the next reload). Registry entries stay, because removing entries from a frozen registry would shift ids
 * that other code already holds; they are invisible and unobtainable while the mod is off.
 *
 * <p>Mods that replace a core engine part (a rendering plugin such as Sodium) are "sticky": they stay on until
 * the game is restarted, because the replaced part cannot be safely handed back.
 */
public final class LiveSession {
    private LiveSession() {
    }

    /** A listener removed from an event, with the phase it was registered in. */
    record Listener(Event<Object> event, Identifier phase, Object handler) {
    }

    public record Change(int mods, int classes, int listeners, List<String> errors) {
        public boolean ok() {
            return errors.isEmpty();
        }
    }

    /** What a server asks for compared with what is loaded in this game. */
    public record Plan(List<LiveMod> reactivate, List<String> conflicts) {
    }

    public static boolean sticky(LiveMod mod) {
        return mod.metadata.containsCustomValue("fabric-renderer-api-v1:contains_renderer");
    }

    public static boolean anyActive() {
        return LiveModLoader.loaded().stream().anyMatch(m -> m.active);
    }

    /**
     * Decides how a server's mod list relates to the mods Pulse loaded earlier in this game.
     * A mod that is loaded (active or not) with a different file is a conflict: two versions of one mod cannot
     * share a JVM, so switching to it needs a restart.
     */
    public static Plan plan(Map<String, String> wantedShaById) {
        List<LiveMod> reactivate = new ArrayList<>();
        List<String> conflicts = new ArrayList<>();
        for (Map.Entry<String, String> e : wantedShaById.entrySet()) {
            LiveMod mod = LiveModLoader.loadedById(e.getKey());
            if (mod == null) continue;
            if (!mod.sha256.equals(e.getValue())) {
                conflicts.add(mod.id() + " (version " + mod.version() + " was loaded earlier in this game; restart Minecraft to switch)");
            } else if (!mod.active) {
                reactivate.add(mod);
            }
        }
        // Inactive nested libraries of reactivated mods come back with them.
        Set<String> wanted = wantedShaById.keySet();
        for (LiveMod mod : LiveModLoader.loaded()) {
            if (mod.active || reactivate.contains(mod) || wanted.contains(mod.id())) continue;
            for (LiveMod parent : List.copyOf(reactivate)) {
                if (dependsOn(parent, mod.id())) reactivate.add(mod);
            }
        }
        return new Plan(reactivate, conflicts);
    }

    private static boolean dependsOn(LiveMod mod, String id) {
        return mod.metadata.getDependencies().stream().anyMatch(d -> d.getModId().equals(id));
    }

    /** Active, non-sticky live mods that a connection does not ask for. */
    public static List<LiveMod> unwanted(Set<String> wantedIds) {
        // A wanted mod keeps the libraries it depends on (nested jars are separate live mods).
        Set<String> keep = new HashSet<>(wantedIds);
        boolean grew = true;
        while (grew) {
            grew = false;
            for (LiveMod mod : LiveModLoader.loaded()) {
                if (!keep.contains(mod.id()) && !sticky(mod)) continue;
                for (var dep : mod.metadata.getDependencies()) grew |= keep.add(dep.getModId());
            }
        }
        return LiveModLoader.loaded().stream().filter(m -> m.active && !sticky(m) && !keep.contains(m.id())).toList();
    }

    /** Turns off every active, non-sticky live mod. Game thread. */
    public static Change deactivateAll() {
        return deactivate(unwanted(Set.of()));
    }

    /** Turns off the given mods (sticky ones are skipped). Game thread. */
    public static synchronized Change deactivate(Collection<LiveMod> requested) {
        // A mod is switched off completely or not at all: leaving its mixins in the classes while its listeners and
        // container are gone runs mod code against a mod that is no longer there (seen breaking Sodium's chunk meshing).
        List<LiveMod> mods = new ArrayList<>();
        if (Boolean.getBoolean("pulse.neverSwitchOff")) {
            PulseLog.LOG.info("pulse.neverSwitchOff is set: {} mods stay on", requested.size());
            return new Change(0, 0, 0, new ArrayList<>());
        }
        for (LiveMod m : requested) {
            if (!m.active || sticky(m)) continue;
            String kept = LiveMixins.keptReason(m.mixinHandles);
            if (kept != null) {
                PulseLog.LOG.info("{} stays on until restart: its mixins changed the structure of loaded classes ({})", m, kept);
                continue;
            }
            mods.add(m);
        }
        // Mods that stay on keep everything they depend on (JEI needs its config library, for example).
        Set<String> needed = new HashSet<>();
        boolean grew = true;
        while (grew) {
            grew = false;
            for (LiveMod m : LiveModLoader.loaded()) {
                boolean staysOn = m.active && (!mods.contains(m) || needed.contains(m.id()));
                if (!staysOn) continue;
                for (var dep : m.metadata.getDependencies()) grew |= needed.add(dep.getModId());
            }
        }
        mods.removeIf(m -> {
            if (!needed.contains(m.id())) return false;
            PulseLog.LOG.info("{} stays on: a mod that stays on depends on it", m);
            return true;
        });
        List<String> errors = new ArrayList<>();
        if (mods.isEmpty()) return new Change(0, 0, 0, errors);
        LiveModLoader.loaded().stream().filter(m -> m.active && sticky(m))
                .forEach(m -> PulseLog.LOG.info("{} replaces an engine part and stays loaded until restart", m));

        int listeners = parkListeners(mods, errors);

        List<org.spongepowered.asm.mixin.transformer.Config> handles = new ArrayList<>();
        mods.forEach(m -> handles.addAll(m.mixinHandles));
        int classes = 0;
        if (!handles.isEmpty()) {
            LiveMixins.Outcome outcome = LiveMixins.toggle(handles, false);
            errors.addAll(outcome.errors());
            classes = outcome.redefined().size();
        }

        FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
        Map<String, ModContainerImpl> modMap = Reflect.get(loader, "modMap");
        List<ModContainerImpl> containers = Reflect.get(loader, "mods");
        for (LiveMod mod : mods) {
            containers.remove(mod.container);
            modMap.values().removeIf(c -> c == mod.container);
            mod.active = false;
        }
        PulseLog.LOG.info("Deactivated {}: {} listeners parked, {} classes rebuilt without their mixins, {} errors",
                mods, listeners, classes, errors.size());
        errors.forEach(e -> PulseLog.LOG.warn("  {}", e));
        return new Change(mods.size(), classes, listeners, errors);
    }

    /** Turns the given inactive mods on again, without re-running their initializers. Game thread. */
    public static synchronized Change reactivate(Collection<LiveMod> mods) {
        List<String> errors = new ArrayList<>();
        if (mods.isEmpty()) return new Change(0, 0, 0, errors);
        FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
        Map<String, ModContainerImpl> modMap = Reflect.get(loader, "modMap");
        List<ModContainerImpl> containers = Reflect.get(loader, "mods");
        for (LiveMod mod : mods) {
            if (!containers.contains(mod.container)) containers.add(mod.container);
            modMap.put(mod.id(), mod.container);
            for (String provided : mod.metadata.getProvides()) modMap.putIfAbsent(provided, mod.container);
        }

        List<org.spongepowered.asm.mixin.transformer.Config> handles = new ArrayList<>();
        mods.forEach(m -> handles.addAll(m.mixinHandles));
        int classes = 0;
        if (!handles.isEmpty()) {
            LiveMixins.Outcome outcome = LiveMixins.toggle(handles, true);
            errors.addAll(outcome.errors());
            classes = outcome.redefined().size();
        }

        int listeners = 0;
        for (LiveMod mod : mods) {
            for (Listener l : mod.parkedListeners) {
                try {
                    l.event().register(l.phase(), l.handler());
                    listeners++;
                } catch (RuntimeException e) {
                    errors.add(mod.id() + ": restoring a listener failed: " + LiveMixins.describe(e));
                }
            }
            mod.parkedListeners.clear();
            mod.active = true;
        }
        PulseLog.LOG.info("Reactivated {}: {} listeners restored, {} classes rebuilt, {} errors", mods, listeners, classes, errors.size());
        errors.forEach(e -> PulseLog.LOG.warn("  {}", e));
        return new Change(mods.size(), classes, listeners, errors);
    }

    // ---- event listeners ----------------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static int parkListeners(List<LiveMod> mods, List<String> errors) {
        Map<String, LiveMod> owners = new java.util.HashMap<>();
        for (LiveMod mod : mods) {
            for (String cls : classNames(mod, errors)) owners.putIfAbsent(cls, mod);
        }
        Class<?> factory = Reflect.type("net.fabricmc.fabric.impl.base.event.EventFactoryImpl");
        Set<Object> events = Reflect.getStatic(factory, "ARRAY_BACKED_EVENTS");
        int parked = 0;
        List<Object> snapshot;
        synchronized (events) {
            snapshot = new ArrayList<>(events);
        }
        for (Object event : snapshot) {
            try {
                parked += park((Event<Object>) event, owners);
            } catch (RuntimeException e) {
                errors.add("removing listeners from " + event + " failed: " + LiveMixins.describe(e));
            }
        }
        return parked;
    }

    @SuppressWarnings("unchecked")
    private static int park(Event<Object> event, Map<String, LiveMod> owners) {
        Object lock = Reflect.get(event, "lock");
        synchronized (lock) {
            Object[] handlers = Reflect.get(event, "handlers");
            if (handlers == null || handlers.length == 0) return 0;
            boolean any = false;
            for (Object h : handlers) if (owner(h, owners) != null) any = true;
            if (!any) return 0;

            List<Object> phases = Reflect.get(event, "sortedPhases");
            int covered = 0;
            for (Object phase : phases) covered += Reflect.<Integer>get(phase, "size");
            if (covered != handlers.length) {
                throw new IllegalStateException("phase layout does not match " + handlers.length + " handlers");
            }

            List<Object> kept = new ArrayList<>();
            int parked = 0;
            for (Object phase : phases) {
                int start = Reflect.get(phase, "start");
                int size = Reflect.get(phase, "size");
                Identifier id = Reflect.get(phase, "id");
                int newStart = kept.size();
                for (int i = start; i < start + size; i++) {
                    Object h = handlers[i];
                    LiveMod mod = owner(h, owners);
                    if (mod == null) {
                        kept.add(h);
                    } else {
                        mod.parkedListeners.add(new Listener(event, id, h));
                        parked++;
                    }
                }
                Reflect.set(phase, "start", newStart);
                Reflect.set(phase, "size", kept.size() - newStart);
            }
            Object[] rebuilt = (Object[]) Array.newInstance(handlers.getClass().getComponentType(), kept.size());
            Reflect.set(event, "handlers", kept.toArray(rebuilt));
            Reflect.call(event, "update", new Class<?>[0]);
            return parked;
        }
    }

    private static LiveMod owner(Object handler, Map<String, LiveMod> owners) {
        String name = handler.getClass().getName();
        int lambda = name.indexOf("$$Lambda");
        if (lambda >= 0) name = name.substring(0, lambda);
        return owners.get(name);
    }

    private static Set<String> classNames(LiveMod mod, List<String> errors) {
        Set<String> names = new HashSet<>();
        try (FileSystem fs = FileSystems.newFileSystem(mod.path);
                Stream<java.nio.file.Path> files = Files.walk(fs.getPath("/"))) {
            files.map(Object::toString).filter(p -> p.endsWith(".class") && !p.startsWith("/META-INF/"))
                    .forEach(p -> names.add(p.substring(1, p.length() - 6).replace('/', '.')));
        } catch (IOException e) {
            errors.add(mod.id() + ": cannot list classes: " + e.getMessage());
        }
        return names;
    }
}
