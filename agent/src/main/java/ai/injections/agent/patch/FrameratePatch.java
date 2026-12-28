package ai.injections.agent.patch;

import ai.injections.agent.AgentLog;
import ai.injections.agent.TransformerRegistry;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodNode;

/**
 * Hooks Minecraft.runGameLoop at its returns, which are after the frame counter / debugFPS
 * block. Runtime.onFrame forces GameSettings.limitFramerate to 260 and invalidates the GL
 * state cache exactly once per frame.
 */
public final class FrameratePatch implements TransformerRegistry.Patch {
    public static final String TARGET = "net/minecraft/client/Minecraft";

    @Override
    public String id() {
        return "framerate";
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
                new String[]{"runGameLoop", "func_71411_J"}, "()V");
        if (method == null) {
            AgentLog.once("patch.framerate.missing", "FrameratePatch: runGameLoop()V not found in " + className);
            return false;
        }
        InsnList call = TransformerRegistry.Hooks.concat(
                TransformerRegistry.Hooks.load(Opcodes.ALOAD, 0),
                TransformerRegistry.Hooks.invokeRuntime("onFrame", "(Ljava/lang/Object;)V"));
        TransformerRegistry.Hooks.injectBeforeReturns(method, call, false);
        AgentLog.info("FrameratePatch: runGameLoop hooked after frame counter block");
        return true;
    }
}
