package io.github.angelicleader.mccam;

import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

abstract class Panel extends CanvasScreen {
    static final int PAPER = 0xffeef4ff, MUTED = 0xffacb9ce, ACCENT = 0xff58e4c5;
    Panel(String title) { super(title); }
    Button button(int x, int y, int w, String title, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(title), b -> action.run())
                .bounds(x, y, w, 20).build());
    }
    void center(String s, int y, int color) { text(s, (width - font.width(s)) / 2, y, color); }
    void background() {
        fill(0, 0, width, height, 0xee0c1422);
        fill(0, 0, width, 2, ACCENT);
    }
}
