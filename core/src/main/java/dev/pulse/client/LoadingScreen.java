package dev.pulse.client;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** "Loading content" screen shown while the server's mods are downloaded and loaded. It can be cancelled. */
public final class LoadingScreen extends Screen {
    private final String server;
    private volatile String stage = "Preparing";
    private volatile float progress;
    private final List<String> lines = new ArrayList<>();
    private Runnable cancelAction;
    private boolean cancelRequested;

    public LoadingScreen(String server) {
        super(Component.literal("Loading content"));
        this.server = server;
    }

    public void setCancelAction(Runnable cancelAction) {
        this.cancelAction = cancelAction;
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

    private void cancel() {
        if (cancelRequested) return;
        cancelRequested = true;
        Runnable action = cancelAction;
        if (action != null) action.run();
    }

    @Override
    protected void init() {
        if (cancelAction != null) {
            int cx = width / 2;
            addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> cancel())
                    .bounds(cx - 50, height - 34, 100, 20).build());
        }
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return cancelAction != null;
    }

    @Override
    public void onClose() {
        cancel();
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
        g.centeredText(font, fit("Joining " + server), cx, y, 0xFFFFFFFF);
        g.centeredText(font, fit(stage), cx, y + 16, 0xFFB8C4CF);

        int barW = Math.min(300, width - 40);
        int x0 = cx - barW / 2;
        int by = y + 34;
        g.fill(x0, by, x0 + barW, by + 6, 0xFF2A323A);
        g.fill(x0, by, x0 + (int) (barW * progress), by + 6, 0xFF4FC3F7);

        int ly = by + 18;
        synchronized (lines) {
            for (String line : lines) {
                g.centeredText(font, fit(line), cx, ly, 0xFF7F8C97);
                ly += 11;
            }
        }
        if (cancelAction != null) {
            g.centeredText(font, fit("Esc or Cancel stops waiting"), cx, height - 50, 0xFF7F8C97);
        }
    }

    private String fit(String text) {
        if (font.width(text) <= width - 40) return text;
        return font.plainSubstrByWidth(text, width - 48) + "…";
    }
}
