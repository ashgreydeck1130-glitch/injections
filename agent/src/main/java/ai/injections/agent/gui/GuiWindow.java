package ai.injections.agent.gui;

import ai.injections.agent.Runtime;
import ai.injections.agent.module.Module;
import ai.injections.agent.module.ModuleManager;
import ai.injections.agent.render.Render2D;

import java.util.ArrayList;
import java.util.List;

/**
 * 260x300 dark glass window with the green "injections" header, close glyph and two tabs:
 * MODULES (scrollable ModuleButton list) and HUD (drawn by HudTab after the window).
 */
public final class GuiWindow {
    public static final int WIDTH = 260;
    public static final int HEIGHT = 300;
    private static final int HEADER_H = 28;
    private static final int TAB_H = 24;
    private static final int CONTENT_TOP = HEADER_H + TAB_H + 4;
    private static final int CONTENT_PAD = 8;
    private static final int TAB_MODULES = 0;
    private static final int TAB_HUD = 1;

    private int x;
    private int y;
    private int activeTab = TAB_MODULES;
    private int scrollOffset;
    private final List<ModuleButton> buttons = new ArrayList<ModuleButton>();

    private boolean dragging;
    private int dragOffsetX;
    private int dragOffsetY;

    public GuiWindow() {
        seed(ModuleManager.NO_WINDOW_POSITION, ModuleManager.NO_WINDOW_POSITION, 854, 480);
    }

    public void seed(int px, int py, int sw, int sh) {
        if (px == ModuleManager.NO_WINDOW_POSITION || py == ModuleManager.NO_WINDOW_POSITION) {
            x = Math.max(0, (sw - WIDTH) / 2);
            y = Math.max(0, (sh - HEIGHT) / 2);
        } else {
            x = px;
            y = py;
        }
        clamp(sw, sh);
        rebuildButtons();
    }

    public int getX() {
        return x;
    }

    public int getY() {
        return y;
    }

    public int getContentX() {
        return x + CONTENT_PAD;
    }

    public int getContentY() {
        return y + CONTENT_TOP;
    }

    public int getContentW() {
        return WIDTH - CONTENT_PAD * 2;
    }

    public int getContentH() {
        return HEIGHT - CONTENT_TOP - CONTENT_PAD;
    }

    public boolean isModulesTab() {
        return activeTab == TAB_MODULES;
    }

    public boolean isHudTab() {
        return activeTab == TAB_HUD;
    }

    private void clamp(int sw, int sh) {
        x = Math.max(0, Math.min(Math.max(0, sw - WIDTH), x));
        y = Math.max(0, Math.min(Math.max(0, sh - HEIGHT), y));
    }

    private void rebuildButtons() {
        buttons.clear();
        ModuleManager manager = Runtime.getModules();
        if (manager == null) {
            return;
        }
        for (Module module : manager.all()) {
            buttons.add(new ModuleButton(module));
        }
    }

    public void render(int mouseX, int mouseY, int sw, int sh) {
        if (buttons.isEmpty()) {
            rebuildButtons();
        }
        clamp(sw, sh);
        // Window shell.
        Render2D.fillRoundedRect(x, y, WIDTH, HEIGHT, 9f, 0xE8121719);
        Render2D.drawRoundedOutline(x + 0.5f, y + 0.5f, WIDTH - 1, HEIGHT - 1, 9f, 0x883DFF8C, 1f);
        // Header bar.
        Render2D.fillRoundedRect(x + 1, y + 1, WIDTH - 2, HEADER_H, 8f, 0xFF182124);
        Render2D.fillRect(x + 1, y + HEADER_H - 1, WIDTH - 2, 1, 0x553DFF8C);
        int titleY = y + (HEADER_H - Render2D.fontHeight()) / 2 + 2;
        Render2D.drawString("injections", x + 12, titleY, 0xFF3DFF8C, true);
        Render2D.drawString(Runtime.VERSION, x + 12 + Render2D.stringWidth("injections") + 6, titleY + 1, 0x887E908E, false);

        // Close glyph.
        int closeX = x + WIDTH - 22;
        int closeY = y + 5;
        boolean closeHover = mouseX >= closeX && mouseX < closeX + 18 && mouseY >= closeY && mouseY < closeY + 18;
        if (closeHover) {
            Render2D.fillRoundedRect(closeX, closeY, 18, 18, 4f, 0x44FF565E);
        }
        Render2D.drawString("x", closeX + 6, closeY + 4, closeHover ? 0xFFFF6E75 : 0xFFB8C8C4, true);
        // Subtle ASCII-style close division under the header is handled by the glyph.

        // Tabs.
        int tabY = y + HEADER_H;
        int modulesX = x + 12;
        int hudX = modulesX + Render2D.stringWidth("MODULES") + 22;
        drawTab("MODULES", modulesX, tabY, activeTab == TAB_MODULES, mouseX, mouseY);
        drawTab("HUD", hudX, tabY, activeTab == TAB_HUD, mouseX, mouseY);

        if (activeTab == TAB_MODULES) {
            renderModules(mouseX, mouseY);
        }
    }

    private void drawTab(String label, int tx, int tabY, boolean active, int mouseX, int mouseY) {
        int tw = Render2D.stringWidth(label);
        int ty = tabY + (TAB_H - Render2D.fontHeight()) / 2 + 1;
        Render2D.drawString(label, tx, ty, active ? 0xFF3DFF8C : 0xFF8EA09C, true);
        if (active) {
            Render2D.fillRect(tx, tabY + TAB_H - 3, tw, 2, 0xFF3DFF8C);
        }
    }

    private void renderModules(int mouseX, int mouseY) {
        int cx = getContentX();
        int cy = getContentY();
        int cw = getContentW();
        int ch = getContentH();
        int total = buttons.size() * ModuleButton.ROW_STEP;
        int maxScroll = Math.max(0, total - ch);
        scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset));
        for (int i = 0; i < buttons.size(); i++) {
            int ry = cy + i * ModuleButton.ROW_STEP - scrollOffset;
            ModuleButton button = buttons.get(i);
            button.layout(cx, ry, cw);
            if (ry + ModuleButton.HEIGHT <= cy || ry >= cy + ch) {
                continue;
            }
            // Skip partially clipped rows so nothing bleeds into the tab strip or border.
            if (ry < cy || ry + ModuleButton.HEIGHT > cy + ch) {
                continue;
            }
            button.render(mouseX, mouseY);
        }
        if (maxScroll > 0) {
            // Thin scroll indicator on the right edge.
            int trackH = ch;
            int thumbH = Math.max(16, trackH * ch / Math.max(ch, total));
            int thumbY = cy + (int) ((long) scrollOffset * (trackH - thumbH) / Math.max(1, maxScroll));
            Render2D.fillRoundedRect(x + WIDTH - 6, thumbY, 2, thumbH, 1f, 0x663DFF8C);
        }
    }

    public void scroll(int delta) {
        ModuleManager manager = Runtime.getModules();
        int count = manager == null ? 0 : manager.all().size();
        int ch = getContentH();
        int maxScroll = Math.max(0, count * ModuleButton.ROW_STEP - ch);
        scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset + delta * ModuleButton.ROW_STEP));
    }

    public void mouseClicked(int mouseX, int mouseY, int button) {
        if (button != 0) {
            return;
        }
        if (buttons.isEmpty()) {
            rebuildButtons();
        }
        // Close glyph.
        int closeX = x + WIDTH - 22;
        int closeY = y + 5;
        if (mouseX >= closeX && mouseX < closeX + 18 && mouseY >= closeY && mouseY < closeY + 18) {
            ClickGui.requestClose();
            return;
        }
        // Tabs.
        int tabY = y + HEADER_H;
        int modulesX = x + 12;
        int modulesW = Render2D.stringWidth("MODULES");
        int hudX = modulesX + modulesW + 22;
        int hudW = Render2D.stringWidth("HUD");
        if (mouseY >= tabY && mouseY < tabY + TAB_H) {
            if (mouseX >= modulesX - 4 && mouseX < modulesX + modulesW + 6) {
                activeTab = TAB_MODULES;
                dragging = false;
                return;
            }
            if (mouseX >= hudX - 4 && mouseX < hudX + hudW + 6) {
                activeTab = TAB_HUD;
                dragging = false;
                return;
            }
        }
        // Header drag.
        if (mouseY >= y && mouseY < y + HEADER_H && mouseX >= x && mouseX < x + WIDTH) {
            dragging = true;
            dragOffsetX = mouseX - x;
            dragOffsetY = mouseY - y;
            return;
        }
        // Module rows.
        if (activeTab == TAB_MODULES) {
            int cx = getContentX();
            int cy = getContentY();
            int cw = getContentW();
            int ch = getContentH();
            if (mouseX < cx || mouseX >= cx + cw || mouseY < cy || mouseY >= cy + ch) {
                return;
            }
            for (ModuleButton row : buttons) {
                if (row.contains(mouseX, mouseY)) {
                    row.click();
                    // Repaint immediately on the next frame; rows read live module state.
                    rebuildButtons();
                    return;
                }
            }
        }
    }

    public void updateDrag(int mouseX, int mouseY, boolean mouseDown, int sw, int sh) {
        if (!dragging) {
            return;
        }
        if (!mouseDown) {
            dragging = false;
            ModuleManager manager = Runtime.getModules();
            if (manager != null) {
                manager.saveWindowPosition(x, y);
            }
            return;
        }
        x = dragOffsetX >= 0 ? mouseX - dragOffsetX : x;
        y = mouseY - dragOffsetY;
        clamp(sw, sh);
    }
}
