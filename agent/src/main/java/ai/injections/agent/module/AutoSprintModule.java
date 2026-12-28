package ai.injections.agent.module;

import ai.injections.agent.Runtime;

/** Auto sprint: forward + food > 6 + not sneaking + not already sprinting, never overriding keys. */
public final class AutoSprintModule extends Module {
    public AutoSprintModule(boolean enabled, int x, int y) {
        super("sprint", "auto sprint", false, enabled, x, y, 0, 0);
    }

    @Override
    public void onTick() {
        try {
            Object mc = Runtime.getMinecraft();
            if (mc == null || Runtime.getCurrentScreen() != null) {
                return;
            }
            Object player = Runtime.getPlayer();
            if (player == null) {
                return;
            }
            if (Runtime.isSneaking(player) || Runtime.isSprinting(player)) {
                return;
            }
            if (Runtime.getMoveForward(player) <= 0.0F) {
                return;
            }
            if (Runtime.getFoodLevel(player) <= 6) {
                return;
            }
            if (Runtime.isBindingDown("sprint", 29) || Runtime.isBindingDown("sneak", 42)) {
                return;
            }
            Runtime.setSprinting(player, true);
        } catch (Throwable t) {
            Runtime.logOnce("sprint.tick", t);
        }
    }
}
