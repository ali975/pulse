package dev.pulse.test.mixin.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hud is created at startup, so it is loaded long before this mod arrives. This mixin adds a field and a
 * handler method to it: both are structural changes that only enhanced class redefinition can apply.
 */
@Mixin(Hud.class)
public abstract class HudMixin {
    @Unique
    private int pulsetest$frames;

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void pulsetest$draw(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker, CallbackInfo ci) {
        pulsetest$frames++;
        graphics.text(Minecraft.getInstance().font, "PULSE LIVE MIXIN  frames=" + pulsetest$frames, 6, 6, 0xFF55FF55);
        if (pulsetest$frames % 20 == 1) System.setProperty("pulsetest.mixin.frames", Integer.toString(pulsetest$frames));
    }
}
