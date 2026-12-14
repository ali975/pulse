package dev.pulse.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import dev.pulse.PulseLog;
import net.fabricmc.api.EnvType;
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
import java.util.Locale;
import java.util.Map;

/**
 * Finds mods whose mixins cannot work when the game is already running. Today that is one case: a mod that adds
 * new constants to an enum the game has already loaded (Iris adds {@code GpuFormat} values, for example), either
 * through a mixin or through a class tweaker's {@code extend-enum}. A loaded enum cannot get new constants, and
 * the mod's other mixins would then crash on the missing values.
 */
final class StartupOnly {
    private StartupOnly() {
    }

    /** Null when the mod can be loaded live, otherwise a short reason. */
    static String reason(LiveMod mod, EnvType env) {
        Path jar = mod.path;
        Collection<String> mixinConfigs = mod.metadata.getMixinConfigs(env);
        String tweaker = mod.metadata.getClassTweaker();
        if ((mixinConfigs.isEmpty() && tweaker == null) || jar == null || !Files.isRegularFile(jar)) return null;
        try {
            Map<String, Class<?>> loadedEnums = loadedEnums();
            try (FileSystem fs = FileSystems.newFileSystem(jar)) {
                for (String configName : mixinConfigs) {
                    Path configPath = fs.getPath(configName);
                    if (!Files.isRegularFile(configPath)) continue;
                    JsonObject config = JsonParser.parseString(Files.readString(configPath)).getAsJsonObject();
                    String pkg = config.has("package") ? config.get("package").getAsString() : "";
                    String side = env == EnvType.CLIENT ? "client" : "server";
                    for (String mixin : names(config, "mixins", side)) {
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
                                boolean enumConstant = (f.access & Opcodes.ACC_ENUM) != 0
                                        || (f.desc.equals(targetType) || f.desc.equals(selfType))
                                        && (f.access & Opcodes.ACC_FINAL) != 0 && looksLikeConstant(f.name);
                                if (!enumConstant) continue;
                                return mixin + " adds the constant " + f.name + " to " + target
                                        + ", an enum the running game already uses";
                            }
                        }
                    }
                }
                if (tweaker != null) {
                    Path tweakerPath = fs.getPath(tweaker);
                    if (Files.isRegularFile(tweakerPath)) {
                        for (String line : Files.readAllLines(tweakerPath)) {
                            String trimmed = line.trim();
                            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                            String[] parts = trimmed.split("\\s+");
                            if (parts.length < 3) continue;
                            String directive = parts[0];
                            if (!directive.endsWith("extend-enum")) continue;
                            String target = parts[1].replace('/', '.');
                            if (loadedEnums.containsKey(target)) {
                                return "class tweaker adds the enum constant " + parts[2] + " to " + target
                                        + ", an enum the running game already uses";
                            }
                        }
                    }
                }
            }
        } catch (Exception | LinkageError e) {
            PulseLog.LOG.debug("Could not inspect mixins of {}: {}", jar, e.toString());
        }
        return null;
    }

    /** Enum constants are conventionally public static final UPPER_CASE names; a cached reference usually is not. */
    private static boolean looksLikeConstant(String name) {
        if (name.isEmpty()) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_')) return false;
        }
        return name.equals(name.toUpperCase(Locale.ROOT));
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
