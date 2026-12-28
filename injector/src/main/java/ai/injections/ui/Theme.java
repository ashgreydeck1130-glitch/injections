package ai.injections.ui;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;

/** Colours and fonts shared by the injector menu. */
public final class Theme {
    public static final Color BG = new Color(10, 14, 16, 244);
    public static final Color BG_BOTTOM = new Color(6, 9, 11, 244);
    public static final Color FIELD = new Color(20, 27, 30, 235);
    public static final Color FIELD_BORDER = new Color(54, 68, 68, 220);
    public static final Color CONSOLE_BG = new Color(6, 9, 11, 235);
    public static final Color GREEN = new Color(61, 255, 140);
    public static final Color GREEN_SOFT = new Color(61, 255, 140, 42);
    public static final Color AMBER = new Color(255, 184, 76);
    public static final Color RED = new Color(255, 86, 94);
    public static final Color GREY = new Color(130, 142, 144);
    public static final Color DIM = new Color(86, 100, 102);
    public static final Color TEXT = new Color(226, 238, 232);
    public static final Color CYAN = new Color(80, 225, 255);
    public static final Color MAGENTA = new Color(255, 82, 178);

    private Theme() {
    }

    public static Font mono(int style, int size) {
        return new Font(Font.MONOSPACED, style, size);
    }

    public static Color alpha(Color color, int alpha) {
        int a = Math.max(0, Math.min(255, alpha));
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), a);
    }

    public static Color mix(Color a, Color b, float amount) {
        float t = Math.max(0f, Math.min(1f, amount));
        return new Color(
                Math.round(a.getRed() + (b.getRed() - a.getRed()) * t),
                Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t),
                Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t),
                Math.round(a.getAlpha() + (b.getAlpha() - a.getAlpha()) * t));
    }

    public static void aa(Graphics2D g) {
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(java.awt.RenderingHints.KEY_STROKE_CONTROL, java.awt.RenderingHints.VALUE_STROKE_PURE);
    }

    public static Color tagColor(String tag) {
        String t = tag == null ? "" : tag.trim();
        if (t.startsWith("[") && t.endsWith("]") && t.length() > 2) {
            t = t.substring(1, t.length() - 1);
        }
        if ("+".equals(t) || ">".equals(t)) {
            return GREEN;
        }
        if ("!".equals(t)) {
            return AMBER;
        }
        if ("x".equals(t) || "X".equals(t)) {
            return RED;
        }
        if ("*".equals(t)) {
            return DIM;
        }
        return GREY;
    }
}
