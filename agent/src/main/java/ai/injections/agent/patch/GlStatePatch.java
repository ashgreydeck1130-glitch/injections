package ai.injections.agent.patch;

import ai.injections.agent.AgentLog;
import ai.injections.agent.TransformerRegistry;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodNode;

/**
 * Puts a per-thread int cache in front of GL11.glBindTexture, glEnable, glDisable and
 * glBlendFunc. Redundant calls return early; the cache is invalidated once per frame.
 */
public final class GlStatePatch implements TransformerRegistry.Patch {
    public static final String TARGET = "org/lwjgl/opengl/GL11";

    @Override
    public String id() {
        return "glstate";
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
        int patched = 0;
        MethodNode bindTexture = TransformerRegistry.Hooks.findMethod(classNode,
                new String[]{"glBindTexture"}, "(II)V");
        if (bindTexture != null) {
            InsnList call = TransformerRegistry.Hooks.concat(
                    TransformerRegistry.Hooks.load(Opcodes.ILOAD, 0),
                    TransformerRegistry.Hooks.load(Opcodes.ILOAD, 1),
                    TransformerRegistry.Hooks.invokeRuntime("isRedundantBindTexture", "(II)Z"));
            TransformerRegistry.Hooks.injectBooleanSkipAtEntry(bindTexture, call);
            patched++;
        } else {
            AgentLog.once("patch.gl.bind", "GlStatePatch: glBindTexture(II)V missing");
        }
        MethodNode enable = TransformerRegistry.Hooks.findMethod(classNode, new String[]{"glEnable"}, "(I)V");
        if (enable != null) {
            InsnList call = TransformerRegistry.Hooks.concat(
                    TransformerRegistry.Hooks.load(Opcodes.ILOAD, 0),
                    TransformerRegistry.Hooks.invokeRuntime("isRedundantEnable", "(I)Z"));
            TransformerRegistry.Hooks.injectBooleanSkipAtEntry(enable, call);
            patched++;
        } else {
            AgentLog.once("patch.gl.enable", "GlStatePatch: glEnable(I)V missing");
        }
        MethodNode disable = TransformerRegistry.Hooks.findMethod(classNode, new String[]{"glDisable"}, "(I)V");
        if (disable != null) {
            InsnList call = TransformerRegistry.Hooks.concat(
                    TransformerRegistry.Hooks.load(Opcodes.ILOAD, 0),
                    TransformerRegistry.Hooks.invokeRuntime("isRedundantDisable", "(I)Z"));
            TransformerRegistry.Hooks.injectBooleanSkipAtEntry(disable, call);
            patched++;
        } else {
            AgentLog.once("patch.gl.disable", "GlStatePatch: glDisable(I)V missing");
        }
        MethodNode blendFunc = TransformerRegistry.Hooks.findMethod(classNode, new String[]{"glBlendFunc"}, "(II)V");
        if (blendFunc != null) {
            InsnList call = TransformerRegistry.Hooks.concat(
                    TransformerRegistry.Hooks.load(Opcodes.ILOAD, 0),
                    TransformerRegistry.Hooks.load(Opcodes.ILOAD, 1),
                    TransformerRegistry.Hooks.invokeRuntime("isRedundantBlendFunc", "(II)Z"));
            TransformerRegistry.Hooks.injectBooleanSkipAtEntry(blendFunc, call);
            patched++;
        } else {
            AgentLog.once("patch.gl.blend", "GlStatePatch: glBlendFunc(II)V missing");
        }
        if (patched > 0) {
            AgentLog.info("GlStatePatch: cached " + patched + " GL11 entry points");
        }
        return patched > 0;
    }
}
