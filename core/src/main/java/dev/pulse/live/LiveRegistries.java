package dev.pulse.live;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.component.DataComponentLookup;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;

import dev.pulse.PulseLog;

/**
 * Opens the frozen built-in registries for the duration of a live load and closes them again.
 *
 * <p>Minecraft freezes every built-in registry at startup. Blocks, items, entity types, fluids and block entity
 * types also use "intrusive holders", created in the object's constructor, which is impossible once frozen.
 * While a session is open the registries behave as they do during bootstrap. Fabric's own trackers (block state
 * ids, BlockItem map, block caches) listen to every registration, so they keep working for late entries.
 * Network ids are reconciled by Fabric's registry sync when the server's id map arrives.
 */
public final class LiveRegistries implements AutoCloseable {
    private static final Set<String> INTRUSIVE = Set.of("minecraft:block", "minecraft:item", "minecraft:entity_type",
            "minecraft:fluid", "minecraft:block_entity_type");

    private final Map<MappedRegistry<?>, Integer> opened = new LinkedHashMap<>();
    private final Field frozen = Reflect.field(MappedRegistry.class, "frozen");
    private final Field intrusive = Reflect.field(MappedRegistry.class, "unregisteredIntrusiveHolders");
    private final Field byId = Reflect.field(MappedRegistry.class, "byId");
    private final Field componentLookup = Reflect.field(MappedRegistry.class, "componentLookup");
    private final Field holderTags = Reflect.field(Holder.Reference.class, "tags");

    public static LiveRegistries open() {
        LiveRegistries session = new LiveRegistries();
        session.openAll();
        return session;
    }

    private void openAll() {
        List<Registry<?>> all = new ArrayList<>();
        all.add(BuiltInRegistries.REGISTRY);
        for (Registry<?> r : BuiltInRegistries.REGISTRY) all.add(r);
        try {
            for (Registry<?> r : all) {
                if (!(r instanceof MappedRegistry<?> mapped) || !frozen.getBoolean(mapped)) continue;
                frozen.setBoolean(mapped, false);
                if (INTRUSIVE.contains(mapped.key().identifier().toString())) {
                    intrusive.set(mapped, new IdentityHashMap<>());
                }
                opened.put(mapped, mapped.size());
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Ids added to each registry since the session opened. */
    public Map<String, List<Identifier>> added() {
        Map<String, List<Identifier>> out = new LinkedHashMap<>();
        opened.forEach((registry, before) -> {
            List<Identifier> ids = new ArrayList<>();
            List<?> list = list(registry);
            for (int i = before; i < list.size(); i++) {
                Object holder = list.get(i);
                if (holder instanceof Holder.Reference<?> ref) ids.add(ref.key().identifier());
            }
            if (!ids.isEmpty()) out.put(registry.key().identifier().toString(), ids);
        });
        return out;
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void close() {
        try {
            for (Map.Entry<MappedRegistry<?>, Integer> e : opened.entrySet()) {
                MappedRegistry<?> registry = e.getKey();
                Map<?, ?> pending = (Map<?, ?>) intrusive.get(registry);
                if (pending != null && !pending.isEmpty()) {
                    PulseLog.LOG.warn("{} objects were created for {} but never registered; dropping their holders",
                            pending.size(), registry.key().identifier());
                }
                intrusive.set(registry, null);

                List<?> list = list(registry);
                for (int i = e.getValue(); i < list.size(); i++) {
                    Object holder = list.get(i);
                    if (holder != null && holderTags.get(holder) == null) {
                        // New entries have no tags until the next data pack (re)load binds them.
                        holderTags.set(holder, Set.<TagKey<?>>of());
                    }
                }
                if (list.size() > e.getValue()) {
                    componentLookup.set(registry, new DataComponentLookup((Iterable) list));
                }
                frozen.setBoolean(registry, true);
            }
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException(ex);
        }
        opened.clear();
    }

    private List<?> list(MappedRegistry<?> registry) {
        try {
            return (List<?>) byId.get(registry);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }
}
