package io.github.angelicleader.mccam;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import java.util.*;

/** ReplayMod-inspired dark translucent overlay base panel. */
abstract class Panel extends CanvasScreen {
    static final int PAPER = 0xfff5f7fa,
            MUTED = 0xffa6b0bf,
            ACCENT = 0xff42d4f5,
            GOLD = 0xffffc947,
            RED = 0xffe84848,
            GREEN = 0xff45c97a,
            GLASS = 0xb80e1016,
            PANEL = 0xe012151c,
            BORDER = 0x48ffffff,
            LINE = 0x30ffffff,
            SOFT = 0x9c1e222b,
            HOVER = 0xcc303645,
            INK = 0xff090b0f;

    private final Set<Button> strong = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Button> danger = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Button> activeTab = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<Button, String> hints = new WeakHashMap<>();

    Panel(String title) { super(title); }

    Button button(int x, int y, int w, String name, Runnable action) {
        return button(x, y, w, 18, name, action);
    }

    Button button(int x, int y, int w, int h, String name, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(name), b -> action.run()).bounds(x, y, w, h).build());
    }

    Button primary(Button b) { strong.add(b); return b; }
    Button record(Button b) { danger.add(b); return b; }
    Button tab(Button b, boolean selected) { if (selected) activeTab.add(b); return b; }
    Button hint(Button b, String label) { hints.put(b, label); return b; }

    void center(String s, int y, int color) { centered(s, width / 2, y, color); }
    void centered(String s, int x, int y, int color) { text(s, x - font.width(s) / 2, y, color); }
    void line(int x, int y, int w, int color) { fill(x, y, w, 1, color); }

    void box(int x, int y, int w, int h, int bg, int border) {
        fill(x, y, w, h, bg);
        line(x, y, w, border);
        line(x, y + h - 1, w, border);
        fill(x, y + 1, 1, Math.max(0, h - 2), border);
        fill(x + w - 1, y + 1, 1, Math.max(0, h - 2), border);
    }

    String fit(String s, int w) {
        if (w <= 4) return "";
        return font.width(s) > w ? font.plainSubstrByWidth(s, Math.max(1, w - 7)) + "…" : s;
    }

    void background() {
        fill(0, 0, width, height, 0x99080a0f);
    }

    void brand(int x, int y) {
        fill(x, y, 12, 10, RED);
        fill(x + 4, y + 2, 4, 6, PAPER);
        text("MC-CAM", x + 16, y + 1, PAPER);
    }

    @Override void controls() {
        String help = null;
        for (var child : children()) {
            if (child instanceof EditBox e) {
                field(e);
                continue;
            }
            if (!(child instanceof Button b) || !b.visible) continue;
            int x = b.getX(), y = b.getY(), w = b.getWidth(), h = b.getHeight();
            boolean hot = b.isMouseOver(mx, my);
            boolean isPrimary = strong.contains(b);
            boolean isDanger = danger.contains(b);
            boolean selected = activeTab.contains(b);
            if (hot && hints.containsKey(b)) help = hints.get(b);

            int bg, edge, fg;
            if (!b.active) {
                bg = 0x6014171d;
                edge = 0x22ffffff;
                fg = 0xff6e7685;
            } else if (isDanger) {
                bg = hot ? 0xffff5c5c : RED;
                edge = 0x90ffffff;
                fg = PAPER;
            } else if (isPrimary) {
                bg = hot ? 0xff7ae5ff : ACCENT;
                edge = 0x90ffffff;
                fg = INK;
            } else if (selected) {
                bg = hot ? 0xcc204857 : 0xb81a3845;
                edge = ACCENT;
                fg = ACCENT;
            } else {
                bg = hot ? HOVER : SOFT;
                edge = hot ? 0x80ffffff : BORDER;
                fg = PAPER;
            }
            box(x, y, w, h, bg, edge);
            if (b.isFocused() && !hot) line(x + 1, y + h - 2, Math.max(0, w - 2), ACCENT);
            String label = fit(b.getMessage().getString(), w - 6);
            centered(label, x + w / 2, y + (h - 7) / 2, fg);
        }
        if (help != null) {
            String label = fit(help, width - 20);
            int w = font.width(label) + 10;
            int x = Math.clamp(mx - w / 2, 4, Math.max(4, width - w - 4));
            int y = my > 34 ? my - 19 : my + 14;
            box(x, y, w, 15, 0xe60a0c12, BORDER);
            text(label, x + 5, y + 4, PAPER);
        }
    }
}
