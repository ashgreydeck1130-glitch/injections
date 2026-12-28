package ai.injections.agent.gui;

import ai.injections.agent.Runtime;
import ai.injections.agent.module.ModuleManager;
import ai.injections.agent.render.Render2D;
import net.minecraft.client.gui.GuiScreen;

/**
 * In-game ClickGUI. Extends the game's own GuiScreen and is defined by AgentClassLoader,
 * which delegates net.minecraft.* to the game loader and adds bridge overrides resolved by
 * descriptor when the game's method names are obfuscated.
 */
public class ClickGui extends GuiScreen {
    private static final int KEY_ESCAPE = 1;
    private static final int KEY_RSHIFT = 54;

    private final GuiWindow window;
    private final HudTab hudTab;

    public ClickGui() {
        super();
        this.window = new GuiWindow();
        this.hudTab = new HudTab();
    }

    /** Called by Runtime through reflection on the RSHIFT edge. Never opens over another screen. */
    public static void toggle(Object mc) {
        if (mc == null) {
            return;
        }
        Object current = Runtime.getCurrentScreen();
        if (current instanceof ClickGui) {
            Runtime.displayGuiScreen(null);
        } else if (current == null) {
            Runtime.displayGuiScreen(new ClickGui());
        }
    }

    public static void requestClose() {
        Object current = Runtime.getCurrentScreen();
        if (current instanceof ClickGui) {
            Runtime.displayGuiScreen(null);
        }
    }

    @Override
    public void initGui() {
        int sw = Runtime.scaledWidth();
        int sh = Runtime.scaledHeight();
        ModuleManager manager = Runtime.getModules();
        int px = manager == null ? ModuleManager.NO_WINDOW_POSITION : manager.getWindowX();
        int py = manager == null ? ModuleManager.NO_WINDOW_POSITION : manager.getWindowY();
        window.seed(px, py, sw, sh);
        hudTab.cancel();
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        boolean mouseDown = Runtime.isMouseButtonDown(0);
        int sw = Runtime.scaledWidth();
        int sh = Runtime.scaledHeight();
        window.updateDrag(mouseX, mouseY, mouseDown, sw, sh);
        if (window.isHudTab()) {
            hudTab.updateDrag(mouseX, mouseY, mouseDown, sw, sh);
        }
        boolean pushed = false;
        try {
            pushed = Render2D.beginOverlay();
            if (!pushed) {
                return;
            }
            // Dim full-screen backdrop; the world keeps rendering behind it.
            Render2D.fillRect(0, 0, sw, sh, 0x99000000);
            window.render(mouseX, mouseY, sw, sh);
            if (window.isHudTab()) {
                hudTab.render(window, mouseX, mouseY, sw, sh);
            }
        } catch (Throwable t) {
            Runtime.logOnce("clickgui.render", t);
        } finally {
            if (pushed) {
                Render2D.endOverlay();
            }
        }
    }

    @Override
    public void keyTyped(char typedChar, int keyCode) {
        if (keyCode == KEY_ESCAPE || keyCode == KEY_RSHIFT) {
            requestClose();
        }
    }

    @Override
    public void mouseClicked(int mouseX, int mouseY, int mouseButton) {
        if (mouseButton != 0) {
            return;
        }
        window.mouseClicked(mouseX, mouseY, mouseButton);
        if (window.isHudTab()) {
            hudTab.mouseClicked(window, mouseX, mouseY, mouseButton);
        }
    }

    @Override
    public void updateScreen() {
        // Drag release is handled in drawScreen so releasing outside the window still ends a drag.
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int wheel = Runtime.mouseWheel();
        if (wheel == 0) {
            return;
        }
        int delta = wheel > 0 ? -1 : 1;
        if (window.isModulesTab()) {
            window.scroll(delta);
        } else {
            hudTab.scroll(delta);
        }
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    public GuiWindow getWindow() {
        return window;
    }
}
