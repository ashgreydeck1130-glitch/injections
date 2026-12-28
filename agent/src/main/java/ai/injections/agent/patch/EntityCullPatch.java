package ai.injections.agent.patch;

import ai.injections.agent.AgentLog;
import ai.injections.agent.TransformerRegistry;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

/**
 * RenderGlobal.renderEntities: wraps RenderManager.renderEntitySimple(entity, ticks) calls
 * with a frustum-skip guard before the entity reaches doRender.
 */
public final class EntityCullPatch implements TransformerRegistry.Patch {
    public static final String TARGET = "net/minecraft/client/renderer/RenderGlobal";
    private static final String ENTITY = "Lnet/minecraft/entity/Entity;";
    private static final String RENDER_CALL_DESC = "(" + ENTITY + "F)V";

    @Override
    public String id() {
        return "entitycull";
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
                new String[]{"renderEntities", "func_180446_a"},
                "(Lnet/minecraft/entity/Entity;Lnet/minecraft/client/renderer/culling/ICamera;F)V");
        if (method == null) {
            AgentLog.once("patch.cull.missing", "EntityCullPatch: renderEntities not found in " + className);
            return false;
        }
        // Camera argument is local slot 2 for (Entity, ICamera, float).
        InsnList cameraHook = TransformerRegistry.Hooks.concat(
                TransformerRegistry.Hooks.load(Opcodes.ALOAD, 2),
                TransformerRegistry.Hooks.invokeRuntime("onRenderEntitiesStart", "(Ljava/lang/Object;)V"));
        TransformerRegistry.Hooks.injectAtEntry(method, cameraHook);

        int wrapped = 0;
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; ) {
            AbstractInsnNode next = insn.getNext();
            if (insn instanceof MethodInsnNode) {
                MethodInsnNode call = (MethodInsnNode) insn;
                if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                        && (TransformerRegistry.Hooks.classIs(call.owner,
                                "net/minecraft/client/renderer/entity/RenderManager")
                                || call.owner.endsWith("/RenderManager"))
                        && TransformerRegistry.Hooks.descToMcp(call.desc).equals(RENDER_CALL_DESC)) {
                    wrapCall(method, call, method.maxLocals);
                    method.maxLocals += 3;
                    wrapped++;
                }
            }
            insn = next;
        }
        if (wrapped == 0) {
            AgentLog.once("patch.cull.none", "EntityCullPatch: no renderEntitySimple(Entity,float) calls in renderEntities");
            return false;
        }
        AgentLog.info("EntityCullPatch: frustum guard wrapped " + wrapped + " entity render calls");
        return true;
    }

    private static void wrapCall(MethodNode method, MethodInsnNode call, int baseLocal) {
        int rmLocal = baseLocal;
        int entityLocal = baseLocal + 1;
        int floatLocal = baseLocal + 2;
        LabelNode start = new LabelNode();
        LabelNode callLabel = new LabelNode();
        LabelNode end = new LabelNode();
        LabelNode handler = new LabelNode();
        LabelNode after = new LabelNode();
        InsnList pre = new InsnList();
        // Stack before the call is [renderManager, entity, float]. Spill into fresh locals
        // so the exception handler and the not-culled path both rebuild the call cleanly.
        pre.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.FSTORE, floatLocal));
        pre.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ASTORE, entityLocal));
        pre.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ASTORE, rmLocal));
        pre.add(start);
        pre.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, entityLocal));
        pre.add(new MethodInsnNode(Opcodes.INVOKESTATIC, TransformerRegistry.RUNTIME,
                "shouldCullEntity", "(Ljava/lang/Object;)Z", false));
        pre.add(new JumpInsnNode(Opcodes.IFEQ, callLabel));
        pre.add(new JumpInsnNode(Opcodes.GOTO, after));
        pre.add(end);
        pre.add(handler);
        pre.add(new InsnNode(Opcodes.POP));
        pre.add(callLabel);
        pre.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, rmLocal));
        pre.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, entityLocal));
        pre.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.FLOAD, floatLocal));
        method.instructions.insertBefore(call, pre);
        method.instructions.insert(call, after);
        method.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, "java/lang/Throwable"));
    }
}
