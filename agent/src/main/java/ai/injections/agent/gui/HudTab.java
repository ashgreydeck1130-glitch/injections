package ai.injections.agent.gui;

import ai.injections.agent.Runtime;
import ai.injections.agent.module.Module;
import ai.injections.agent.module.ModuleManager;
import ai.injections.agent.render.Render2D;

import java.util.List;

/**
 * HUD tab: lists enabled HUD modules with drag handles. Dragging a handle moves that
 * module's anchor live; a dashed selection box marks it while held, and the anchor is
 * persisted on release.
 */
public final class HudTab {
    private static final int ROW_H = 20;
    private static final int TOP_PAD = 4;
    private static final int ROW_STEP = 22;

    private Module dragModule;
    private int dragOffsetX;
    private int dragOffsetY;
    private boolean dragging;
    private int scroll;

    public boolean isDragging() {
        return dragging;
    }

    public void cancel() {
        if (dragging) {
            dragging = false;
            dragModule = null;
            persistIfPossible();
        }
    }

    public void scroll(int delta) {
        ModuleManager manager = Runtime.getModules();
        if (manager == null) {
            return;
        }
        int count = manager.hudModules().size();
        int contentH = manager == null ? 0 : 236;
        int max = Math.max(0, count * ROW_STEP - contentH);
        scroll = Math.max(0, Math.min(max, scroll + delta * ROW_STEP));
    }

    public void render(GuiWindow window, int mouseX, int mouseY, int sw, int sh) {
        ModuleManager manager = Runtime.getModules();
        if (manager == null) {
            return;
        }
        List<Module> enabled = manager.hudModules();
        // Anchor previews on the HUD layer (drawn after the window per ClickGui order).
        for (Module module : enabled) {
            int w = Math.max(12, module.getWidth());
            int h = Math.max(8, module.getHeight());
            boolean selected = dragging && module == dragModule;
            if (selected) {
                Render2D.fillRect(module.getX() - 2, module.getY() - 2, w + 4, h + 4, 0x263DFF8C);
                Render2D.drawDashedRect(module.getX() - 2, module.getY() - 2, w + 4, h + 4, 4f, 3f, 0xFF3DFF8C, 1f);
                Render2D.drawString(module.getName(), module.getX(), Math.max(0, module.getY() - 11), 0xFF3DFF8C, true);
            } else {
                Render2D.drawDashedRect(module.getX() - 1, module.getY() - 1, w + 2, h + 2, 2f, 4f, 0x663DFF8C, 1f);
            }
        }

        // List inside the window content area.
        int cx = window.getContentX();
        int cy = window.getContentY();
        int cw = window.getContentW();
        int ch = window.getContentH();
        int maxScroll = Math.max(0, enabled.size() * ROW_STEP - (ch - TOP_PAD * 2));
        if (scroll > maxScroll) {
            scroll = maxScroll;
        }
        if (enabled.isEmpty()) {
            String msg = "no hud modules enabled";
            Render2D.drawString(msg, cx + (cw - Render2D.stringWidth(msg)) / 2, cy + ch / 2 - 4, 0xFF6C7C7C, false);
            return;
        }
        for (int i = 0; i < enabled.size(); i++) {
            int ry = cy + TOP_PAD + i * ROW_STEP - scroll;
            if (ry < cy || ry + ROW_H > cy + ch + 1) {
                continue;
            }
            Module module = enabled.get(i);
            boolean hovered = mouseX >= cx && mouseX < cx + cw && mouseY >= ry && mouseY < ry + ROW_H;
            boolean active = dragging && module == dragModule;
            int bg = active ? 0x333DFF8C : (hovered ? 0x22FFFFFF : 0x12FFFFFF);
            Render2D.fillRoundedRect(cx, ry, cw, ROW_H, 4f, bg);
            Render2D.drawRoundedOutline(cx, ry, cw, ROW_H, 4f, active ? 0xCC3DFF8C : 0x33FFFFFF, 1f);
            // Six-dot drag handle.
            int gx = cx + 9;
            int gy = ry + ROW_H / 2 - 4;
            int grip = active ? 0xFF3DFF8C : 0xFF8FA09D;
            for (int col = 0; col < 2; col++) {
                for (int row = 0; row < 3; row++) {
                    Render2D.fillRect(gx + col * 4, gy + row * 3, 2, 2, grip);
                }
            }
            int ty = ry + (ROW_H - Render2D.fontHeight()) / 2 + 1;
            Render2D.drawString(module.getName(), cx + 26, ty, 0xFFE4F2EB, true);
            String coords = module.getX() + "," + module.getY();
            Render2D.drawString(coords, cx + cw - 10 - Render2D.stringWidth(coords), ty, 0xFF7E908E, false);
        }
    }

    public void mouseClicked(GuiWindow window, int mouseX, int mouseY, int button) {
        if (button != 0) {
            return;
        }
        ModuleManager manager = Runtime.getModules();
        if (manager == null) {
            return;
        }
        int cx = window.getContentX();
        int cy = window.getContentY();
        int cw = window.getContentW();
        int ch = window.getContentH();
        if (mouseX < cx || mouseX >= cx + cw || mouseY < cy || mouseY >= cy + ch) {
            return;
        }
        List<Module> enabled = manager.hudModules();
        for (int i = 0; i < enabled.size(); i++) {
            int ry = cy + TOP_PAD + i * ROW_STEP - scroll;
            if (mouseY >= ry && mouseY < ry + ROW_H) {
                Module module = enabled.get(i);
                dragModule = module;
                dragOffsetX = mouseX - module.getX();
                dragOffsetY = mouseY - module.getY();
                dragging = true;
                return;
            }
        }
    }

    public void updateDrag(int mouseX, int mouseY, boolean mouseDown, int sw, int sh) {
        if (!dragging || dragModule == null) {
            return;
        }
        if (!mouseDown) {
            dragging = false;
            Module released = dragModule;
            dragModule = null;
            if (released != null) {
                persistIfPossible();
            }
            return;
        }
        int w = Math.max(1, dragModule.getWidth());
        int h = Math.max(1, dragModule.getHeight());
        int nx = clamp(mouseX - dragOffsetX, 0, Math.max(0, sw - w));
        int ny = clamp(mouseY - dragOffsetY, 0, Math.max(0, sh - h));
        dragModule.setPosition(nx, ny);
    }

    private static void persistIfPossible() {
        ModuleManager manager = Runtime.getModules();
        if (manager != null) {
            manager.persist();
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
