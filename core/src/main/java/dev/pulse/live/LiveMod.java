package dev.pulse.live;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;

import net.fabricmc.loader.impl.ModContainerImpl;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;

/** A mod that Pulse loaded into the running game. */
public final class LiveMod {
    public final Path path;
    public final String sha256;
    public final LoaderModMetadata metadata;
    public ModContainerImpl container;
    public final List<String> mixinConfigs = new ArrayList<>();
    public final List<String> errors = new ArrayList<>();
    public Map<String, List<net.minecraft.resources.Identifier>> registered = Map.of();
    public int entrypoints;
    /** Mixin configs this mod added; removed from and returned to Mixin's processor on deactivate/reactivate. */
    final List<org.spongepowered.asm.mixin.transformer.Config> mixinHandles = new ArrayList<>();
    /** Event listeners taken out while the mod is inactive, to be registered again on reactivation. */
    final List<LiveSession.Listener> parkedListeners = new ArrayList<>();
    /** Client objects the mod created during initialization (key mappings), removed while it is inactive. */
    public final List<Object> contributions = new ArrayList<>();
    /** False after the player left the server that needed this mod; its code stays loaded but is disconnected. */
    public boolean active = true;
    /** Ids of the mods whose jars bundle this jar-in-jar library (empty for top-level mods). */
    public final Set<String> parentIds = new LinkedHashSet<>();

    public LiveMod(Path path, String sha256, LoaderModMetadata metadata) {
        this.path = path;
        this.sha256 = sha256;
        this.metadata = metadata;
    }

    public String id() {
        return metadata.getId();
    }

    public String version() {
        return metadata.getVersion().getFriendlyString();
    }

    public String name() {
        return metadata.getName();
    }

    @Override
    public String toString() {
        return id() + " " + version();
    }
}
