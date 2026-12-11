package dev.pulse.client;

import java.util.List;
import java.util.function.Consumer;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import dev.pulse.net.PulsePayloads.ModEntry;

/**
 * Asked once per server and mod set. Mods are programs that run with your permissions, so Pulse never loads a
 * server's mods without the player agreeing to that exact list (identified by file hash).
 */
public final class ConsentScreen extends Screen {
    private final String server;
    private final List<ModEntry> mods;
    private final Consumer<Boolean> answer;
    private boolean answered;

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
        g.centeredText(font, fit(server + " needs " + mods.size() + " mod" + (mods.size() == 1 ? "" : "s")), cx, 20, 0xFFFFFFFF);
        g.centeredText(font, "Mods are programs: only continue if you trust this server.", cx, 36, 0xFFE0B060);
        g.centeredText(font, "They will be downloaded and loaded into your running game.", cx, 47, 0xFFE0B060);
        int y = 66;
        for (ModEntry m : mods) {
            if (y > height - 70) {
                g.centeredText(font, "...", cx, y, 0xFF7F8C97);
                break;
            }
            g.centeredText(font, fit(m.name() + "  " + m.version() + "  (" + (m.size() / 1024) + " KB)"), cx, y, 0xFFB8C4CF);
            y += 11;
        }
        long total = mods.stream().mapToLong(ModEntry::size).sum();
        g.centeredText(font, "Total " + (total / 1024) + " KB", cx, height - 56, 0xFF7F8C97);
        super.extractRenderState(g, mouseX, mouseY, a);
    }

    private String fit(String text) {
        if (font.width(text) <= width - 40) return text;
        return font.plainSubstrByWidth(text, width - 48) + "…";
    }
}
