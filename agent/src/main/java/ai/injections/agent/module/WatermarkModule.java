package ai.injections.agent.module;

import ai.injections.agent.Runtime;
import ai.injections.agent.render.Render2D;

/** "injections" in neon green with a dim version, drawn in the game font. */
public final class WatermarkModule extends Module {
    public WatermarkModule(boolean enabled, int x, int y) {
        super("watermark", "watermark", true, enabled, x, y, 110, 10);
    }

    @Override
    public void onRender() {
        String brand = "injections";
        String version = " " + Runtime.VERSION;
        Render2D.drawString(brand, x, y, 0xFF3DFF8C, true);
        int offset = Render2D.stringWidth(brand);
        Render2D.drawString(version, x + offset, y, 0x8899AAAA, false);
        setSize(offset + Render2D.stringWidth(version), Render2D.fontHeight());
    }
}
