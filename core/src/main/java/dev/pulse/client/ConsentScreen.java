package dev.pulse.client;

import java.util.List;
import java.util.function.Consumer;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

import dev.pulse.net.PulsePayloads.ModEntry;

/**
 * Asked once per server and mod set. Mods are programs that run with your permissions, so Pulse never loads a
 * server's mods without the player agreeing to that exact list. Every entry is shown (with its id and a hash
 * prefix); long lists scroll instead of being cut off, and the server name is the connection address rather than
 * a server-controlled MOTD.
 */
public final class ConsentScreen extends Screen {
    private static final int ROW_HEIGHT = 11;
    private static final int LIST_TOP = 66;

    private final String server;
    private final List<ModEntry> mods;
    private final Consumer<Boolean> answer;
    private boolean answered;
    private int scroll;

    public ConsentScreen(String server, List<ModEntry> mods, Consumer<Boolean> answer) {
        super(Component.literal("This server uses mods"));
        this.server = server;
        this.mods = mods;
        this.answer = answer;
    }

    @Override
    protected void init() {
        int cx = width / 2;
        int y = height - 40;
        addRenderableWidget(Button.builder(Component.literal("Load and join"), b -> reply(true)).bounds(cx - 154, y, 150, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> reply(false)).bounds(cx + 4, y, 150, 20).build());
    }

    private int rowsVisible() {
        int listBottom = height - 90;
        return Math.max(1, (listBottom - LIST_TOP) / ROW_HEIGHT);
    }

    private void scrollBy(int delta) {
        scroll = clampScroll(scroll + delta, mods.size(), rowsVisible());
    }

    static int clampScroll(int scroll, int modCount, int rows) {
        int max = Math.max(0, modCount - rows);
        return Math.max(0, Math.min(max, scroll));
    }

    /** SDL scancode (KeyEvent.input(), InputConstants.KEY_*) to a page scroll delta, or NOT_A_SCROLL_KEY. */
    static int scrollDeltaForKey(int key, int page) {
        if (key == InputConstants.KEY_PAGEDOWN || key == InputConstants.KEY_DOWN) return page;
        if (key == InputConstants.KEY_PAGEUP || key == InputConstants.KEY_UP) return -page;
        return NOT_A_SCROLL_KEY;
    }

    static final int NOT_A_SCROLL_KEY = Integer.MIN_VALUE;

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        if (scrollY != 0) {
            scrollBy(scrollY > 0 ? -3 : 3);
            return true;
        }
        return super.mouseScrolled(x, y, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        // KeyEvent.input() is the SDL scancode, which matches InputConstants.KEY_* constants.
        int key = event.input();
        int page = Math.max(1, rowsVisible() - 1);
        int delta = scrollDeltaForKey(key, page);
        if (delta != NOT_A_SCROLL_KEY) {
            scrollBy(delta);
            return true;
        }
        if (key == InputConstants.KEY_HOME) {
            scroll = 0;
            return true;
        }
        if (key == InputConstants.KEY_END) {
            scrollBy(mods.size());
            return true;
        }
        return super.keyPressed(event);
    }

    private void reply(boolean yes) {
        if (answered) return;
        answered = true;
        answer.accept(yes);
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
        g.fill(0, 0, width, height, 0xFF101418);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
        int cx = width / 2;
        g.centeredText(font, fit(server + " wants to load " + mods.size() + " mod" + (mods.size() == 1 ? "" : "s")),
                cx, 18, 0xFFFFFFFF);
        g.centeredText(font, fit("Mods are programs with your permissions: only continue if you trust this server."), cx, 34, 0xFFE0B060);
        g.centeredText(font, fit("Each file is verified against its SHA-256 and then loaded into your running game."), cx, 45, 0xFFE0B060);
        int rows = rowsVisible();
        int max = Math.max(0, mods.size() - rows);
        if (scroll > max) scroll = max;
        int y = LIST_TOP;
        int end = Math.min(mods.size(), scroll + rows);
        for (int i = scroll; i < end; i++) {
            ModEntry m = mods.get(i);
            String hash = m.sha256().substring(0, 12);
            String line = m.id() + "  " + m.name() + " " + m.version() + "  (" + (m.size() / 1024) + " KB)  #" + hash;
            g.centeredText(font, fit(line), cx, y, 0xFFB8C4CF);
            y += ROW_HEIGHT;
        }
        if (mods.size() > rows) {
            g.centeredText(font, fit("Showing " + (scroll + 1) + "-" + end + " of " + mods.size()
                    + " - scroll with the mouse wheel or Page Up/Down"), cx, height - 80, 0xFF7F8C97);
        }
        long total = mods.stream().mapToLong(ModEntry::size).sum();
        g.centeredText(font, fit("Total " + (total / 1024) + " KB across " + mods.size() + " mod"
                + (mods.size() == 1 ? "" : "s")), cx, height - 67, 0xFF7F8C97);
        g.centeredText(font, fit("Full hashes are saved to .pulse/trust.json after you accept."),
                cx, height - 56, 0xFF7F8C97);
        super.extractRenderState(g, mouseX, mouseY, a);
    }

    private String fit(String text) {
        if (font.width(text) <= width - 40) return text;
        return font.plainSubstrByWidth(text, width - 48) + "…";
    }
}
