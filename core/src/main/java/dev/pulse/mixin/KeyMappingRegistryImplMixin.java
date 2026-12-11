package dev.pulse.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingContext;
import net.fabricmc.fabric.impl.client.keymapping.KeyMappingRegistryImpl;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;

import dev.pulse.live.Reflect;

/** Fabric expects every key mapping before Options exists. Pulse also accepts mappings from late-loaded mods. */
@Mixin(value = KeyMappingRegistryImpl.class, remap = false)
public abstract class KeyMappingRegistryImplMixin {
    @WrapMethod(method = "registerKeyMapping")
    private static KeyMapping pulse$registerLate(KeyMapping mapping, KeyMappingContext context, Operation<KeyMapping> original) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.options == null) return original.call(mapping, context);
        Options options = mc.options;
        var field = Reflect.field(Minecraft.class, "options");
        try {
            field.set(mc, null);
            KeyMapping registered = original.call(mapping, context);
            dev.pulse.live.LiveModLoader.attribute(registered);
            return registered;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot open Fabric's late key-mapping registration", e);
        } finally {
            try {
                field.set(mc, options);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Cannot restore Minecraft options after key-mapping registration", e);
            }
        }
    }
}
