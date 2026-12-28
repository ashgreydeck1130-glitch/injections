package ai.injections.agent.patch;

import ai.injections.agent.AgentLog;
import ai.injections.agent.TransformerRegistry;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodNode;

/** Injects the HUD call at the final return of GuiIngame.renderGameOverlay, above chat. */
public final class HudHookPatch implements TransformerRegistry.Patch {
    public static final String TARGET = "net/minecraft/client/gui/GuiIngame";

    @Override
    public String id() {
        return "hud";
    }

    @Override
    public boolean appliesTo(String className) {
        return TARGET.equals(className);
    }

    @Override
    public String[] targetClassNames() {
        return new String[]{TARGET};
    }

    @Override
    public boolean apply(ClassNode classNode, String className) {
        MethodNode method = TransformerRegistry.Hooks.findMethod(classNode,
                new String[]{"renderGameOverlay", "func_175180_a"}, "(F)V");
        if (method == null) {
            AgentLog.once("patch.hud.missing", "HudHookPatch: renderGameOverlay(F)V not found in " + className
                    + "; HUD disabled");
            return false;
        }
        TransformerRegistry.Hooks.injectBeforeReturns(method,
                TransformerRegistry.Hooks.invokeRuntime("onHudRender", "()V"), true);
        AgentLog.info("HudHookPatch: injected HUD at final return of renderGameOverlay");
        return true;
    }
}
