package dev.pulse.live;

import dev.pulse.PulseLog;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

/**
 * Fabric API's picture-in-picture renderer registry closes once the GUI renderer exists, so a mod loaded later
 * (Xaero's Minimap) fails with "Too late to register". During a live load the registry is reopened; afterwards each
 * new factory builds its renderer and it is put into the running GUI renderer, as Fabric would have done at startup.
 */
final class LatePictureInPicture implements AutoCloseable {
    private static final String IMPL = "net.fabricmc.fabric.impl.client.rendering.PictureInPictureRendererRegistryImpl";

    private Class<?> impl;
    private int before;

    static LatePictureInPicture open() {
        LatePictureInPicture session = new LatePictureInPicture();
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT) return session;
        try {
            Class<?> impl = Class.forName(IMPL, true, LatePictureInPicture.class.getClassLoader());
            Field frozen = impl.getDeclaredField("frozen");
            frozen.setAccessible(true);
            if (!frozen.getBoolean(null)) return session;
            frozen.setBoolean(null, false);
            session.impl = impl;
            session.before = factories(impl).size();
        } catch (ClassNotFoundException e) {
            // Fabric API's rendering module is not installed
        } catch (Throwable t) {
            PulseLog.LOG.warn("Cannot reopen the picture-in-picture renderer registry: {}", LiveMixins.describe(t));
        }
        return session;
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void close() {
        if (impl == null) return;
        try {
            Field frozen = impl.getDeclaredField("frozen");
            frozen.setAccessible(true);
            frozen.setBoolean(null, true);
            List<Object> factories = factories(impl);
            if (factories.size() <= before) return;

            Object minecraft = Class.forName("net.minecraft.client.Minecraft").getMethod("getInstance").invoke(null);
            Object gameRenderer = Reflect.get(minecraft, "gameRenderer");
            Object guiRenderer = Reflect.get(gameRenderer, "guiRenderer");
            Map<Class<?>, Object> renderers = Reflect.get(guiRenderer, "pictureInPictureRenderers");
            Map<Class<?>, Object> registered = Reflect.getStatic(impl, "REGISTERED_FACTORIES");

            Class<?> contextType = Class.forName(IMPL + "$ContextImpl");
            var ctor = contextType.getDeclaredConstructors()[0];
            ctor.setAccessible(true);
            Object context = ctor.newInstance(minecraft);
            Method create = null;
            for (Method m : Class.forName("net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry$Factory").getMethods()) {
                if (m.getName().equals("createRenderer")) create = m;
            }
            if (create == null) return;
            int added = 0;
            for (Object factory : factories.subList(before, factories.size())) {
                Object renderer = create.invoke(factory, context);
                Class<?> state = (Class<?>) renderer.getClass().getMethod("getRenderStateClass").invoke(renderer);
                renderers.put(state, renderer);
                registered.put(state, factory);
                added++;
            }
            PulseLog.LOG.info("Added {} picture-in-picture renderer(s) to the running GUI", added);
        } catch (Throwable t) {
            PulseLog.LOG.warn("Cannot add late picture-in-picture renderers: {}", LiveMixins.describe(t));
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> factories(Class<?> impl) throws ReflectiveOperationException {
        Field f = impl.getDeclaredField("FACTORIES");
        f.setAccessible(true);
        return (List<Object>) f.get(null);
    }
}
