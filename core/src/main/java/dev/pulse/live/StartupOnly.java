package dev.pulse.live;

import com.google.gson.JsonArray;
import dev.pulse.PulseLog;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;

import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds mods whose mixins cannot work when the game is already running. Today that is one case: a mixin that
 * adds new constants to an enum the game has already loaded (Iris adds {@code GpuFormat} values, for example).
 * A loaded enum cannot get new constants, and the mod's other mixins would then crash on the missing values.
 */
final class StartupOnly {
    private StartupOnly() {
    }

    /** Null when the mod can be loaded live, otherwise a short reason. */
    static String reason(Path jar, Collection<String> mixinConfigs) {
        if (mixinConfigs.isEmpty() || jar == null || !Files.isRegularFile(jar)) return null;
        Map<String, Class<?>> loadedEnums = loadedEnums();
        try (FileSystem fs = FileSystems.newFileSystem(jar)) {
            for (String configName : mixinConfigs) {
                Path configPath = fs.getPath(configName);
                if (!Files.isRegularFile(configPath)) continue;
                JsonObject config = JsonParser.parseString(Files.readString(configPath)).getAsJsonObject();
                String pkg = config.has("package") ? config.get("package").getAsString() : "";
                for (String mixin : names(config, "mixins", "client", "server")) {
                    Path classFile = fs.getPath((pkg.isEmpty() ? mixin : pkg + "." + mixin).replace('.', '/') + ".class");
                    if (!Files.isRegularFile(classFile)) continue;
                    ClassNode node = new ClassNode();
                    new ClassReader(Files.readAllBytes(classFile)).accept(node, ClassReader.SKIP_CODE);
                    for (String target : targets(node)) {
                        if (!loadedEnums.containsKey(target)) continue;
                        String targetType = "L" + target.replace('.', '/') + ";";
                        String selfType = "L" + node.name + ";"; // enum-extension mixins are enums themselves
                        for (FieldNode f : node.fields) {
                            if ((f.access & Opcodes.ACC_STATIC) == 0 || shadow(f)) continue;
                            boolean constant = (f.access & Opcodes.ACC_ENUM) != 0 || f.desc.equals(targetType) || f.desc.equals(selfType);
                            if (!constant) continue;
                            return mixin + " adds the constant " + f.name + " to " + target
                                    + ", an enum the running game already uses";
                        }
                    }
                }
            }
        } catch (Exception e) {
            PulseLog.LOG.debug("Could not inspect mixins of {}: {}", jar, e.toString());
        }
        return null;
    }

    private static List<String> names(JsonObject config, String... keys) {
        List<String> out = new ArrayList<>();
        for (String key : keys) {
            JsonElement e = config.get(key);
            if (e instanceof JsonArray array) for (JsonElement item : array) out.add(item.getAsString());
        }
        return out;
    }

    private static List<String> targets(ClassNode node) {
        List<String> out = new ArrayList<>();
        List<AnnotationNode> all = new ArrayList<>();
        if (node.invisibleAnnotations != null) all.addAll(node.invisibleAnnotations);
        if (node.visibleAnnotations != null) all.addAll(node.visibleAnnotations);
        for (AnnotationNode a : all) {
            if (!a.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;") || a.values == null) continue;
            for (int i = 0; i < a.values.size(); i += 2) {
                Object value = a.values.get(i + 1);
                if (!(value instanceof List<?> list)) continue;
                for (Object v : list) {
                    if (v instanceof Type t) out.add(t.getClassName());
                    else if (v instanceof String s) out.add(s.replace('/', '.'));
                }
            }
        }
        return out;
    }

    private static boolean shadow(FieldNode f) {
        List<AnnotationNode> all = new ArrayList<>();
        if (f.invisibleAnnotations != null) all.addAll(f.invisibleAnnotations);
        if (f.visibleAnnotations != null) all.addAll(f.visibleAnnotations);
        return all.stream().anyMatch(a -> a.desc.equals("Lorg/spongepowered/asm/mixin/Shadow;"));
    }

    private static Map<String, Class<?>> loadedEnums() {
        Map<String, Class<?>> out = new HashMap<>();
        ClassLoader knot = FabricLauncherBase.getLauncher().getTargetClassLoader();
        for (Class<?> c : Instr.get().getAllLoadedClasses()) {
            if (c.getClassLoader() == knot && c.isEnum()) out.put(c.getName(), c);
        }
        return out;
    }
}
