package ai.injections.agent.patch;

import ai.injections.agent.AgentLog;
import ai.injections.agent.TransformerRegistry;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodNode;

/** Hooks Minecraft.runTick for right-shift edge detection and the ClickGui toggle. */
public final class KeyHookPatch implements TransformerRegistry.Patch {
    public static final String TARGET = "net/minecraft/client/Minecraft";

    @Override
    public String id() {
        return "key";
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
                new String[]{"runTick", "func_71407_l"}, "()V");
        if (method == null) {
            AgentLog.once("patch.key.missing", "KeyHookPatch: runTick()V not found in " + className + "; RSHIFT GUI disabled");
            return false;
        }
        InsnList call = TransformerRegistry.Hooks.concat(
                TransformerRegistry.Hooks.load(Opcodes.ALOAD, 0),
                TransformerRegistry.Hooks.invokeRuntime("onKeyTick", "(Ljava/lang/Object;)V"));
        TransformerRegistry.Hooks.injectAtEntry(method, call);
        AgentLog.info("KeyHookPatch: runTick hooked (RSHIFT edge detection)");
        return true;
    }
}
