package ai.injections.agent.render;

import ai.injections.agent.Runtime;
import ai.injections.agent.module.Module;
import ai.injections.agent.module.ModuleManager;

/**
 * Draws every enabled HUD module at its offset inside one overlay push.
 * Blend, colour and projection state are restored in the finally block.
 */
public final class HudRenderer {
    public void render() {
        ModuleManager manager = Runtime.getModules();
        if (manager == null) {
            return;
        }
        boolean pushed = false;
        try {
            pushed = Render2D.beginOverlay();
            if (!pushed) {
                return;
            }
            for (Module module : manager.all()) {
                if (!module.isEnabled() || !module.isHud()) {
                    continue;
                }
                try {
                    module.onRender();
                } catch (Throwable t) {
                    Runtime.logOnce("render.module." + module.getId(), t);
                }
            }
        } catch (Throwable t) {
            Runtime.logOnce("render.hud", t);
        } finally {
            if (pushed) {
                Render2D.endOverlay();
            }
        }
    }
}
