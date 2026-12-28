package ai.injections.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Defines ai.injections.agent.gui.* itself, delegates net.minecraft.*, net.minecraftforge.*
 * and com.mojang.* to the game's loader chain, and delegates everything else (Runtime,
 * modules, agent jar shading) to the platform parent. This guarantees ClickGui's superclass
 * is the exact GuiScreen Class object the game holds, and never defines a shadow game class.
 */
public final class AgentClassLoader extends URLClassLoader {
    private static final String GUI_PREFIX = "ai.injections.agent.gui.";

    private final ClassLoader gameLoader;
    private final ClassLoader platform;
    private final boolean obf;

    public AgentClassLoader(URL[] urls, ClassLoader platform, ClassLoader gameLoader) {
        super(urls, platform);
        this.platform = platform;
        this.gameLoader = gameLoader != null ? gameLoader : platform;
        this.obf = TransformerRegistry.Names.detectObf(this.gameLoader);
    }

    private static boolean isGamePackage(String name) {
        return name.startsWith("net.minecraft.") || name.startsWith("net.minecraftforge.")
                || name.startsWith("com.mojang.");
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (isGamePackage(name)) {
            String target = obf ? TransformerRegistry.Names.toRuntimeDotted(name) : name;
            Class<?> c = gameLoader.loadClass(target);
            if (resolve) {
                resolveClass(c);
            }
            return c;
        }
        if (obf && TransformerRegistry.Names.isRuntimeGameClass(name)) {
            Class<?> c = gameLoader.loadClass(name);
            if (resolve) {
                resolveClass(c);
            }
            return c;
        }
        if (name.startsWith(GUI_PREFIX)) {
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c == null) {
                    c = findClass(name);
                }
                if (resolve) {
                    resolveClass(c);
                }
                return c;
            }
        }
        return super.loadClass(name, resolve);
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        if (!name.startsWith(GUI_PREFIX)) {
            return super.findClass(name);
        }
        String path = name.replace('.', '/') + ".class";
        try {
            byte[] bytes = readResource(path);
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            if ("ai.injections.agent.gui.ClickGui".equals(name)) {
                bytes = GuiOverrideBridge.rewrite(bytes, name, gameLoader, obf);
            }
            int dot = name.lastIndexOf('.');
            if (dot > 0) {
                String pkg = name.substring(0, dot);
                if (getPackage(pkg) == null) {
                    try {
                        definePackage(pkg, null, null, null, null, null, null, null);
                    } catch (IllegalArgumentException ignored) {
                        // Another thread defined the package concurrently.
                    }
                }
            }
            return defineClass(name, bytes, 0, bytes.length);
        } catch (ClassNotFoundException e) {
            throw e;
        } catch (Throwable t) {
            throw new ClassNotFoundException(name + ": " + t, t);
        }
    }

    private byte[] readResource(String path) throws IOException {
        URL url = findResource(path);
        if (url == null) {
            return null;
        }
        InputStream in = url.openStream();
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    public ClassLoader getGameLoader() {
        return gameLoader;
    }

    public ClassLoader getPlatformLoader() {
        return platform;
    }

    /**
     * Resolves GuiScreen overrides by descriptor (MCP name, func_ fallback, then descriptor
     * scan) and adds bridge methods when the runtime names differ. Missing descriptors log
     * once and degrade; they never throw.
     */
    private static final class GuiOverrideBridge {
        private static final String OWNER = "ai/injections/agent/gui/ClickGui";

        private static final Rule[] RULES = {
                new Rule("drawScreen", "(IIF)V", "drawScreen", "func_73863_a"),
                new Rule("initGui", "()V", "initGui", "func_73866_w_"),
                new Rule("keyTyped", "(CI)V", "keyTyped", "func_73869_a"),
                new Rule("mouseClicked", "(III)V", "mouseClicked", "func_73864_a"),
                new Rule("updateScreen", "()V", "updateScreen", "func_73876_c"),
                new Rule("doesGuiPauseGame", "()Z", "doesGuiPauseGame", "func_73868_f"),
                new Rule("handleMouseInput", "()V", "handleMouseInput", "func_146274_d")
        };

        static byte[] rewrite(byte[] bytes, String className, ClassLoader gameLoader, boolean obf) {
            try {
                String guiDotted = TransformerRegistry.Names.toRuntimeDotted("net.minecraft.client.gui.GuiScreen");
                String guiInternal = guiDotted.replace('.', '/');
                Class<?> guiScreen = gameLoader.loadClass(guiDotted);
                Method[] declared = guiScreen.getDeclaredMethods();
                Set<String> claimed = new HashSet<String>();
                List<Rule> missing = new ArrayList<Rule>();

                ClassReader reader = new ClassReader(bytes);
                ClassNode node = new ClassNode(Opcodes.ASM9);
                reader.accept(node, 0);
                boolean changed = false;

                // On obfuscated vanilla 1.8.9 the superclass must be the real game class name.
                if (!guiInternal.equals(node.superName)) {
                    String oldSuper = node.superName;
                    node.superName = guiInternal;
                    changed = true;
                    for (MethodNode method : node.methods) {
                        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                            if (insn instanceof MethodInsnNode) {
                                MethodInsnNode call = (MethodInsnNode) insn;
                                if (call.owner.equals(oldSuper)) {
                                    call.owner = guiInternal;
                                    if (!"<init>".equals(call.name)) {
                                        String[] mapped = TransformerRegistry.Names.runtimeMethodNames(guiInternal,
                                                new String[]{call.name});
                                        if (mapped.length > 0) {
                                            call.name = mapped[0];
                                        }
                                        call.desc = TransformerRegistry.Names.toRuntimeDesc(call.desc);
                                    }
                                }
                            }
                        }
                    }
                }

                for (Rule rule : RULES) {
                    String runtimeDesc = TransformerRegistry.Names.toRuntimeDesc(rule.descriptor);
                    String[] candidates = TransformerRegistry.Names.runtimeMethodNames(guiInternal, rule.candidates);
                    Method chosen = pick(rule, candidates, runtimeDesc, declared, claimed);
                    if (chosen == null) {
                        missing.add(rule);
                        continue;
                    }
                    claimed.add(chosen.getName() + Type.getMethodDescriptor(chosen));
                    String actualName = chosen.getName();
                    if (actualName.equals(rule.canonicalName)) {
                        continue;
                    }
                    if (hasMethod(node, actualName, runtimeDesc)) {
                        continue;
                    }
                    // If the canonical method is itself missing, add its alias only if present.
                    if (!hasMethod(node, rule.canonicalName, rule.descriptor)) {
                        continue;
                    }
                    node.methods.add(bridge(node.name, actualName, rule.canonicalName, runtimeDesc));
                    changed = true;
                    AgentLog.info("GuiOverrideBridge: ClickGui." + rule.canonicalName + rule.descriptor
                            + " bridged to game override " + actualName);
                }
                for (Rule rule : missing) {
                    AgentLog.once("gui.override." + rule.canonicalName,
                            "GuiOverrideBridge: no GuiScreen method with descriptor " + rule.descriptor
                                    + " for " + rule.canonicalName + "; degrading");
                }
                if (!changed) {
                    return bytes;
                }
                ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                node.accept(writer);
                return writer.toByteArray();
            } catch (Throwable t) {
                AgentLog.once("gui.bridge", "GuiOverrideBridge failed: " + t + "; using MCP names");
                return bytes;
            }
        }

        private static Method pick(Rule rule, String[] candidates, String runtimeDesc, Method[] declared,
                                   Set<String> claimed) {
            for (String candidate : candidates) {
                for (Method m : declared) {
                    if (!Modifier.isStatic(m.getModifiers()) && m.getName().equals(candidate)
                            && Type.getMethodDescriptor(m).equals(runtimeDesc)) {
                        return m;
                    }
                }
            }
            Method only = null;
            int count = 0;
            for (Method m : declared) {
                if (!Modifier.isStatic(m.getModifiers()) && !Modifier.isPrivate(m.getModifiers())
                        && !m.getName().startsWith("<")
                        && Type.getMethodDescriptor(m).equals(runtimeDesc)
                        && !claimed.contains(m.getName() + runtimeDesc)) {
                    only = m;
                    count++;
                }
            }
            return count == 1 ? only : null;
        }

        private static boolean hasMethod(ClassNode node, String name, String descriptor) {
            for (MethodNode method : node.methods) {
                if (method.name.equals(name) && method.desc.equals(descriptor)) {
                    return true;
                }
            }
            return false;
        }

        private static MethodNode bridge(String className, String actualName, String canonicalName, String descriptor) {
            MethodNode method = new MethodNode(Opcodes.ASM9, Opcodes.ACC_PUBLIC, actualName, descriptor, null, null);
            InsnList code = method.instructions;
            code.add(new VarInsnNode(Opcodes.ALOAD, 0));
            Type[] args = Type.getArgumentTypes(descriptor);
            int slot = 1;
            for (Type arg : args) {
                code.add(new VarInsnNode(arg.getOpcode(Opcodes.ILOAD), slot));
                slot += arg.getSize();
            }
            code.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, className.replace('.', '/'), canonicalName, descriptor, false));
            Type ret = Type.getReturnType(descriptor);
            code.add(new org.objectweb.asm.tree.InsnNode(ret.getOpcode(Opcodes.IRETURN)));
            return method;
        }

        private static final class Rule {
            final String canonicalName;
            final String descriptor;
            final String[] candidates;

            Rule(String canonicalName, String descriptor, String... candidates) {
                this.canonicalName = canonicalName;
                this.descriptor = descriptor;
                this.candidates = candidates;
            }
        }
    }
}
