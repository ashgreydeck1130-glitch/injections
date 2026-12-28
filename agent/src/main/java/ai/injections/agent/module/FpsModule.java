package ai.injections.agent.module;

import ai.injections.agent.Runtime;
import ai.injections.agent.render.Render2D;

import java.util.ArrayDeque;

/** Minecraft debug FPS with 500 ms smoothing. */
public final class FpsModule extends Module {
    private static final long WINDOW_NANOS = 500_000_000L;
    private final ArrayDeque<long[]> samples = new ArrayDeque<long[]>();

    public FpsModule(boolean enabled, int x, int y) {
        super("fps", "fps", true, enabled, x, y, 44, 10);
    }

    @Override
    public void onRender() {
        int raw = Runtime.getDebugFps();
        long now = System.nanoTime();
        synchronized (samples) {
            samples.addLast(new long[]{now, Math.max(0, raw)});
            while (!samples.isEmpty() && now - samples.peekFirst()[0] > WINDOW_NANOS) {
                samples.removeFirst();
            }
        }
        int total = 0;
        int count = 0;
        synchronized (samples) {
            for (long[] sample : samples) {
                total += (int) sample[1];
                count++;
            }
        }
        int smoothed = count == 0 ? 0 : (int) Math.round(total / (double) count);
        String text = smoothed + " fps";
        Render2D.drawString(text, x, y, 0xFFE8FFF2, true);
        setSize(Render2D.stringWidth(text), Render2D.fontHeight());
    }
}
