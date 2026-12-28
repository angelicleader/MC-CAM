package io.github.angelicleader.mccam;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

abstract class CanvasScreen extends Screen {
    private static final Identifier VIEW = Identifier.fromNamespaceAndPath("mccam", "scene");
    private DynamicTexture texture;
    private GuiGraphicsExtractor graphics;

    CanvasScreen(String title) { super(Component.literal(title)); }

    int mx,my;
    abstract void paint();
    abstract void controls();
    void field(net.minecraft.client.gui.components.EditBox edit) { edit.extractRenderState(graphics,mx,my,0); }
    boolean drag(double x,double y,int b,double dx,double dy) { return false; }
    boolean release(double x,double y,int b) { return false; }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical) {
        return scroll(x,y,vertical) || super.mouseScrolled(x,y,horizontal,vertical);
    }
    boolean scroll(double x,double y,double delta) { return false; }
    @Override public boolean mouseDragged(MouseButtonEvent e,double dx,double dy) {
        return drag(e.x(),e.y(),e.button(),dx,dy) || super.mouseDragged(e,dx,dy);
    }
    @Override public boolean mouseReleased(MouseButtonEvent e) {
        return release(e.x(),e.y(),e.button()) || super.mouseReleased(e);
    }
    boolean click(double x, double y, int button) { return false; }
    boolean key(int code, boolean down) { return false; }

    @Override public void extractBackground(GuiGraphicsExtractor g, int x, int y, float t) {}
    @Override public void extractRenderState(GuiGraphicsExtractor g, int x, int y, float t) {
        graphics = g; mx=x; my=y;
        paint();
        controls();
    }
    void fill(int x, int y, int w, int h, int color) { graphics.fill(x, y, x + w, y + h, color); }
    void text(String s, int x, int y, int color) { graphics.text(font, s, x, y, color, false); }

    void styled(net.minecraft.network.chat.Component text,int x,int y) { graphics.text(font,text,x,y,0xffffffff,true); }
    void styled(net.minecraft.util.FormattedCharSequence text,int x,int y) { graphics.text(font,text,x,y,0xffffffff,true); }

    void image(int[] pixels, int w, int h, int x, int y, int width, int height, boolean changed) {
        if (texture != null && (texture.getPixels().getWidth()!=w || texture.getPixels().getHeight()!=h)) {
            minecraft.getTextureManager().release(VIEW); texture=null;
        }
        if (texture == null) {
            texture = new DynamicTexture(() -> "MC-CAM", w, h, false);
            minecraft.getTextureManager().register(VIEW, texture);
            changed = true;
        }
        if (changed) {
            var target = texture.getPixels();
            for (int i = 0; i < pixels.length; i++) target.setPixel(i % w, i / w, pixels[i]);
            texture.upload();
        }
        graphics.blit(RenderPipelines.GUI_TEXTURED, VIEW, x, y, 0f, 0f, width, height, w, h, w, h);
    }

    @Override public void removed() {
        if (texture != null) {
            minecraft.getTextureManager().release(VIEW);
            texture = null;
        }
        super.removed();
    }

    @Override public boolean mouseClicked(MouseButtonEvent e, boolean twice) {
        return click(e.x(), e.y(), e.button()) || super.mouseClicked(e, twice);
    }
    @Override public boolean keyPressed(KeyEvent e) {
        return key(e.key(), true) || super.keyPressed(e);
    }
    @Override public boolean keyReleased(KeyEvent e) {
        return key(e.key(), false) || super.keyReleased(e);
    }
}
