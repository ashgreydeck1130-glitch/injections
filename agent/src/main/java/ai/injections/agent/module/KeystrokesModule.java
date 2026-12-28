package ai.injections.agent.module;

import ai.injections.agent.Runtime;
import ai.injections.agent.render.Render2D;

/** W A S D, LMB, RMB, SPACE keystrokes overlay built from 18px rounded cells. */
public final class KeystrokesModule extends Module {
    private static final int CELL_H = 18;
    private static final int GAP = 2;
    private static final int KEY_W = 22;
    private static final int MOUSE_W = 34;
    private static final int SPACE_W = 70;

    public KeystrokesModule(boolean enabled, int x, int y) {
        super("keystrokes", "keystrokes", true, enabled, x, y, 104, 78);
    }

    @Override
    public void onRender() {
        int fw = 0;
        int fh = 0;
        try {
            fw = Render2D.fontHeight();
            fh = fw;
            if (fw <= 0) {
                fw = 9;
                fh = 9;
            }
        } catch (Throwable ignored) {
            fw = 9;
            fh = 9;
        }
        // LMB / RMB above.
        drawCell(0, 0, MOUSE_W, CELL_H, "LMB", Runtime.isMouseButtonDown(0));
        drawCell(MOUSE_W + GAP, 0, MOUSE_W, CELL_H, "RMB", Runtime.isMouseButtonDown(1));
        // WASD cross.
        drawCell(24, CELL_H + GAP, KEY_W, CELL_H, "W", Runtime.isBindingDown("forward", 17));
        int row2 = (CELL_H + GAP) * 2;
        drawCell(0, row2, KEY_W, CELL_H, "A", Runtime.isBindingDown("left", 30));
        drawCell(24, row2, KEY_W, CELL_H, "S", Runtime.isBindingDown("back", 31));
        drawCell(48, row2, KEY_W, CELL_H, "D", Runtime.isBindingDown("right", 32));
        // SPACE below.
        drawCell(0, (CELL_H + GAP) * 3, SPACE_W, CELL_H, "SPACE", Runtime.isBindingDown("jump", 57));
        setSize(SPACE_W, (CELL_H + GAP) * 4 - GAP);
    }

    private void drawCell(int dx, int dy, int w, int h, String label, boolean down) {
        int cx = x + dx;
        int cy = y + dy;
        int fill = down ? 0xE63DFF8C : 0xB8141C1F;
        int outline = down ? 0xFFB8FFD6 : 0x704A5A5C;
        int text = down ? 0xFF07110C : 0xFFDCE8E2;
        Render2D.fillRoundedRect(cx, cy, w, h, 4.0f, fill);
        Render2D.drawRoundedOutline(cx, cy, w, h, 4.0f, outline, 1.0f);
        int tw = Render2D.stringWidth(label);
        int fh = Render2D.fontHeight();
        int tx = cx + (w - tw) / 2;
        int ty = cy + (h - fh) / 2 + 1;
        Render2D.drawString(label, tx, ty, text, false);
    }
}
