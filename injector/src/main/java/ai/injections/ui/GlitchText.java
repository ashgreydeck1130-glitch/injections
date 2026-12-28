package ai.injections.ui;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Shape;
import java.util.Random;

/** Deterministic chromatic glitch renderer for the INJECTIONS wordmark. */
public final class GlitchText {
    private static final long PERIOD_MS = 1650L;
    private static final long BURST_MS = 130L;

    private GlitchText() {
    }

    public static void paint(Graphics2D g, String text, int x, int y, Font font, long nowNanos, Color base) {
        Theme.aa(g);
        g.setFont(font);
        FontMetrics fm = g.getFontMetrics(font);
        long nowMs = nowNanos / 1_000_000L;
        long phase = nowMs % PERIOD_MS;
        boolean glitching = phase < BURST_MS;
        int width = fm.stringWidth(text);
        int height = fm.getHeight();

        // A faint permanent chromatic fringe keeps the mark alive between bursts.
        g.setColor(Theme.alpha(Theme.CYAN, 46));
        g.drawString(text, x - 1, y);
        g.setColor(Theme.alpha(Theme.MAGENTA, 46));
        g.drawString(text, x + 1, y);
        g.setColor(base);
        g.drawString(text, x, y);

        if (!glitching) {
            return;
        }

        Random random = new Random(nowMs / 28L * 31L + 0x5EEDL);
        Graphics2D ghost = (Graphics2D) g.create();
        try {
            ghost.setFont(font);
            ghost.setColor(Theme.alpha(Theme.CYAN, 190));
            ghost.drawString(text, x - 2 - random.nextInt(2), y + random.nextInt(2));
            ghost.setColor(Theme.alpha(Theme.MAGENTA, 190));
            ghost.drawString(text, x + 2 + random.nextInt(2), y - random.nextInt(2));

            Shape oldClip = ghost.getClip();
            int bands = 4 + random.nextInt(3);
            for (int i = 0; i < bands; i++) {
                int bandY = y - fm.getAscent() + random.nextInt(Math.max(1, height));
                int bandH = 2 + random.nextInt(4);
                int shift = random.nextBoolean() ? 3 + random.nextInt(6) : -3 - random.nextInt(6);
                ghost.setClip(new Rectangle(x - 8, bandY, width + 16, bandH));
                ghost.setColor(random.nextBoolean() ? Theme.TEXT : Theme.GREEN);
                ghost.drawString(text, x + shift, y);
            }
            ghost.setClip(oldClip);
            if (random.nextInt(3) == 0) {
                int barY = y - fm.getAscent() + random.nextInt(Math.max(1, height));
                ghost.setColor(Theme.alpha(Theme.GREEN, 40));
                ghost.fillRect(x - 4, barY, width + 8, 1);
            }
        } finally {
            ghost.dispose();
        }
    }
}
