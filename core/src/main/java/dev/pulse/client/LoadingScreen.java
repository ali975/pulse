package dev.pulse.client;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** "Loading content" screen shown while the server's mods are downloaded and loaded. */
public final class LoadingScreen extends Screen {
    private final String server;
    private volatile String stage = "Preparing";
    private volatile float progress;
    private final List<String> lines = new ArrayList<>();

    public LoadingScreen(String server) {
        super(Component.literal("Loading content"));
        this.server = server;
    }

    public void stage(String stage, float progress) {
        this.stage = stage;
        this.progress = Math.max(0, Math.min(1, progress));
    }

    public void line(String text) {
        synchronized (lines) {
            lines.add(text);
            if (lines.size() > 8) lines.removeFirst();
        }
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
        super.extractRenderState(g, mouseX, mouseY, a);
        int cx = width / 2;
        int y = height / 2 - 50;
        g.centeredText(font, "Joining " + server, cx, y, 0xFFFFFFFF);
        g.centeredText(font, stage, cx, y + 16, 0xFFB8C4CF);

        int barW = Math.min(300, width - 40);
        int x0 = cx - barW / 2;
        int by = y + 34;
        g.fill(x0, by, x0 + barW, by + 6, 0xFF2A323A);
        g.fill(x0, by, x0 + (int) (barW * progress), by + 6, 0xFF4FC3F7);

        int ly = by + 18;
        synchronized (lines) {
            for (String line : lines) {
                g.centeredText(font, line, cx, ly, 0xFF7F8C97);
                ly += 11;
            }
        }
    }
}
