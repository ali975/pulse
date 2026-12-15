package dev.pulse.live;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import dev.pulse.PulseLog;

/**
 * Sodium Extra keeps a back-reference from every animated sprite's {@code AnimationState} to its
 * {@code TextureAtlasSprite} (and Sodium keeps the owning {@code SpriteContents}) and fills them in the constructor
 * and during texture upload. States created before these mods arrived live have those fields null, so the first
 * atlas tick throws. Fill them for the existing states: {@code TextureAtlas.upload} builds
 * {@code animatedTexturesStates} in the order of the animated sprites in {@code sprites}.
 */
final class SodiumExtraCompat {
    private static final String ATLAS = "net.minecraft.client.renderer.texture.TextureAtlas";
    private static final String SPRITE = "net.minecraft.client.renderer.texture.TextureAtlasSprite";
    private static final String CONTENTS = "net.minecraft.client.renderer.texture.SpriteContents";
    private static final String STATE = "net.minecraft.client.renderer.texture.SpriteContents$AnimationState";
    private static final String EXTENDED = "me.flashyreese.mods.sodiumextra.common.util.AnimationStateExtended";

    private SodiumExtraCompat() {
    }

    static void initializeExistingAnimations() {
        if (LiveModLoader.loadedById("sodium-extra") == null) return;
        try {
            Class<?> extended = Reflect.type(EXTENDED);
            Method setSprite = extended.getMethod("sodium_extra$setSprite", Reflect.type(SPRITE));
            Class<?> spriteClass = Reflect.type(SPRITE);
            Class<?> stateClass = Reflect.type(STATE);
            Field spritesField = Reflect.field(Reflect.type(ATLAS), "sprites");
            Field statesField = Reflect.field(Reflect.type(ATLAS), "animatedTexturesStates");
            Field contentsField = Reflect.field(spriteClass, "contents");
            Method isAnimated = spriteClass.getMethod("isAnimated");
            Field parentField = null;
            try {
                Field f = stateClass.getDeclaredField("parent");
                if (f.getType().getName().equals(CONTENTS)) {
                    f.setAccessible(true);
                    parentField = f;
                }
            } catch (NoSuchFieldException ignored) {
                // Sodium's animation tracker is optional; Sodium Extra's sprite link still works without it.
            }
            LivePool pool = LivePool.collect();
            int updated = 0;
            int parentFixed = 0;
            int mismatched = 0;
            for (Object atlas : pool.instancesOf(Reflect.type(ATLAS))) {
                Object sprites = spritesField.get(atlas);
                Object states = statesField.get(atlas);
                if (!(sprites instanceof List<?> spriteList) || !(states instanceof List<?> stateList) || stateList.isEmpty()) continue;
                List<Object> animatedSprites = new ArrayList<>();
                for (Object sprite : spriteList) {
                    if (isAnimated.invoke(sprite) == Boolean.TRUE) animatedSprites.add(sprite);
                }
                if (animatedSprites.size() != stateList.size()) {
                    mismatched++;
                    continue;
                }
                for (int i = 0; i < stateList.size(); i++) {
                    Object state = stateList.get(i);
                    Object sprite = animatedSprites.get(i);
                    if (extended.isInstance(state)) {
                        setSprite.invoke(state, sprite);
                        updated++;
                    }
                    if (parentField != null && parentField.get(state) == null) {
                        Object contents = contentsField.get(sprite);
                        if (contents != null) {
                            parentField.set(state, contents);
                            parentFixed++;
                        }
                    }
                }
            }
            if (updated > 0 || parentFixed > 0) {
                PulseLog.LOG.info("Sodium Extra compatibility: linked {} existing animation state(s) to sprites ({} Sodium parent(s) repaired{})",
                        updated, parentFixed, mismatched > 0 ? ", " + mismatched + " atlas(es) skipped on count mismatch" : "");
            } else if (mismatched > 0) {
                PulseLog.LOG.warn("Sodium Extra compatibility: {} atlas(es) skipped because the animated sprite and state counts differ", mismatched);
            }
        } catch (Throwable t) {
            PulseLog.LOG.warn("Sodium Extra animation compatibility failed: {}", LiveMixins.describe(t));
        }
    }
}
