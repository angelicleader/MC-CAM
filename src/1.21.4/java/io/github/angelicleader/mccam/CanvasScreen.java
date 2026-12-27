package io.github.angelicleader.mccam;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

abstract class CanvasScreen extends Screen {
    private static final ResourceLocation VIEW = ResourceLocation.fromNamespaceAndPath("mccam", "scene");
    private DynamicTexture texture;
    private GuiGraphics graphics;

    CanvasScreen(String title) { super(Component.literal(title)); }

    abstract void paint();
    boolean click(double x, double y, int button) { return false; }
    boolean key(int code, boolean down) { return false; }

    @Override public void renderBackground(GuiGraphics g, int x, int y, float t) {}
    @Override public void render(GuiGraphics g, int x, int y, float t) {
        graphics = g;
        paint();
        super.render(g, x, y, t);
    }
    void fill(int x, int y, int w, int h, int color) { graphics.fill(x, y, x + w, y + h, color); }
    void text(String s, int x, int y, int color) { graphics.drawString(font, s, x, y, color, false); }

    void image(int[] pixels, int w, int h, int x, int y, int width, int height, boolean changed) {
        if (texture == null) {
            texture = new DynamicTexture(w, h, false);
            minecraft.getTextureManager().register(VIEW, texture);
            changed = true;
        }
        if (changed) {
            var target = texture.getPixels();
            for (int i = 0; i < pixels.length; i++) target.setPixel(i % w, i / w, pixels[i]);
            texture.upload();
        }
        graphics.blit(RenderType::guiTextured, VIEW, x, y, 0f, 0f, width, height, w, h, w, h);
    }

    @Override public void removed() {
        if (texture != null) {
            minecraft.getTextureManager().release(VIEW);
            texture = null;
        }
        super.removed();
    }

    @Override public boolean mouseClicked(double x, double y, int b) {
        return click(x, y, b) || super.mouseClicked(x, y, b);
    }
    @Override public boolean keyPressed(int k, int scan, int mods) {
        return key(k, true) || super.keyPressed(k, scan, mods);
    }
    @Override public boolean keyReleased(int k, int scan, int mods) {
        return key(k, false) || super.keyReleased(k, scan, mods);
    }
}
