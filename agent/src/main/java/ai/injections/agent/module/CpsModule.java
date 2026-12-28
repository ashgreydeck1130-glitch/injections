package ai.injections.agent.module;

import ai.injections.agent.render.Render2D;

import java.util.ArrayDeque;

/** Rolling 1000 ms click deque fed by ClickHookPatch. */
public final class CpsModule extends Module {
    private static final long WINDOW_NANOS = 1_000_000_000L;
    private final ArrayDeque<Long> clicks = new ArrayDeque<Long>();

    public CpsModule(boolean enabled, int x, int y) {
        super("cps", "cps", true, enabled, x, y, 40, 10);
    }

    public void recordClick() {
        long now = System.nanoTime();
        synchronized (clicks) {
            clicks.addLast(now);
            prune(now);
        }
    }

    public int getCps() {
        long now = System.nanoTime();
        synchronized (clicks) {
            prune(now);
            return clicks.size();
        }
    }

    private void prune(long now) {
        while (!clicks.isEmpty() && now - clicks.peekFirst() > WINDOW_NANOS) {
            clicks.removeFirst();
        }
    }

    @Override
    public void onTick() {
        int cps = getCps();
        if (cps < 0) {
            cps = 0;
        }
        setSize(Math.max(40, cps > 99 ? 54 : 40), 10);
    }

    @Override
    public void onRender() {
        String text = getCps() + " cps";
        Render2D.drawString(text, x, y, 0xFFE8FFF2, true);
        setSize(Render2D.stringWidth(text), Render2D.fontHeight());
    }
}
