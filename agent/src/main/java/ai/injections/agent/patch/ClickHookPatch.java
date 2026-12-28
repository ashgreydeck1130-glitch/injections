package ai.injections.agent.patch;

import ai.injections.agent.AgentLog;
import ai.injections.agent.TransformerRegistry;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/** Hooks Minecraft.clickMouse and feeds left clicks to the rolling CPS deque. */
public final class ClickHookPatch implements TransformerRegistry.Patch {
    public static final String TARGET = "net/minecraft/client/Minecraft";

    @Override
    public String id() {
        return "click";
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
                new String[]{"clickMouse", "func_147116_af"}, "()V");
        if (method == null) {
            AgentLog.once("patch.click.missing", "ClickHookPatch: clickMouse()V not found in " + className + "; CPS stalls");
            return false;
        }
        TransformerRegistry.Hooks.injectAtEntry(method,
                TransformerRegistry.Hooks.invokeRuntime("onLeftClick", "()V"));
        AgentLog.info("ClickHookPatch: clickMouse hooked");
        return true;
    }
}
