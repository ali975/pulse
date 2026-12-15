package dev.pulse.live;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateHolder;

import dev.pulse.PulseLog;

/**
 * FerriteCore rewrites how block states store their property table. States created before the mod arrived never
 * had {@code ferritecore_setStateMap} called and keep a null FastMap, so parsing block state registries on join
 * throws a NullPointerException. FerriteCore exposes {@code initializeFastMap(Collection)} for a set of states
 * sharing one property layout; call it once per existing state group.
 */
final class FerriteCoreCompat {
    private FerriteCoreCompat() {
    }

    static void initializeExistingStates() {
        if (LiveModLoader.loadedById("ferritecore") == null) return;
        try {
            Class<?> impl = Reflect.type("malte0811.ferritecore.impl.FastMapStateHolderImpl");
            Method initialize = impl.getMethod("initializeFastMap", Collection.class);
            // Group by the owning block: states of one StateDefinition share the same owner and property layout.
            // Grouping by propertyKeys alone would merge unrelated no-property blocks (and duplicate index 0).
            Field ownerField = StateHolder.class.getDeclaredField("owner");
            ownerField.setAccessible(true);
            Field tableField = null;
            try {
                tableField = StateHolder.class.getDeclaredField("ferritecore_globalTable");
                tableField.setAccessible(true);
            } catch (NoSuchFieldException ignored) {
                // field is only present once the mixin has been applied; initialize every group in that case
            }
            Map<Object, List<Object>> groups = new IdentityHashMap<>();
            for (Block block : BuiltInRegistries.BLOCK) {
                for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                    Object owner = ownerField.get(state);
                    groups.computeIfAbsent(owner, k -> new ArrayList<>()).add(state);
                }
            }
            int initializedGroups = 0;
            int initializedStates = 0;
            for (List<Object> group : groups.values()) {
                boolean needs = tableField == null;
                if (!needs) {
                    for (Object state : group) {
                        if (tableField.get(state) == null) {
                            needs = true;
                            break;
                        }
                    }
                }
                if (!needs) continue;
                initialize.invoke(null, group);
                initializedGroups++;
                initializedStates += group.size();
            }
            if (initializedGroups > 0) {
                PulseLog.LOG.info("FerriteCore compatibility: initialized {} existing block-state group(s) ({} states)",
                        initializedGroups, initializedStates);
            }
        } catch (Throwable t) {
            PulseLog.LOG.warn("FerriteCore existing-state initialization failed: " + t, t);
        }
    }
}
