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
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * RenderChunk.rebuildChunk performance patch:
 *  - EnumWorldBlockLayer.values() is replaced by a cached array, so the loop bound is hoisted
 *    and no enum array clone happens per rebuild;
 *  - any Tessellator.getInstance() inside rebuildChunk is routed through one reusable instance;
 *  - empty layers are skipped at the entry of postRenderBlocks.
 */
public final class ChunkPatch implements TransformerRegistry.Patch {
    public static final String TARGET = "net/minecraft/client/renderer/chunk/RenderChunk";
    private static final String LAYERS = "net/minecraft/util/EnumWorldBlockLayer";
    private static final String LAYERS_DESC = "[L" + LAYERS + ";";

    @Override
    public String id() {
        return "chunk";
    }

    @Override
    public boolean appliesTo(String className) {
        return TARGET.equals(className) || className.endsWith("/RenderChunk");
    }

    @Override
    public String[] targetClassNames() {
        return new String[]{TARGET};
    }

    @Override
    public boolean apply(ClassNode classNode, String className) {
        boolean changed = false;
        MethodNode rebuild = TransformerRegistry.Hooks.findMethod(classNode,
                new String[]{"rebuildChunk", "func_178581_b"},
                "(FFFLnet/minecraft/client/renderer/chunk/ChunkCompileTaskGenerator;)V");
        if (rebuild == null) {
            AgentLog.once("patch.chunk.missing", "ChunkPatch: rebuildChunk not found in " + className);
        } else {
            changed |= hoistLayerLoopBound(rebuild);
            changed |= reuseTessellator(rebuild);
        }

        MethodNode post = TransformerRegistry.Hooks.findMethod(classNode,
                new String[]{"postRenderBlocks", "func_178584_a"},
                "(Lnet/minecraft/util/EnumWorldBlockLayer;FFFLnet/minecraft/client/renderer/WorldRenderer;Lnet/minecraft/client/renderer/chunk/CompiledChunk;)V");
        if (post == null) {
            // Descriptor can vary with Forge access transformers; match by name and (layer...) signature.
            post = findPostRenderBlocks(classNode);
        }
        if (post != null) {
            InsnList call = TransformerRegistry.Hooks.concat(
                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 1),
                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 5),
                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 6),
                    TransformerRegistry.Hooks.invokeRuntime("shouldSkipChunkLayer",
                            "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z"));
            TransformerRegistry.Hooks.injectBooleanSkipAtEntry(post, call);
            changed = true;
        } else {
            AgentLog.once("patch.chunk.post", "ChunkPatch: postRenderBlocks not found in " + className);
        }
        if (changed) {
            AgentLog.info("ChunkPatch: applied to " + className + " (hoisted layer bound, reusable buffer, empty-layer skip)");
        }
        return changed;
    }

    private static boolean hoistLayerLoopBound(MethodNode method) {
        int replaced = 0;
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; ) {
            AbstractInsnNode next = insn.getNext();
            if (insn instanceof MethodInsnNode) {
                MethodInsnNode call = (MethodInsnNode) insn;
                if (call.getOpcode() == Opcodes.INVOKESTATIC
                        && TransformerRegistry.Hooks.classIs(call.owner, LAYERS)
                        && call.name.equals("values") && call.desc.equals("()[L" + call.owner + ";")) {
                    String arrayDesc = call.desc.substring(2);
                    InsnList replacement = new InsnList();
                    LabelNode haveLayers = new LabelNode();
                    replacement.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                            TransformerRegistry.RUNTIME, "getWorldBlockLayers", "()[Ljava/lang/Object;", false));
                    replacement.add(new InsnNode(Opcodes.DUP));
                    replacement.add(new JumpInsnNode(Opcodes.IFNONNULL, haveLayers));
                    replacement.add(new InsnNode(Opcodes.POP));
                    replacement.add(new MethodInsnNode(Opcodes.INVOKESTATIC, call.owner, call.name, call.desc, false));
                    replacement.add(haveLayers);
                    replacement.add(new TypeInsnNode(Opcodes.CHECKCAST, arrayDesc));
                    method.instructions.insertBefore(call, replacement);
                    method.instructions.remove(call);
                    replaced++;
                }
            }
            insn = next;
        }
        return replaced > 0;
    }

    private static boolean reuseTessellator(MethodNode method) {
        int replaced = 0;
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; ) {
            AbstractInsnNode next = insn.getNext();
            if (insn instanceof MethodInsnNode) {
                MethodInsnNode call = (MethodInsnNode) insn;
                if (call.getOpcode() == Opcodes.INVOKESTATIC
                        && TransformerRegistry.Hooks.classIs(call.owner, "net/minecraft/client/renderer/Tessellator")
                        && call.desc.startsWith("()L")
                        && TransformerRegistry.Hooks.classIs(call.desc.substring(3, call.desc.length() - 1),
                                "net/minecraft/client/renderer/Tessellator")) {
                    String returnInternal = call.desc.substring(3, call.desc.length() - 1);
                    InsnList replacement = new InsnList();
                    LabelNode haveTessellator = new LabelNode();
                    replacement.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                            TransformerRegistry.RUNTIME, "getReusableTessellator", "()Ljava/lang/Object;", false));
                    replacement.add(new InsnNode(Opcodes.DUP));
                    replacement.add(new JumpInsnNode(Opcodes.IFNONNULL, haveTessellator));
                    replacement.add(new InsnNode(Opcodes.POP));
                    replacement.add(new MethodInsnNode(Opcodes.INVOKESTATIC, call.owner, call.name, call.desc, false));
                    replacement.add(haveTessellator);
                    replacement.add(new TypeInsnNode(Opcodes.CHECKCAST, returnInternal));
                    method.instructions.insertBefore(call, replacement);
                    method.instructions.remove(call);
                    replaced++;
                }
            }
            insn = next;
        }
        return replaced > 0;
    }

    private static MethodNode findPostRenderBlocks(ClassNode classNode) {
        for (MethodNode method : classNode.methods) {
            String desc = TransformerRegistry.Hooks.descToMcp(method.desc);
            if (desc.startsWith("(Lnet/minecraft/util/EnumWorldBlockLayer;FFF")
                    && desc.endsWith("CompiledChunk;)V") && desc.split(";").length >= 3) {
                return method;
            }
        }
        return null;
    }
}
