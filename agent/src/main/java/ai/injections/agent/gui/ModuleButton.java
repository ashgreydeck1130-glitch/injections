package ai.injections.agent.gui;

import ai.injections.agent.module.Module;
import ai.injections.agent.render.Render2D;

/** One module row: name on the left, 28x12 pill toggle on the right; the whole row toggles. */
public final class ModuleButton {
    public static final int HEIGHT = 20;
    public static final int ROW_STEP = 22;
    private static final int PILL_W = 28;
    private static final int PILL_H = 12;

    private final Module module;
    private int x;
    private int y;
    private int width;

    public ModuleButton(Module module) {
        this.module = module;
    }

    public Module getModule() {
        return module;
    }

    public void layout(int x, int y, int width) {
        this.x = x;
        this.y = y;
        this.width = width;
    }

    public boolean contains(int mouseX, int mouseY) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + HEIGHT;
    }

    public void render(int mouseX, int mouseY) {
        boolean hovered = contains(mouseX, mouseY);
        boolean on = module.isEnabled();
        if (hovered) {
            Render2D.fillRoundedRect(x, y, width, HEIGHT, 4f, 0x1EFFFFFF);
        } else {
            Render2D.fillRoundedRect(x, y, width, HEIGHT, 4f, 0x12FFFFFF);
        }
        int nameColor = on ? 0xFFE9FFF1 : 0xFF9FAEAB;
        int ty = y + (HEIGHT - Render2D.fontHeight()) / 2 + 1;
        Render2D.drawString(module.getName(), x + 10, ty, nameColor, true);

        int px = x + width - 10 - PILL_W;
        int py = y + (HEIGHT - PILL_H) / 2;
        Render2D.fillRoundedRect(px, py, PILL_W, PILL_H, PILL_H / 2f, on ? 0xFF3DFF8C : 0xFF3A4548);
        int knobX = on ? px + PILL_W - 2 - 8 : px + 2;
        Render2D.fillRoundedRect(knobX, py + 2, 8, 8, 4f, on ? 0xFF08140E : 0xFFAAB6B8);
    }

    public void click() {
        ModuleManagerAccess.toggle(module.getId());
    }

    /** Keeps ModuleButton free of a compile-time dependency on the manager instance. */
    private static final class ModuleManagerAccess {
        static void toggle(String id) {
            ai.injections.agent.module.ModuleManager manager = ai.injections.agent.Runtime.getModules();
            if (manager != null) {
                manager.toggle(id);
            }
        }
    }
}
