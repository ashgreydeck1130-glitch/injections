package ai.injections.agent.patch;

import ai.injections.agent.AgentLog;
import ai.injections.agent.TransformerRegistry;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * 1.7 animations for ItemRenderer. Every hook is boolean-guarded and try/catch wrapped:
 * when the "1.7 animations" module is off, Runtime returns false and the original body runs.
 * Methods are dispatched by name and descriptor, with descriptor-shape fallbacks so vanilla
 * and Forge signatures both resolve.
 */
public final class ItemRendererPatch implements TransformerRegistry.Patch {
    public static final String TARGET = "net/minecraft/client/renderer/ItemRenderer";

    @Override
    public String id() {
        return "animations";
    }

    @Override
    public boolean appliesTo(String className) {
        return TARGET.equals(className) || className.endsWith("/ItemRenderer");
    }

    @Override
    public String[] targetClassNames() {
        return new String[]{TARGET};
    }

    @Override
    public boolean apply(ClassNode classNode, String className) {
        int hooks = 0;
        MethodNode firstPerson = TransformerRegistry.Hooks.findMethod(classNode,
                new String[]{"renderItemInFirstPerson", "func_78440_a"}, "(F)V");
        if (firstPerson == null) {
            firstPerson = findDescLike(classNode, "renderItemInFirstPerson", "(F)V");
        }
        MethodNode transform = TransformerRegistry.Hooks.findMethod(classNode,
                new String[]{"transformFirstPersonItem", "func_178096_b"}, "(FF)V");
        if (transform == null) {
            transform = findDescLike(classNode, "transformFirstPersonItem", "(FF)V");
        }
        MethodNode bow = TransformerRegistry.Hooks.findMethod(classNode,
                new String[]{"doBowTransformations", "func_178098_a"},
                "(FLnet/minecraft/client/entity/AbstractClientPlayer;)V");
        if (bow == null) {
            bow = findDescContaining(classNode, "AbstractClientPlayer;)V", "(F");
        }
        MethodNode drinking = TransformerRegistry.Hooks.findMethod(classNode,
                new String[]{"performDrinking", "func_178104_a"},
                "(Lnet/minecraft/client/entity/AbstractClientPlayer;F)V");
        if (drinking == null) {
            drinking = findDescContaining(classNode, "AbstractClientPlayer;F)V", "(L");
        }
        MethodNode block = TransformerRegistry.Hooks.findMethod(classNode,
                new String[]{"doBlockTransformations", "func_178103_d"}, "()V");
        MethodNode renderItem = TransformerRegistry.Hooks.findMethod(classNode,
                new String[]{"renderItem", "func_178099_a"},
                "(Lnet/minecraft/entity/EntityLivingBase;Lnet/minecraft/item/ItemStack;Lnet/minecraft/client/renderer/block/model/ItemCameraTransforms$TransformType;)V");
        if (renderItem == null) {
            renderItem = findRenderItem(classNode);
        }

        if (firstPerson != null) {
            InsnList start = TransformerRegistry.Hooks.concat(
                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 0),
                    TransformerRegistry.Hooks.load(Opcodes.FLOAD, 1),
                    TransformerRegistry.Hooks.invokeRuntime("onFirstPersonStart", "(Ljava/lang/Object;F)V"));
            TransformerRegistry.Hooks.injectAtEntry(firstPerson, start);
            hooks++;
            if (bow != null) {
                for (AbstractInsnNode insn = firstPerson.instructions.getFirst(); insn != null; ) {
                    AbstractInsnNode next = insn.getNext();
                    if (insn instanceof MethodInsnNode) {
                        MethodInsnNode call = (MethodInsnNode) insn;
                        if ((call.owner.equals(classNode.name) || call.owner.endsWith("/ItemRenderer"))
                                && call.name.equals(bow.name) && call.desc.equals(bow.desc)) {
                            InsnList arrow = TransformerRegistry.Hooks.concat(
                                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 0),
                                    TransformerRegistry.Hooks.load(Opcodes.FLOAD, 1),
                                    TransformerRegistry.Hooks.invokeRuntime("renderLegacyArrow", "(Ljava/lang/Object;F)V"));
                            TransformerRegistry.Hooks.insertWrappedBefore(firstPerson, next, arrow);
                        }
                    }
                    insn = next;
                }
            }
        } else {
            AgentLog.once("patch.anim.firstperson", "ItemRendererPatch: renderItemInFirstPerson(F)V missing in " + className);
        }

        if (transform != null) {
            InsnList call = TransformerRegistry.Hooks.concat(
                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 0),
                    TransformerRegistry.Hooks.load(Opcodes.FLOAD, 1),
                    TransformerRegistry.Hooks.load(Opcodes.FLOAD, 2),
                    TransformerRegistry.Hooks.invokeRuntime("applyLegacyFirstPersonTransform", "(Ljava/lang/Object;FF)Z"));
            TransformerRegistry.Hooks.injectBooleanSkipAtEntry(transform, call);
            hooks++;
        } else {
            AgentLog.once("patch.anim.transform", "ItemRendererPatch: transformFirstPersonItem(FF)V missing in " + className);
        }

        if (bow != null) {
            InsnList call = TransformerRegistry.Hooks.concat(
                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 0),
                    TransformerRegistry.Hooks.load(Opcodes.FLOAD, 1),
                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 2),
                    TransformerRegistry.Hooks.invokeRuntime("applyLegacyBowTransform", "(Ljava/lang/Object;FLjava/lang/Object;)Z"));
            TransformerRegistry.Hooks.injectBooleanSkipAtEntry(bow, call);
            hooks++;
        } else {
            AgentLog.once("patch.anim.bow", "ItemRendererPatch: doBowTransformations missing in " + className);
        }

        if (drinking != null) {
            InsnList call = TransformerRegistry.Hooks.concat(
                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 0),
                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 1),
                    TransformerRegistry.Hooks.load(Opcodes.FLOAD, 2),
                    TransformerRegistry.Hooks.invokeRuntime("applyLegacyUseTransform", "(Ljava/lang/Object;Ljava/lang/Object;F)Z"));
            TransformerRegistry.Hooks.injectBooleanSkipAtEntry(drinking, call);
            hooks++;
        } else {
            AgentLog.once("patch.anim.drinking", "ItemRendererPatch: performDrinking missing in " + className);
        }

        if (block != null) {
            InsnList call = TransformerRegistry.Hooks.concat(
                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 0),
                    TransformerRegistry.Hooks.invokeRuntime("applyLegacyBlockHit", "(Ljava/lang/Object;)Z"));
            TransformerRegistry.Hooks.injectBooleanSkipAtEntry(block, call);
            hooks++;
        } else {
            AgentLog.once("patch.anim.block", "ItemRendererPatch: doBlockTransformations()V missing in " + className);
        }

        if (renderItem != null) {
            InsnList call = TransformerRegistry.Hooks.concat(
                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 0),
                    TransformerRegistry.Hooks.load(Opcodes.ALOAD, 2),
                    TransformerRegistry.Hooks.invokeRuntime("applyLegacyRodCast", "(Ljava/lang/Object;Ljava/lang/Object;)V"));
            TransformerRegistry.Hooks.injectAtEntry(renderItem, call);
            hooks++;
        } else {
            AgentLog.once("patch.anim.renderitem", "ItemRendererPatch: renderItem missing in " + className);
        }

        if (hooks > 0) {
            AgentLog.info("ItemRendererPatch: installed " + hooks + " 1.7 animation hooks in " + className);
        }
        return hooks > 0;
    }

    private static MethodNode findDescLike(ClassNode classNode, String fallbackName, String suffix) {
        MethodNode match = null;
        for (MethodNode method : classNode.methods) {
            String desc = TransformerRegistry.Hooks.descToMcp(method.desc);
            if (desc.equals(suffix) || desc.endsWith(suffix)) {
                if (method.name.equals(fallbackName) || method.name.startsWith("func_")) {
                    return method;
                }
                if (match == null && !method.name.equals("<init>") && !method.name.equals("<clinit>")) {
                    match = method;
                }
            }
        }
        return match;
    }

    private static MethodNode findDescContaining(ClassNode classNode, String part, String prefix) {
        for (MethodNode method : classNode.methods) {
            String desc = TransformerRegistry.Hooks.descToMcp(method.desc);
            if (desc.startsWith(prefix) && desc.endsWith(part) && !method.name.startsWith("<")) {
                return method;
            }
        }
        return null;
    }

    private static MethodNode findRenderItem(ClassNode classNode) {
        for (MethodNode method : classNode.methods) {
            String desc = TransformerRegistry.Hooks.descToMcp(method.desc);
            if (desc.endsWith("ItemCameraTransforms$TransformType;)V") && desc.split(";").length >= 3) {
                return method;
            }
        }
        return null;
    }
}
