package ai.injections.agent;

import ai.injections.agent.patch.ChunkPatch;
import ai.injections.agent.patch.ClickHookPatch;
import ai.injections.agent.patch.EntityCullPatch;
import ai.injections.agent.patch.FrameratePatch;
import ai.injections.agent.patch.GlStatePatch;
import ai.injections.agent.patch.HudHookPatch;
import ai.injections.agent.patch.ItemRendererPatch;
import ai.injections.agent.patch.KeyHookPatch;
import ai.injections.agent.patch.SprintPatch;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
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

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Applies all body-only patches to game classes; never adds or removes fields or methods. */
public final class TransformerRegistry implements ClassFileTransformer {
    public static final String RUNTIME = "ai/injections/agent/Runtime";

    public interface Patch {
        String id();

        boolean appliesTo(String className);

        String[] targetClassNames();

        boolean apply(ClassNode classNode, String className) throws Exception;
    }

    private static final String MINECRAFT = "net/minecraft/client/Minecraft";

    private final AgentConfig config;
    private final AgentClassLoader classLoader;
    private final Instrumentation instrumentation;
    private final List<Patch> patches;
    private final Set<String> patchedNames = ConcurrentHashMap.newKeySet();
    private final List<Class<?>> patchedClasses = Collections.synchronizedList(new ArrayList<Class<?>>());
    private final AtomicInteger transformed = new AtomicInteger();
    private final AtomicInteger skipped = new AtomicInteger();

    public TransformerRegistry(AgentConfig config, AgentClassLoader classLoader, Instrumentation instrumentation) {
        this.config = config;
        this.classLoader = classLoader;
        this.instrumentation = instrumentation;
        this.patches = Arrays.<Patch>asList(
                new HudHookPatch(),
                new KeyHookPatch(),
                new ClickHookPatch(),
                new SprintPatch(),
                new FrameratePatch(),
                new ItemRendererPatch(),
                new GlStatePatch(),
                new ChunkPatch(),
                new EntityCullPatch());
    }

    public AgentConfig getConfig() {
        return config;
    }

    public AgentClassLoader getAgentClassLoader() {
        return classLoader;
    }

    public Instrumentation getInstrumentation() {
        return instrumentation;
    }

    public Set<String> targetClassNames() {
        Set<String> names = new LinkedHashSet<String>();
        for (Patch patch : patches) {
            for (String target : patch.targetClassNames()) {
                names.add(target);
                String obf = Names.toRuntimeClass(target);
                if (!obf.equals(target)) {
                    names.add(obf);
                }
            }
        }
        return names;
    }

    public List<String> patchIds() {
        List<String> ids = new ArrayList<String>();
        for (Patch patch : patches) {
            ids.add(patch.id());
        }
        return ids;
    }

    public int transformedCount() {
        return transformed.get();
    }

    public int skippedCount() {
        return skipped.get();
    }

    public int patchCount() {
        return patches.size();
    }

    public void countSkippedClass() {
        skipped.incrementAndGet();
    }

    public Class<?>[] patchedClasses() {
        synchronized (patchedClasses) {
            return patchedClasses.toArray(new Class<?>[0]);
        }
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        if (className == null || classfileBuffer == null) {
            return null;
        }
        // Patches use readable MCP class names; vanilla 1.8.9 runs obfuscated names.
        String canonical = Names.toMcpClass(className);
        if (!mayPatch(canonical)) {
            return null;
        }
        List<Patch> matching = new ArrayList<Patch>();
        for (Patch patch : patches) {
            if (patch.appliesTo(canonical)) {
                matching.add(patch);
            }
        }
        if (matching.isEmpty()) {
            return null;
        }
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode(Opcodes.ASM9);
            reader.accept(node, ClassReader.EXPAND_FRAMES);
            int fieldsBefore = node.fields.size();
            int methodsBefore = node.methods.size();
            boolean changed = false;
            for (Patch patch : matching) {
                try {
                    if (patch.apply(node, canonical)) {
                        changed = true;
                    }
                } catch (Throwable t) {
                    skipped.incrementAndGet();
                    AgentLog.once("patch." + patch.id(), patch.id() + " failed on " + className + ": " + t);
                }
            }
            if (!changed) {
                return null;
            }
            // Hard safety rule: method bodies only. Never add or remove a field or method.
            if (node.fields.size() != fieldsBefore || node.methods.size() != methodsBefore) {
                skipped.incrementAndGet();
                AgentLog.error("patch structural change rejected on " + className);
                return null;
            }
            ClassWriter writer = new SafeClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS,
                    loader != null ? loader : Runtime.getGameLoader());
            node.accept(writer);
            byte[] result = writer.toByteArray();
            transformed.incrementAndGet();
            patchedNames.add(className);
            if (classBeingRedefined != null && !patchedClasses.contains(classBeingRedefined)) {
                patchedClasses.add(classBeingRedefined);
            }
            return result;
        } catch (Throwable t) {
            skipped.incrementAndGet();
            AgentLog.once("transform." + className, "transform failed for " + className + ": " + t);
            return null;
        }
    }

    /**
     * Fast, allocation-free gate before any patch work. This transformer runs on every
     * class load, so touching collections or iterators here can throw ClassCircularityError
     * on Java 9+ (Lunar Client runs Java 17). Keep in sync with Patch.appliesTo.
     */
    private static boolean mayPatch(String className) {
        return "net/minecraft/client/Minecraft".equals(className)
                || "net/minecraft/client/gui/GuiIngame".equals(className)
                || "net/minecraft/client/renderer/RenderGlobal".equals(className)
                || "org/lwjgl/opengl/GL11".equals(className)
                || className.endsWith("/ItemRenderer")
                || className.endsWith("/RenderChunk");
    }

    /** Safe frame computation: falls back to java/lang/Object when a game class cannot be loaded. */
    private static final class SafeClassWriter extends ClassWriter {
        private final ClassLoader loader;

        SafeClassWriter(int flags, ClassLoader loader) {
            super(flags);
            this.loader = loader;
        }

        @Override
        protected String getCommonSuperClass(String type1, String type2) {
            try {
                ClassLoader cl = loader != null ? loader : getClass().getClassLoader();
                Class<?> c = Class.forName(type1.replace('/', '.'), false, cl);
                Class<?> d = Class.forName(type2.replace('/', '.'), false, cl);
                if (c.isAssignableFrom(d)) {
                    return type1;
                }
                if (d.isAssignableFrom(c)) {
                    return type2;
                }
                if (c.isInterface() || d.isInterface()) {
                    return "java/lang/Object";
                }
                do {
                    c = c.getSuperclass();
                } while (c != null && !c.isAssignableFrom(d));
                return c == null ? "java/lang/Object" : c.getName().replace('.', '/');
            } catch (Throwable t) {
                return "java/lang/Object";
            }
        }
    }

    /**
     * Minecraft 1.8.9 notch-name table for vanilla and Prism vanilla runtimes.
     * Forge (SRG) and Lunar (MCP) runtimes use readable class names and need no mapping.
     */
    public static final class Names {
        private static final String CLASS_TABLE =
            "net/minecraft/client/Minecraft|ave\n" +
            "net/minecraft/client/entity/AbstractClientPlayer|bet\n" +
            "net/minecraft/client/entity/EntityPlayerSP|bew\n" +
            "net/minecraft/client/gui/FontRenderer|avn\n" +
            "net/minecraft/client/gui/GuiIngame|avo\n" +
            "net/minecraft/client/gui/GuiScreen|axu\n" +
            "net/minecraft/client/gui/ScaledResolution|avr\n" +
            "net/minecraft/client/renderer/ItemRenderer|bfn\n" +
            "net/minecraft/client/renderer/RenderGlobal|bfr\n" +
            "net/minecraft/client/renderer/Tessellator|bfx\n" +
            "net/minecraft/client/renderer/WorldRenderer|bfd\n" +
            "net/minecraft/client/renderer/block/model/ItemCameraTransforms$TransformType|bgr$b\n" +
            "net/minecraft/client/renderer/chunk/ChunkCompileTaskGenerator|bhn\n" +
            "net/minecraft/client/renderer/chunk/CompiledChunk|bhq\n" +
            "net/minecraft/client/renderer/chunk/RenderChunk|bht\n" +
            "net/minecraft/client/renderer/culling/ICamera|bia\n" +
            "net/minecraft/client/renderer/entity/RenderManager|biu\n" +
            "net/minecraft/client/settings/GameSettings|avh\n" +
            "net/minecraft/client/settings/KeyBinding|avb\n" +
            "net/minecraft/entity/Entity|pk\n" +
            "net/minecraft/entity/EntityLivingBase|pr\n" +
            "net/minecraft/entity/player/EntityPlayer|wn\n" +
            "net/minecraft/init/Items|zy\n" +
            "net/minecraft/item/EnumAction|aba\n" +
            "net/minecraft/item/Item|zw\n" +
            "net/minecraft/item/ItemFishingRod|zq\n" +
            "net/minecraft/item/ItemStack|zx\n" +
            "net/minecraft/util/AxisAlignedBB|aug\n" +
            "net/minecraft/util/EnumWorldBlockLayer|adf\n" +
            "net/minecraft/util/FoodStats|xg\n";
        private static final String METHOD_TABLE =
            "avb|d|func_151470_d|isKeyDown\n" +
            "ave|A|func_71410_x|getMinecraft\n" +
            "ave|a|func_147108_a|displayGuiScreen\n" +
            "ave|ac|func_175606_aa|getRenderViewEntity\n" +
            "ave|ai|func_175610_ah|getDebugFPS\n" +
            "ave|av|func_71411_J|runGameLoop\n" +
            "ave|aw|func_147116_af|clickMouse\n" +
            "ave|s|func_71407_l|runTick\n" +
            "avn|a|func_175063_a|drawStringWithShadow\n" +
            "avn|a|func_175065_a|drawString\n" +
            "avn|a|func_78256_a|getStringWidth\n" +
            "avn|a|func_78263_a|getCharWidth\n" +
            "avn|a|func_78276_b|drawString\n" +
            "avo|a|func_175180_a|renderGameOverlay\n" +
            "avr|a|func_78326_a|getScaledWidth\n" +
            "avr|b|func_78328_b|getScaledHeight\n" +
            "axu|a|func_73863_a|drawScreen\n" +
            "axu|a|func_73864_a|mouseClicked\n" +
            "axu|a|func_73869_a|keyTyped\n" +
            "axu|b|func_73866_w_|initGui\n" +
            "axu|d|func_73868_f|doesGuiPauseGame\n" +
            "axu|e|func_73876_c|updateScreen\n" +
            "axu|k|func_146274_d|handleMouseInput\n" +
            "bew|av|func_70093_af|isSneaking\n" +
            "bew|d|func_70031_b|setSprinting\n" +
            "bfd|h|func_178989_h|getVertexCount\n" +
            "bfn|a|func_178098_a|doBowTransformations\n" +
            "bfn|a|func_178099_a|renderItem\n" +
            "bfn|a|func_178104_a|performDrinking\n" +
            "bfn|a|func_78440_a|renderItemInFirstPerson\n" +
            "bfn|b|func_178096_b|transformFirstPersonItem\n" +
            "bfn|d|func_178103_d|doBlockTransformations\n" +
            "bfr|a|func_180446_a|renderEntities\n" +
            "bhq|b|func_178491_b|isLayerEmpty\n" +
            "bht|a|func_178584_a|postRenderBlocks\n" +
            "bht|b|func_178581_b|rebuildChunk\n" +
            "bia|a|func_78546_a|isBoundingBoxInFrustum\n" +
            "pk|aR|func_174813_aQ|getEntityBoundingBox\n" +
            "pk|av|func_70093_af|isSneaking\n" +
            "pk|aw|func_70051_ag|isSprinting\n" +
            "pk|d|func_70031_b|setSprinting\n" +
            "pr|d|func_70031_b|setSprinting\n" +
            "pr|l|func_70678_g|getSwingProgress\n" +
            "wn|bR|func_71052_bv|getItemInUseCount\n" +
            "wn|bS|func_71039_bw|isUsingItem\n" +
            "wn|cl|func_71024_bL|getFoodStats\n" +
            "xg|a|func_75116_a|getFoodLevel\n" +
            "zx|b|func_77973_b|getItem\n" +
            "zx|l|func_77988_m|getMaxItemUseDuration\n" +
            "zx|m|func_77975_n|getItemUseAction\n";
        private static final String FIELD_TABLE =
            "avb|g|field_74512_d|keyCode\n" +
            "avb|h|field_74513_e|pressed\n" +
            "ave|ad|field_175622_Z|renderViewEntity\n" +
            "ave|ao|field_71470_ab|debugFPS\n" +
            "ave|h|field_71439_g|thePlayer\n" +
            "ave|k|field_71466_p|fontRendererObj\n" +
            "ave|m|field_71462_r|currentScreen\n" +
            "ave|t|field_71474_y|gameSettings\n" +
            "avh|Y|field_74351_w|keyBindForward\n" +
            "avh|Z|field_74370_x|keyBindLeft\n" +
            "avh|aa|field_74368_y|keyBindBack\n" +
            "avh|ab|field_74366_z|keyBindRight\n" +
            "avh|ac|field_74314_A|keyBindJump\n" +
            "avh|ad|field_74311_E|keyBindSneak\n" +
            "avh|ae|field_151444_V|keyBindSprint\n" +
            "avh|ax|field_74324_K|keyBindings\n" +
            "avh|g|field_74350_i|limitFramerate\n" +
            "avn|a|field_78288_b|FONT_HEIGHT\n" +
            "bfn|d|field_78453_b|itemToRender\n" +
            "pk|ah|field_70158_ak|ignoreFrustumCheck\n" +
            "pk|f|field_70121_D|boundingBox\n" +
            "pk|l|field_70153_n|riddenByEntity\n" +
            "pr|aV|field_70741_aB|unused180\n" +
            "wn|bl|field_71100_bB|foodStats\n" +
            "wn|g|field_71074_e|itemInUse\n" +
            "xg|a|field_75127_a|foodLevel\n" +
            "zy|g|field_151032_g|arrow\n";

        private static final Map<String, String> MCP_TO_OBF = new HashMap<String, String>();
        private static final Map<String, String> OBF_TO_MCP = new HashMap<String, String>();
        private static final Map<String, List<String>> METHOD_IDS = new HashMap<String, List<String>>();
        private static final Map<String, List<String>> FIELD_IDS = new HashMap<String, List<String>>();
        private static final Map<String, List<String>> FORWARD_METHODS = new HashMap<String, List<String>>();

        static {
            for (String line : CLASS_TABLE.split("\n")) {
                if (line.isEmpty()) {
                    continue;
                }
                String[] parts = line.split("\\|");
                if (parts.length != 2) {
                    continue;
                }
                MCP_TO_OBF.put(parts[0], parts[1]);
                OBF_TO_MCP.put(parts[1], parts[0]);
            }
            for (String line : METHOD_TABLE.split("\n")) {
                if (line.isEmpty()) {
                    continue;
                }
                String[] parts = line.split("\\|");
                if (parts.length < 4) {
                    continue;
                }
                String key = parts[0] + "#" + parts[1];
                add(METHOD_IDS, key, parts[2]);
                add(FORWARD_METHODS, parts[0] + "#" + parts[2], parts[1]);
                if (!parts[3].isEmpty()) {
                    add(FORWARD_METHODS, parts[0] + "#" + parts[3], parts[1]);
                }
            }
            for (String line : FIELD_TABLE.split("\n")) {
                if (line.isEmpty()) {
                    continue;
                }
                String[] parts = line.split("\\|");
                if (parts.length < 4) {
                    continue;
                }
                add(FIELD_IDS, parts[0] + "#" + parts[1], parts[2]);
            }
        }

        private Names() {
        }

        private static void add(Map<String, List<String>> map, String key, String value) {
            List<String> list = map.get(key);
            if (list == null) {
                list = new ArrayList<String>();
                map.put(key, list);
            }
            if (!list.contains(value)) {
                list.add(value);
            }
        }

        /** True when the runtime uses obfuscated vanilla 1.8.9 names. */
        public static boolean detectObf(ClassLoader loader) {
            if (loader == null) {
                return false;
            }
            String obf = toRuntimeDotted("net.minecraft.client.Minecraft");
            if ("net.minecraft.client.Minecraft".equals(obf)) {
                return false;
            }
            try {
                if (loader.getResource("net/minecraft/client/Minecraft.class") != null) {
                    return false;
                }
                if (loader.getResource(obf.replace('.', '/') + ".class") != null) {
                    return true;
                }
            } catch (Throwable ignored) {
                // Fall through to class lookup.
            }
            try {
                Class.forName("net.minecraft.client.Minecraft", false, loader);
                return false;
            } catch (Throwable ignored) {
                // Not an MCP/SRG runtime; check for the obfuscated Minecraft class.
            }
            try {
                Class.forName(obf, false, loader);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        public static String toMcpClass(String runtimeInternal) {
            String mcp = OBF_TO_MCP.get(runtimeInternal);
            return mcp == null ? runtimeInternal : mcp;
        }

        public static String toRuntimeClass(String mcpInternal) {
            String obf = MCP_TO_OBF.get(mcpInternal);
            return obf == null ? mcpInternal : obf;
        }

        public static String toRuntimeDotted(String mcpDotted) {
            return toRuntimeClass(mcpDotted.replace('.', '/')).replace('/', '.');
        }

        public static String toMcpDotted(String runtimeDotted) {
            return toMcpClass(runtimeDotted.replace('.', '/')).replace('/', '.');
        }

        public static boolean isRuntimeGameClass(String dotted) {
            return OBF_TO_MCP.containsKey(dotted.replace('.', '/'));
        }

        /** True when an internal class name is one of the obfuscated 1.8.9 game aliases. */
        public static boolean isObfClass(String runtimeInternal) {
            return runtimeInternal != null && OBF_TO_MCP.containsKey(runtimeInternal);
        }

        public static boolean classIs(String runtimeInternal, String mcpInternal) {
            if (runtimeInternal == null || mcpInternal == null) {
                return false;
            }
            return runtimeInternal.equals(mcpInternal)
                    || runtimeInternal.equals(MCP_TO_OBF.get(mcpInternal));
        }

        /** Candidate runtime method names for an MCP/func_ candidate list. */
        public static String[] runtimeMethodNames(String runtimeOwner, String[] names) {
            if (names == null) {
                return new String[0];
            }
            if (!OBF_TO_MCP.containsKey(runtimeOwner)) {
                return names;
            }
            List<String> out = new ArrayList<String>();
            for (String name : names) {
                List<String> mapped = FORWARD_METHODS.get(runtimeOwner + "#" + name);
                if (mapped != null) {
                    for (String m : mapped) {
                        if (!out.contains(m)) {
                            out.add(m);
                        }
                    }
                }
                if (!out.contains(name)) {
                    out.add(name);
                }
            }
            return out.toArray(new String[0]);
        }

        public static String[] runtimeDescriptors(String[] descriptors) {
            if (descriptors == null) {
                return new String[0];
            }
            String[] out = new String[descriptors.length];
            for (int i = 0; i < descriptors.length; i++) {
                out[i] = toRuntimeDesc(descriptors[i]);
            }
            return out;
        }

        /** Rewrites class names inside an MCP descriptor to obfuscated runtime names. */
        public static String toRuntimeDesc(String mcpDesc) {
            if (mcpDesc == null) {
                return null;
            }
            StringBuilder out = new StringBuilder(mcpDesc.length());
            int i = 0;
            while (i < mcpDesc.length()) {
                char c = mcpDesc.charAt(i);
                if (c == 'L') {
                    int end = mcpDesc.indexOf(';', i);
                    if (end < 0) {
                        out.append(mcpDesc.substring(i));
                        break;
                    }
                    out.append('L').append(toRuntimeClass(mcpDesc.substring(i + 1, end))).append(';');
                    i = end + 1;
                } else {
                    out.append(c);
                    i++;
                }
            }
            return out.toString();
        }

        /** Rewrites obfuscated class names inside a runtime descriptor back to MCP names. */
        public static String toMcpDesc(String runtimeDesc) {
            if (runtimeDesc == null) {
                return runtimeDesc;
            }
            StringBuilder out = new StringBuilder(runtimeDesc.length());
            int i = 0;
            while (i < runtimeDesc.length()) {
                char c = runtimeDesc.charAt(i);
                if (c == 'L') {
                    int end = runtimeDesc.indexOf(';', i);
                    if (end < 0) {
                        out.append(runtimeDesc.substring(i));
                        break;
                    }
                    out.append('L').append(toMcpClass(runtimeDesc.substring(i + 1, end))).append(';');
                    i = end + 1;
                } else {
                    out.append(c);
                    i++;
                }
            }
            return out.toString();
        }

        /** True when a declared runtime member name matches an MCP or func_/field_ candidate. */
        public static boolean memberMatches(Class<?> declaringClass, String declaredName, String candidate,
                                            boolean method) {
            if (declaringClass == null || declaredName == null || candidate == null) {
                return false;
            }
            if (declaredName.equals(candidate)) {
                return true;
            }
            String owner = declaringClass.getName().replace('.', '/');
            Map<String, List<String>> table = method ? METHOD_IDS : FIELD_IDS;
            List<String> ids = table.get(owner + "#" + declaredName);
            return ids != null && ids.contains(candidate);
        }

        /** Simple class name in MCP terms (maps an obfuscated class name back to its MCP name). */
        public static String mcpSimpleName(Class<?> type) {
            if (type == null) {
                return "";
            }
            String internal = type.getName().replace('.', '/');
            String mcp = OBF_TO_MCP.get(internal);
            if (mcp == null) {
                return type.getSimpleName();
            }
            int slash = mcp.lastIndexOf('/');
            String simple = slash >= 0 ? mcp.substring(slash + 1) : mcp;
            int dollar = simple.lastIndexOf('$');
            return dollar >= 0 ? simple.substring(dollar + 1) : simple;
        }
    }

    /** Shared bytecode assembly helpers for the patch classes. */
    public static final class Hooks {
        private Hooks() {
        }

        public static MethodNode findMethod(ClassNode owner, String[] names, String... descriptors) {
            String[] runtimeNames = Names.runtimeMethodNames(owner.name, names);
            String[] runtimeDescs = Names.isObfClass(owner.name)
                    ? Names.runtimeDescriptors(descriptors) : descriptors;
            if (runtimeNames != null) {
                for (String name : runtimeNames) {
                    for (MethodNode method : owner.methods) {
                        if (method.name.equals(name) && matchesDescriptor(method, runtimeDescs)) {
                            return method;
                        }
                    }
                }
            }
            for (MethodNode method : owner.methods) {
                if (matchesDescriptor(method, runtimeDescs)) {
                    return method;
                }
            }
            return null;
        }

        /** True when a runtime class internal name is the MCP class or its 1.8.9 obfuscated name. */
        public static boolean classIs(String runtimeOwner, String mcpInternal) {
            return Names.classIs(runtimeOwner, mcpInternal);
        }

        /** Runtime descriptor rewritten to MCP class names for matching. */
        public static String descToMcp(String runtimeDesc) {
            return Names.toMcpDesc(runtimeDesc);
        }

        private static boolean matchesDescriptor(MethodNode method, String[] descriptors) {
            if (descriptors == null || descriptors.length == 0) {
                return true;
            }
            for (String descriptor : descriptors) {
                if (method.desc.equals(descriptor)) {
                    return true;
                }
            }
            return false;
        }

        public static InsnList load(int opcode, int var) {
            InsnList list = new InsnList();
            list.add(new org.objectweb.asm.tree.VarInsnNode(opcode, var));
            return list;
        }

        public static InsnList invokeRuntime(String name, String descriptor) {
            InsnList list = new InsnList();
            list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RUNTIME, name, descriptor, false));
            return list;
        }

        public static void injectAtEntry(MethodNode method, InsnList call) {
            if (method.instructions == null || method.instructions.size() == 0) {
                method.instructions.add(new InsnNode(Opcodes.RETURN));
            }
            insertWrappedBefore(method, method.instructions.getFirst(), call);
        }

        public static void injectBeforeReturns(MethodNode method, InsnList call, boolean onlyLast) {
            AbstractInsnNode last = null;
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn.getOpcode() == Opcodes.RETURN) {
                    if (!onlyLast) {
                        insertWrappedBefore(method, insn, call);
                    } else {
                        last = insn;
                    }
                }
            }
            if (onlyLast && last != null) {
                insertWrappedBefore(method, last, call);
            }
        }

        public static void insertWrappedBefore(MethodNode method, AbstractInsnNode target, InsnList call) {
            LabelNode start = new LabelNode();
            LabelNode end = new LabelNode();
            LabelNode handler = new LabelNode();
            LabelNode after = new LabelNode();
            InsnList pre = new InsnList();
            pre.add(start);
            pre.add(call);
            pre.add(end);
            pre.add(new JumpInsnNode(Opcodes.GOTO, after));
            pre.add(handler);
            pre.add(new InsnNode(Opcodes.POP));
            pre.add(after);
            method.instructions.insertBefore(target, pre);
            method.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, "java/lang/Throwable"));
        }

        /**
         * Emits a guarded entry hook for a void method. If the called Runtime method returns
         * true, the method returns immediately; an exception or false falls through to the
         * original body.
         */
        public static void injectBooleanSkipAtEntry(MethodNode method, InsnList callReturningBoolean) {
            if (method.instructions == null || method.instructions.size() == 0) {
                method.instructions.add(new InsnNode(Opcodes.RETURN));
            }
            LabelNode start = new LabelNode();
            LabelNode original = new LabelNode();
            LabelNode end = new LabelNode();
            LabelNode handler = new LabelNode();
            InsnList pre = new InsnList();
            pre.add(start);
            pre.add(callReturningBoolean);
            pre.add(new JumpInsnNode(Opcodes.IFEQ, original));
            pre.add(new InsnNode(Opcodes.RETURN));
            pre.add(end);
            pre.add(handler);
            pre.add(new InsnNode(Opcodes.POP));
            pre.add(original);
            method.instructions.insert(pre);
            method.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, "java/lang/Throwable"));
        }

        public static InsnList concat(InsnList... lists) {
            InsnList all = new InsnList();
            for (InsnList list : lists) {
                all.add(list);
            }
            return all;
        }

        public static boolean hasMethod(ClassNode owner, String name, String descriptor) {
            for (MethodNode method : owner.methods) {
                if (method.name.equals(name) && method.desc.equals(descriptor)) {
                    return true;
                }
            }
            return false;
        }
    }
}
