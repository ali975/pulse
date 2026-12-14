package dev.pulse.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LiveHelpersTest {
    @Test
    void classTweakerTargetParsing() {
        assertNull(LiveModLoader.tweakerTarget("# comment"));
        assertNull(LiveModLoader.tweakerTarget("accessWidener v2 named"));
        assertNull(LiveModLoader.tweakerTarget("classTweaker v2 named"));
        assertEquals("net.minecraft.Foo", LiveModLoader.tweakerTarget("accessible class net/minecraft/Foo"));
        assertEquals("net.minecraft.Foo", LiveModLoader.tweakerTarget("transitive-accessible field net/minecraft/Foo bar Lnet/minecraft/Bar;"));
        assertEquals("net.minecraft.Foo", LiveModLoader.tweakerTarget("mutable method net/minecraft/Foo run ()V"));
        assertEquals("net.minecraft.client.renderer.entity.state.EntityRenderState",
                LiveModLoader.tweakerTarget("transitive-inject-interface net/minecraft/client/renderer/entity/state/EntityRenderState com/geckolib/renderer/base/GeoRenderState"));
        assertEquals("com.mojang.renderpearl.api.GpuFormat",
                LiveModLoader.tweakerTarget("extend-enum com/mojang/renderpearl/api/GpuFormat IRIS_RGB565_UNORM"));
        assertEquals("com.example.Enum",
                LiveModLoader.tweakerTarget("transitive-extend-enum com/example/Enum CONSTANT"));
    }

    @Test
    void enumConstantHeuristic() {
        assertTrue(StartupOnly.looksLikeConstant("IRIS_RGB565_UNORM"));
        assertTrue(StartupOnly.looksLikeConstant("A"));
        assertFalse(StartupOnly.looksLikeConstant("fallback"));
        assertFalse(StartupOnly.looksLikeConstant("defaultValue"));
        assertFalse(StartupOnly.looksLikeConstant(""));
    }
}
