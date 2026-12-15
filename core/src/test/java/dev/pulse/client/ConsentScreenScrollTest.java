package dev.pulse.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.platform.InputConstants;

import org.junit.jupiter.api.Test;

class ConsentScreenScrollTest {
    @Test
    void scancodeMappingAndClamping() {
        // KeyEvent.input() is the SDL scancode; these are the constants the game itself uses.
        assertEquals(28, ConsentScreen.scrollDeltaForKey(InputConstants.KEY_PAGEDOWN, 28));
        assertEquals(28, ConsentScreen.scrollDeltaForKey(InputConstants.KEY_DOWN, 28));
        assertEquals(-28, ConsentScreen.scrollDeltaForKey(InputConstants.KEY_PAGEUP, 28));
        assertEquals(-28, ConsentScreen.scrollDeltaForKey(InputConstants.KEY_UP, 28));
        assertEquals(ConsentScreen.NOT_A_SCROLL_KEY, ConsentScreen.scrollDeltaForKey(InputConstants.KEY_HOME, 28));
        // A wrong key representation must not be mistaken for a scroll key.
        assertEquals(ConsentScreen.NOT_A_SCROLL_KEY, ConsentScreen.scrollDeltaForKey(1073741902, 28));

        int rows = 28;
        assertEquals(0, ConsentScreen.clampScroll(-5, 60, rows));
        assertEquals(32, ConsentScreen.clampScroll(100, 60, rows), "clamps to modCount - rows");
        assertEquals(10, ConsentScreen.clampScroll(10, 60, rows));
        assertEquals(0, ConsentScreen.clampScroll(5, 3, rows), "fewer mods than rows never scroll");
        assertTrue(ConsentScreen.clampScroll(0, 60, rows) == 0);
    }
}
