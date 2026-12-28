package ai.injections.agent;

import ai.injections.agent.module.CpsModule;
import ai.injections.agent.module.Module;
import ai.injections.agent.module.ModuleManager;
import ai.injections.agent.render.HudRenderer;
import ai.injections.agent.render.Render2D;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runtime state for the injected agent. Every hook method catches Throwable itself and
 * is also wrapped in bytecode try/catch blocks, so a failed hook can never kill a tick.
 */
public final class Runtime {
    public static final String VERSION = "1.2.0";

    private static volatile Instrumentation instrumentation;
    private static volatile AgentConfig config;
    private static volatile AgentClassLoader agentClassLoader;
    private static volatile ClassLoader gameLoader;
    private static volatile ModuleManager modules;
    private static volatile HudRenderer hud;
    private static volatile GameBindings bindings;
    private static volatile boolean active;
    private static volatile Method clickGuiToggle;

    private static volatile boolean prevRightShift;
    private static final ThreadLocal<Float> PARTIAL_TICKS = new ThreadLocal<Float>();
    private static final ThreadLocal<Object> ACTIVE_CAMERA = new ThreadLocal<Object>();
    private static final AtomicInteger GL_GENERATION = new AtomicInteger();
    private static final ThreadLocal<GlCache> GL_CACHE = new ThreadLocal<GlCache>() {
        @Override
        protected GlCache initialValue() {
            return new GlCache();
        }
    };
    private static final AtomicInteger CULLED = new AtomicInteger();
    private static volatile int originalFramerate = -1;

    private Runtime() {
    }

    public static void initialize(Instrumentation inst, AgentConfig cfg, AgentClassLoader loader, ClassLoader mcLoader) {
        instrumentation = inst;
        config = cfg;
        agentClassLoader = loader;
        gameLoader = mcLoader;
        bindings = new GameBindings(mcLoader != null ? mcLoader
                : (loader != null ? loader : ClassLoader.getSystemClassLoader()));
        Render2D.init(gameLoader);
        ModuleManager manager = new ModuleManager();
        manager.load(cfg);
        modules = manager;
        hud = new HudRenderer();
        active = true;
        GL_GENERATION.incrementAndGet();
        clickGuiToggle = null;
        if (manager.isEnabled("perf")) {
            try {
                bindings.forceFramerate(260);
            } catch (Throwable t) {
                logOnce("framerate.initial", t);
            }
        }
        AgentLog.info("runtime initialized (modules=" + manager.all().size() + ")");
    }

    /** Reloads modules.json on a repeat injection; changes survive a game restart. */
    public static void reloadModules() {
        try {
            closeClickGuiIfOpen();
            AgentConfig cfg = config;
            if (cfg == null) {
                return;
            }
            ModuleManager manager = new ModuleManager();
            manager.load(cfg);
            modules = manager;
            GL_GENERATION.incrementAndGet();
            AgentLog.info("module state reloaded from modules.json");
        } catch (Throwable t) {
            AgentLog.error("reloadModules failed", t);
        }
    }

    public static void shutdown() {
        active = false;
        try {
            closeClickGuiIfOpen();
        } catch (Throwable ignored) {
            // Best effort on uninstall.
        }
        try {
            if (bindings != null) {
                bindings.restoreFramerate();
            }
        } catch (Throwable ignored) {
            // Best effort on uninstall.
        }
        modules = null;
        hud = null;
        active = false;
        AgentLog.info("runtime stopped");
    }

    public static Instrumentation getInstrumentation() {
        return instrumentation;
    }

    public static AgentClassLoader getAgentClassLoader() {
        return agentClassLoader;
    }

    public static ClassLoader getGameLoader() {
        return gameLoader;
    }

    public static ModuleManager getModules() {
        return modules;
    }

    public static boolean isActive() {
        return active;
    }

    public static void logOnce(String key, Throwable t) {
        AgentLog.once(key, t == null ? key : t.toString());
    }

    private static boolean perfActive() {
        ModuleManager m = modules;
        return active && m != null && m.isEnabled("perf");
    }

    public static boolean animationsEnabled() {
        ModuleManager m = modules;
        return active && m != null && m.isEnabled("animations");
    }

    public static void onModuleToggled(String id, boolean enabled) {
        try {
            if ("perf".equals(id)) {
                if (enabled) {
                    if (bindings != null) {
                        bindings.forceFramerate(260);
                    }
                } else if (bindings != null) {
                    bindings.restoreFramerate();
                }
                GL_GENERATION.incrementAndGet();
            }
        } catch (Throwable t) {
            logOnce("module.toggle." + id, t);
        }
    }

    // ------------------------------------------------------------------
    // Bytecode hooks
    // ------------------------------------------------------------------

    /** GuiIngame.renderGameOverlay final return. */
    public static void onHudRender() {
        try {
            HudRenderer renderer = hud;
            if (active && renderer != null) {
                renderer.render();
            }
        } catch (Throwable t) {
            logOnce("hook.hud", t);
        }
    }

    /** Minecraft.runTick entry: edge-detect right shift and toggle the ClickGui. */
    public static void onKeyTick(Object mc) {
        try {
            if (!active || mc == null) {
                return;
            }
            boolean down = isRawKeyDown(54);
            if (down && !prevRightShift) {
                toggleClickGui(mc);
            }
            prevRightShift = down;
        } catch (Throwable t) {
            logOnce("hook.key", t);
        }
    }

    /** Minecraft.runTick entry: tick enabled modules (auto sprint lives here). */
    public static void onSprintTick(Object mc) {
        try {
            ModuleManager manager = modules;
            if (active && manager != null && mc != null) {
                manager.tick();
            }
        } catch (Throwable t) {
            logOnce("hook.sprint", t);
        }
    }

    /** Minecraft.clickMouse entry: left click into the rolling CPS deque. */
    public static void onLeftClick() {
        try {
            ModuleManager manager = modules;
            if (active && manager != null) {
                manager.recordClick();
            }
        } catch (Throwable t) {
            logOnce("hook.click", t);
        }
    }

    /** Minecraft.runGameLoop exit, after the frame counter block. */
    public static void onFrame(Object mc) {
        try {
            if (!active) {
                return;
            }
            GL_GENERATION.incrementAndGet();
            if (perfActive() && mc != null && bindings != null) {
                bindings.forceFramerate(260);
            }
        } catch (Throwable t) {
            logOnce("hook.frame", t);
        }
    }

    private static void toggleClickGui(Object mc) {
        try {
            if (!active || mc == null) {
                return;
            }
            Method toggle = clickGuiToggle;
            if (toggle == null) {
                AgentClassLoader loader = agentClassLoader;
                if (loader == null) {
                    return;
                }
                Class<?> gui = Class.forName("ai.injections.agent.gui.ClickGui", true, loader);
                toggle = gui.getMethod("toggle", Object.class);
                clickGuiToggle = toggle;
            }
            toggle.invoke(null, mc);
        } catch (Throwable t) {
            logOnce("hook.clickgui.toggle", t);
        }
    }

    private static void closeClickGuiIfOpen() throws Exception {
        Object current = getCurrentScreen();
        if (current != null && current.getClass().getName().equals("ai.injections.agent.gui.ClickGui")) {
            displayGuiScreen(null);
        }
    }

    // ------------------------------------------------------------------
    // GL state cache for GlStatePatch
    // ------------------------------------------------------------------

    public static boolean isRedundantBindTexture(int target, int texture) {
        if (!perfActive()) {
            return false;
        }
        try {
            GlCache cache = cache();
            int prev = cache.textures.get(target, Integer.MIN_VALUE);
            if (prev == texture) {
                return true;
            }
            cache.textures.put(target, texture);
        } catch (Throwable t) {
            logOnce("gl.bind", t);
        }
        return false;
    }

    public static boolean isRedundantEnable(int cap) {
        if (!perfActive()) {
            return false;
        }
        try {
            GlCache cache = cache();
            int prev = cache.caps.get(cap, -1);
            if (prev == 1) {
                return true;
            }
            cache.caps.put(cap, 1);
        } catch (Throwable t) {
            logOnce("gl.enable", t);
        }
        return false;
    }

    public static boolean isRedundantDisable(int cap) {
        if (!perfActive()) {
            return false;
        }
        try {
            GlCache cache = cache();
            int prev = cache.caps.get(cap, -1);
            if (prev == 0) {
                return true;
            }
            cache.caps.put(cap, 0);
        } catch (Throwable t) {
            logOnce("gl.disable", t);
        }
        return false;
    }

    public static boolean isRedundantBlendFunc(int src, int dst) {
        if (!perfActive()) {
            return false;
        }
        try {
            GlCache cache = cache();
            if (cache.blendSrc == src && cache.blendDst == dst) {
                return true;
            }
            cache.blendSrc = src;
            cache.blendDst = dst;
        } catch (Throwable t) {
            logOnce("gl.blend", t);
        }
        return false;
    }

    private static GlCache cache() {
        GlCache cache = GL_CACHE.get();
        int generation = GL_GENERATION.get();
        if (cache.generation != generation) {
            cache.clear();
            cache.generation = generation;
        }
        return cache;
    }

    // ------------------------------------------------------------------
    // EntityCullPatch
    // ------------------------------------------------------------------

    public static void onRenderEntitiesStart(Object camera) {
        try {
            if (camera == null) {
                ACTIVE_CAMERA.remove();
            } else {
                ACTIVE_CAMERA.set(camera);
            }
        } catch (Throwable t) {
            logOnce("hook.camera", t);
        }
    }

    public static boolean shouldCullEntity(Object entity) {
        if (!perfActive() || entity == null) {
            return false;
        }
        try {
            GameBindings b = bindings;
            Object camera = ACTIVE_CAMERA.get();
            if (b == null || camera == null) {
                return false;
            }
            Object view = b.getRenderViewEntity();
            if (entity == view) {
                return false;
            }
            if (b.readBoolean(entity, "ignoreFrustumCheck", "field_70158_ak")) {
                return false;
            }
            Object ridden = b.readField(entity, "riddenByEntity", "field_70153_n");
            if (ridden != null && ridden == b.getPlayer()) {
                return false;
            }
            Object box = b.getEntityBoundingBox(entity);
            if (box == null) {
                return false;
            }
            Method method = b.cameraFrustumMethod(camera.getClass());
            if (method == null) {
                return false;
            }
            Object result = method.invoke(camera, box);
            if (result instanceof Boolean && !((Boolean) result).booleanValue()) {
                CULLED.incrementAndGet();
                return true;
            }
        } catch (Throwable t) {
            logOnce("hook.cull", t);
        }
        return false;
    }

    // ------------------------------------------------------------------
    // ChunkPatch
    // ------------------------------------------------------------------

    public static Object[] getWorldBlockLayers() {
        try {
            GameBindings b = bindings;
            if (b != null) {
                return b.worldBlockLayers();
            }
        } catch (Throwable t) {
            logOnce("hook.chunk.layers", t);
        }
        return null;
    }

    /** Postpones GETSTATIC values() clone allocation; loop bound is cached in the array. */
    public static Object getReusableTessellator() {
        try {
            GameBindings b = bindings;
            if (b != null) {
                return b.reusableTessellator();
            }
        } catch (Throwable t) {
            logOnce("hook.chunk.tess", t);
        }
        return null;
    }

    public static boolean shouldSkipChunkLayer(Object layer, Object worldRenderer, Object compiledChunk) {
        if (!perfActive()) {
            return false;
        }
        try {
            GameBindings b = bindings;
            if (b == null || layer == null) {
                return false;
            }
            if (compiledChunk != null) {
                Method m = b.compiledChunkIsEmptyMethod(compiledChunk.getClass());
                if (m != null) {
                    Object empty = m.invoke(compiledChunk, layer);
                    if (empty instanceof Boolean && ((Boolean) empty).booleanValue()) {
                        return true;
                    }
                }
            }
            if (worldRenderer != null) {
                Method m = b.vertexCountMethod(worldRenderer.getClass());
                if (m != null) {
                    Object count = m.invoke(worldRenderer);
                    if (count instanceof Number && ((Number) count).intValue() <= 0) {
                        return true;
                    }
                }
            }
        } catch (Throwable t) {
            logOnce("hook.chunk.skip", t);
        }
        return false;
    }

    // ------------------------------------------------------------------
    // ItemRendererPatch (1.7 animations)
    // ------------------------------------------------------------------

    public static void onFirstPersonStart(Object itemRenderer, float partialTicks) {
        try {
            PARTIAL_TICKS.set(Float.valueOf(partialTicks));
        } catch (Throwable t) {
            logOnce("hook.anim.start", t);
        }
    }

    /** Replaces transformFirstPersonItem with a lower, slower-equip 1.7 placement. */
    public static boolean applyLegacyFirstPersonTransform(Object itemRenderer, float equipProgress, float swingProgress) {
        if (!animationsEnabled()) {
            return false;
        }
        boolean applied = false;
        try {
            GameBindings b = bindings;
            if (b == null || !b.glReady()) {
                return false;
            }
            float f = Math.max(0.0f, Math.min(1.0f, equipProgress));
            float slowed = (float) Math.sqrt(f);
            float swing = Math.max(0.0f, Math.min(1.0f, swingProgress));
            b.glTranslatef(0.56f, -0.56f, -0.72f);
            applied = true;
            b.glTranslatef(0.0f, slowed * -0.72f, 0.0f);
            b.glRotatef(45.0f, 0.0f, 1.0f, 0.0f);
            float s1 = (float) Math.sin(swing * swing * Math.PI);
            float s2 = (float) Math.sin(Math.sqrt(swing) * Math.PI);
            b.glRotatef(s1 * -20.0f, 0.0f, 1.0f, 0.0f);
            b.glRotatef(s2 * -20.0f, 0.0f, 0.0f, 1.0f);
            b.glRotatef(s2 * -80.0f, 1.0f, 0.0f, 0.0f);
            b.glScalef(0.4f, 0.4f, 0.4f);
            return true;
        } catch (Throwable t) {
            logOnce("hook.anim.transform", t);
            return applied;
        }
    }

    /** Replaces doBowTransformations with the old draw pose. */
    public static boolean applyLegacyBowTransform(Object itemRenderer, float partialTicks, Object player) {
        if (!animationsEnabled()) {
            return false;
        }
        boolean applied = false;
        try {
            GameBindings b = bindings;
            if (b == null || !b.glReady()) {
                return false;
            }
            b.glRotatef(-18.0f, 0.0f, 0.0f, 1.0f);
            applied = true;
            b.glRotatef(-12.0f, 0.0f, 1.0f, 0.0f);
            b.glRotatef(-8.0f, 1.0f, 0.0f, 0.0f);
            b.glTranslatef(-0.9f, 0.2f, 0.0f);
            float f = b.bowDrawTicks(itemRenderer, player, partialTicks);
            float f1 = f / 20.0f;
            f1 = (f1 * f1 + f1 * 2.0f) / 3.0f;
            if (f1 > 1.0f) {
                f1 = 1.0f;
            }
            if (f1 < 0.0f) {
                f1 = 0.0f;
            }
            if (f1 > 0.1f) {
                float f2 = (float) Math.sin((f - 0.1f) * 1.3f);
                float f3 = f1 - 0.1f;
                float f4 = f2 * f3;
                b.glTranslatef(0.0f, f4 * 0.01f, 0.0f);
            }
            b.glTranslatef(0.0f, -0.12f * f1, f1 * 0.1f);
            b.glRotatef(-24.0f * f1, 0.0f, 0.0f, 1.0f);
            b.glScalef(1.0f, 1.0f, 1.0f + f1 * 0.2f);
            return true;
        } catch (Throwable t) {
            logOnce("hook.anim.bow", t);
            return applied;
        }
    }

    /** Draws an arrow nocked and pulled toward the hand during the old bow draw. */
    public static void renderLegacyArrow(Object itemRenderer, float partialTicks) {
        if (!animationsEnabled()) {
            return;
        }
        boolean pushed = false;
        try {
            GameBindings b = bindings;
            if (b == null || !b.glReady() || itemRenderer == null) {
                return;
            }
            Object player = b.getPlayer();
            if (player == null) {
                return;
            }
            Object held = b.itemToRender(itemRenderer);
            int use = b.getItemInUseCount(player);
            if (held == null || use <= 0) {
                return;
            }
            int max = b.maxItemUseDuration(held);
            float f = max - (use - partialTicks + 1.0f);
            float pull = Math.max(0.0f, Math.min(1.0f, f / 20.0f));
            Object arrow = b.arrowStack();
            Object transform = b.firstPersonTransform();
            if (arrow == null || transform == null) {
                return;
            }
            b.glPushMatrix();
            pushed = true;
            b.glTranslatef(0.0f, -0.05f * pull, 0.05f + 0.34f * pull);
            b.glRotatef(-12.0f * pull, 1.0f, 0.0f, 0.0f);
            b.glRotatef(180.0f, 0.0f, 1.0f, 0.0f);
            b.renderHeldItem(itemRenderer, player, arrow, transform);
        } catch (Throwable t) {
            logOnce("hook.anim.arrow", t);
        } finally {
            if (pushed) {
                try {
                    bindings.glPopMatrix();
                } catch (Throwable ignored) {
                    // Matrix stack restore is best effort after a render failure.
                }
            }
        }
    }

    /** Replaces performDrinking with the old eating bob or old potion tilt. */
    public static boolean applyLegacyUseTransform(Object itemRenderer, Object player, float partialTicks) {
        if (!animationsEnabled()) {
            return false;
        }
        boolean applied = false;
        try {
            GameBindings b = bindings;
            if (b == null || !b.glReady() || itemRenderer == null || player == null) {
                return false;
            }
            Object held = b.itemToRender(itemRenderer);
            int use = b.getItemInUseCount(player);
            if (held == null || use <= 0) {
                return false;
            }
            int max = Math.max(1, b.maxItemUseDuration(held));
            float f = (float) use - partialTicks + 1.0f;
            float f1 = Math.max(0.0f, Math.min(1.0f, f / max));
            float bob = Math.abs((float) Math.cos(f / 4.0f * (float) Math.PI) * 0.1f);
            if (f1 >= 0.8f) {
                bob = 0.0f;
            }
            float tilt = 1.0f - (float) Math.pow(f1, 27.0);
            String action = b.itemUseAction(held);
            b.glTranslatef(0.0f, bob, 0.0f);
            applied = true;
            if ("DRINK".equals(action)) {
                // Old potion tilt: lift and roll the bottle toward the mouth.
                b.glTranslatef(tilt * 0.50f, tilt * -0.52f, tilt * -0.10f);
                b.glRotatef(tilt * -90.0f, 0.0f, 0.0f, 1.0f);
                b.glRotatef(tilt * 12.0f, 1.0f, 0.0f, 0.0f);
                b.glRotatef(tilt * 28.0f, 0.0f, 1.0f, 0.0f);
            } else {
                // Old eating bob: food rises slower and bobs while chewing.
                b.glTranslatef(tilt * 0.56f, tilt * -0.50f, 0.0f);
                b.glRotatef(tilt * 35.0f, 0.0f, 1.0f, 0.0f);
                b.glRotatef(tilt * 18.0f, 0.0f, 0.0f, 1.0f);
                float chew = (float) Math.sin(f * 0.9f) * f1;
                b.glTranslatef(0.0f, chew * 0.035f, 0.0f);
                b.glRotatef(chew * 6.0f, 1.0f, 0.0f, 0.0f);
            }
            return true;
        } catch (Throwable t) {
            logOnce("hook.anim.use", t);
            return applied;
        }
    }

    /** Replaces doBlockTransformations with the old block-hit swing while using an item. */
    public static boolean applyLegacyBlockHit(Object itemRenderer) {
        if (!animationsEnabled()) {
            return false;
        }
        boolean applied = false;
        try {
            GameBindings b = bindings;
            if (b == null || !b.glReady()) {
                return false;
            }
            b.glTranslatef(-0.5f, 0.2f, 0.0f);
            applied = true;
            b.glRotatef(30.0f, 0.0f, 1.0f, 0.0f);
            b.glRotatef(-80.0f, 1.0f, 0.0f, 0.0f);
            b.glRotatef(60.0f, 0.0f, 1.0f, 0.0f);
            Float partial = PARTIAL_TICKS.get();
            float pt = partial == null ? 1.0f : partial.floatValue();
            Object player = b.getPlayer();
            float swing = player == null ? 0.0f : b.swingProgress(player, pt);
            swing = Math.max(0.0f, Math.min(1.0f, swing));
            if (swing > 0.0f) {
                float s1 = (float) Math.sin(swing * swing * Math.PI);
                float s2 = (float) Math.sin(Math.sqrt(swing) * Math.PI);
                b.glTranslatef(s2 * -0.18f, s1 * 0.12f, s2 * 0.10f);
                b.glRotatef(s2 * -32.0f, 0.0f, 0.0f, 1.0f);
                b.glRotatef(s1 * -22.0f, 1.0f, 0.0f, 0.0f);
                b.glRotatef(s2 * 18.0f, 0.0f, 1.0f, 0.0f);
            }
            return true;
        } catch (Throwable t) {
            logOnce("hook.anim.block", t);
            return applied;
        }
    }

    /** Entry hook for renderItem: old fishing-rod cast pose. */
    public static void applyLegacyRodCast(Object itemRenderer, Object heldStack) {
        if (!animationsEnabled() || heldStack == null) {
            return;
        }
        try {
            GameBindings b = bindings;
            if (b == null || !b.glReady()) {
                return;
            }
            if (!b.isFishingRod(heldStack)) {
                return;
            }
            b.glRotatef(180.0f, 0.0f, 1.0f, 0.0f);
            b.glTranslatef(0.18f, -0.12f, -0.05f);
            b.glRotatef(-28.0f, 1.0f, 0.0f, 0.0f);
            Object player = b.getPlayer();
            if (player != null && b.isUsingItem(player)) {
                b.glTranslatef(0.0f, 0.08f, -0.16f);
                b.glRotatef(-18.0f, 0.0f, 0.0f, 1.0f);
            }
        } catch (Throwable t) {
            logOnce("hook.anim.rod", t);
        }
    }

    // ------------------------------------------------------------------
    // Game bindings used by modules, GUI and hooks
    // ------------------------------------------------------------------

    public static Object getMinecraft() {
        try {
            return bindings == null ? null : bindings.mc();
        } catch (Throwable t) {
            logOnce("bind.mc", t);
            return null;
        }
    }

    public static Object getPlayer() {
        try {
            return bindings == null ? null : bindings.getPlayer();
        } catch (Throwable t) {
            logOnce("bind.player", t);
            return null;
        }
    }

    public static Object getCurrentScreen() {
        try {
            return bindings == null ? null : bindings.currentScreen();
        } catch (Throwable t) {
            logOnce("bind.screen", t);
            return null;
        }
    }

    public static void displayGuiScreen(Object screen) {
        try {
            if (bindings != null) {
                bindings.displayGuiScreen(screen);
            }
        } catch (Throwable t) {
            logOnce("bind.displayscreen", t);
        }
    }

    public static int scaledWidth() {
        try {
            return bindings == null ? 854 : bindings.scaledWidth();
        } catch (Throwable t) {
            return 854;
        }
    }

    public static int scaledHeight() {
        try {
            return bindings == null ? 480 : bindings.scaledHeight();
        } catch (Throwable t) {
            return 480;
        }
    }

    public static int stringWidth(String text) {
        try {
            return bindings == null ? (text == null ? 0 : text.length() * 6) : bindings.stringWidth(text);
        } catch (Throwable t) {
            return text == null ? 0 : text.length() * 6;
        }
    }

    public static int fontHeight() {
        try {
            int h = bindings == null ? 9 : bindings.fontHeight();
            return h > 0 ? h : 9;
        } catch (Throwable t) {
            return 9;
        }
    }

    public static void drawString(String text, float x, float y, int rgb, boolean shadow) {
        try {
            if (bindings != null) {
                bindings.drawString(text, (int) x, (int) y, rgb, shadow);
            }
        } catch (Throwable t) {
            logOnce("bind.font.draw", t);
        }
    }

    public static boolean isMouseButtonDown(int button) {
        try {
            return bindings != null && bindings.isMouseButtonDown(button);
        } catch (Throwable t) {
            logOnce("bind.mouse", t);
            return false;
        }
    }

    public static int mouseWheel() {
        try {
            return bindings == null ? 0 : bindings.mouseWheel();
        } catch (Throwable t) {
            return 0;
        }
    }

    public static int getDebugFps() {
        try {
            return bindings == null ? 0 : bindings.debugFps();
        } catch (Throwable t) {
            return 0;
        }
    }

    public static boolean isRawKeyDown(int keyCode) {
        try {
            return bindings != null && bindings.isRawKeyDown(keyCode);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isBindingDown(String binding, int fallbackKeyCode) {
        try {
            return bindings != null && bindings.isBindingDown(binding, fallbackKeyCode);
        } catch (Throwable t) {
            logOnce("bind.keybinding." + binding, t);
            return false;
        }
    }

    public static boolean isSneaking(Object player) {
        return bindings != null && bindings.isSneaking(player);
    }

    public static float getMoveForward(Object player) {
        return bindings == null ? 0.0f : bindings.moveForward(player);
    }

    public static boolean isSprinting(Object player) {
        return bindings != null && bindings.isSprinting(player);
    }

    public static void setSprinting(Object player, boolean value) {
        if (bindings != null) {
            bindings.setSprinting(player, value);
        }
    }

    public static int getFoodLevel(Object player) {
        return bindings == null ? 0 : bindings.foodLevel(player);
    }

    // ------------------------------------------------------------------
    // Reflection bindings
    // ------------------------------------------------------------------

    static final class GameBindings {
        private final ClassLoader loader;
        private final boolean obf;
        private Class<?> mcClass;
        private Class<?> guiScreenClass;
        private Class<?> fontClass;
        private Class<?> scaledClass;
        private Class<?> keyBindingClass;
        private Class<?> gameSettingsClass;
        private Class<?> mouseClass;
        private Class<?> keyboardClass;
        private Class<?> glClass;
        private Class<?> itemClass;
        private Class<?> itemStackClass;
        private Class<?> enumBlockLayerClass;
        private Class<?> tessellatorClass;
        private Class<?> fishingRodClass;
        private Class<?> cameraInterface;

        private Method getMinecraft;
        private Method displayGuiScreen;
        private Method getDebugFps;
        private Method debugFpsFieldGetter;
        private Field debugFpsField;
        private Method stringWidth;
        private Method fontHeight;
        private Method drawString;
        private Method drawStringShadow;
        private Field fontField;
        private Field fontHeightField;
        private boolean drawStringShadowFloatCoords;
        private boolean drawStringFloatCoords;
        private Constructor<?> scaledCtor;
        private Method scaledWidth;
        private Method scaledHeight;
        private Field currentScreenField;
        private Field playerField;
        private Field gameSettingsField;
        private Field renderViewField;

        private Method glPushMatrix;
        private Method glPopMatrix;
        private Method glTranslatef;
        private Method glRotatef;
        private Method glScalef;
        private boolean glResolved;

        private final Map<String, Method> methodCache = new HashMap<String, Method>();
        private final Map<String, Field> fieldCache = new HashMap<String, Field>();
        private boolean fontResolved;
        private boolean keyBindingResolved;
        private Method kbIsDown;
        private Field kbPressedField;
        private Field kbKeyCodeField;
        private Field kbArrayField;
        private Object[] blockLayers;
        private Object reusableTessellator;
        private boolean tessellatorTried;
        private Object arrowStack;
        private Object firstPersonTransform;
        private boolean arrowTried;
        private Method renderItemMethod;
        private boolean renderItemTried;
        private Constructor<?> itemStackCtor;
        private boolean itemStackCtorTried;

        GameBindings(ClassLoader loader) {
            this.loader = loader;
            this.obf = TransformerRegistry.Names.detectObf(loader);
        }

        Class<?> load(String name) {
            try {
                String runtimeName = obf ? TransformerRegistry.Names.toRuntimeDotted(name) : name;
                return Class.forName(runtimeName, false, loader);
            } catch (Throwable t) {
                return null;
            }
        }

        private Class<?> mcClass() {
            if (mcClass == null) {
                mcClass = load("net.minecraft.client.Minecraft");
            }
            return mcClass;
        }

        Object mc() throws Exception {
            Class<?> cls = mcClass();
            if (cls == null) {
                return null;
            }
            if (getMinecraft == null) {
                getMinecraft = namedMethod(cls, new String[]{"getMinecraft", "func_71410_x"}, cls);
                if (getMinecraft == null) {
                    for (Method m : cls.getDeclaredMethods()) {
                        if (Modifier.isStatic(m.getModifiers()) && m.getParameterTypes().length == 0
                                && cls.isAssignableFrom(m.getReturnType())) {
                            getMinecraft = accessible(m);
                            break;
                        }
                    }
                }
            }
            return getMinecraft == null ? null : getMinecraft.invoke(null);
        }

        private Object gameSettings() throws Exception {
            Object mc = mc();
            if (mc == null) {
                return null;
            }
            if (gameSettingsClass == null) {
                gameSettingsClass = load("net.minecraft.client.settings.GameSettings");
            }
            if (gameSettingsField == null) {
                gameSettingsField = findField(mc.getClass(), new String[]{"gameSettings", "field_71474_y"}, "GameSettings");
                accessible(gameSettingsField);
            }
            return gameSettingsField == null ? null : gameSettingsField.get(mc);
        }

        Object getPlayer() throws Exception {
            Object mc = mc();
            if (mc == null) {
                return null;
            }
            if (playerField == null) {
                playerField = findField(mc.getClass(), new String[]{"thePlayer", "field_71439_g"}, "EntityPlayerSP");
                if (playerField == null) {
                    playerField = findField(mc.getClass(), new String[]{"thePlayer", "field_71439_g"}, "EntityPlayer");
                }
                accessible(playerField);
            }
            return playerField == null ? null : playerField.get(mc);
        }

        Object getRenderViewEntity() throws Exception {
            Object mc = mc();
            if (mc == null) {
                return null;
            }
            if (renderViewField == null) {
                Method m = namedMethod(mc.getClass(), new String[]{"getRenderViewEntity", "func_175606_aa"}, null);
                if (m != null) {
                    try {
                        return m.invoke(mc);
                    } catch (Throwable ignored) {
                        // Fall through to the player.
                    }
                }
                renderViewField = findField(mc.getClass(), new String[]{"renderViewEntity", "field_175622_Z"}, null);
                accessible(renderViewField);
            }
            return renderViewField == null ? getPlayer() : renderViewField.get(mc);
        }

        Object currentScreen() throws Exception {
            Object mc = mc();
            if (mc == null) {
                return null;
            }
            if (guiScreenClass == null) {
                guiScreenClass = load("net.minecraft.client.gui.GuiScreen");
            }
            if (currentScreenField == null) {
                currentScreenField = findField(mc.getClass(), new String[]{"currentScreen", "field_71462_r"}, "GuiScreen");
                accessible(currentScreenField);
            }
            return currentScreenField == null ? null : currentScreenField.get(mc);
        }

        void displayGuiScreen(Object screen) throws Exception {
            Object mc = mc();
            if (mc == null) {
                return;
            }
            if (guiScreenClass == null) {
                guiScreenClass = load("net.minecraft.client.gui.GuiScreen");
            }
            if (displayGuiScreen == null) {
                displayGuiScreen = namedMethod(mc.getClass(), new String[]{"displayGuiScreen", "func_147108_a"},
                        void.class, guiScreenClass != null ? guiScreenClass : Object.class);
            }
            if (displayGuiScreen != null) {
                displayGuiScreen.invoke(mc, screen);
            }
        }

        int scaledWidth() throws Exception {
            resolveScaled();
            if (scaledCtor == null || scaledWidth == null) {
                return 854;
            }
            Object mc = mc();
            if (mc == null) {
                return 854;
            }
            Object sr = scaledCtor.newInstance(mc);
            return ((Number) scaledWidth.invoke(sr)).intValue();
        }

        int scaledHeight() throws Exception {
            resolveScaled();
            if (scaledCtor == null || scaledHeight == null) {
                return 480;
            }
            Object mc = mc();
            if (mc == null) {
                return 480;
            }
            Object sr = scaledCtor.newInstance(mc);
            return ((Number) scaledHeight.invoke(sr)).intValue();
        }

        private void resolveScaled() {
            if (scaledClass != null) {
                return;
            }
            scaledClass = load("net.minecraft.client.gui.ScaledResolution");
            Class<?> cls = mcClass();
            if (scaledClass == null || cls == null) {
                scaledClass = Void.class;
                return;
            }
            try {
                scaledCtor = scaledClass.getDeclaredConstructor(cls);
                scaledCtor.setAccessible(true);
            } catch (Throwable ignored) {
                scaledCtor = null;
            }
            scaledWidth = namedMethod(scaledClass, new String[]{"getScaledWidth", "func_78326_a"}, int.class);
            scaledHeight = namedMethod(scaledClass, new String[]{"getScaledHeight", "func_78328_b"}, int.class);
        }

        private Object fontRenderer() throws Exception {
            if (fontClass == null) {
                fontClass = load("net.minecraft.client.gui.FontRenderer");
            }
            Object mc = mc();
            if (mc == null) {
                return null;
            }
            if (fontField == null) {
                fontField = findField(mc.getClass(), new String[]{"fontRendererObj", "fontRenderer", "field_71466_p"},
                        "FontRenderer");
                accessible(fontField);
            }
            return fontField == null ? null : fontField.get(mc);
        }

        private void resolveFont() {
            if (fontResolved) {
                return;
            }
            fontResolved = true;
            try {
                Object fr = fontRenderer();
                if (fr == null) {
                    return;
                }
                fontClass = fr.getClass();
                stringWidth = namedMethod(fontClass, new String[]{"getStringWidth", "func_78256_a"}, int.class, String.class);
                fontHeight = namedMethod(fontClass, new String[]{"getFontHeight", "func_78263_a"}, int.class);
                drawStringShadow = namedMethod(fontClass, new String[]{"drawStringWithShadow", "func_175063_a"}, null,
                        String.class, float.class, float.class, int.class);
                if (drawStringShadow != null) {
                    drawStringShadowFloatCoords = true;
                } else {
                    drawStringShadow = namedMethod(fontClass, new String[]{"drawStringWithShadow"}, null,
                            String.class, int.class, int.class, int.class);
                    drawStringShadowFloatCoords = false;
                }
                drawString = namedMethod(fontClass, new String[]{"drawString", "func_78276_b"}, null,
                        String.class, int.class, int.class, int.class);
                if (drawString == null) {
                    drawString = namedMethod(fontClass, new String[]{"drawString", "func_175065_a"}, null,
                            String.class, float.class, float.class, int.class);
                    drawStringFloatCoords = drawString != null;
                }
                if (drawStringShadow == null) {
                    drawStringShadow = drawString;
                    drawStringShadowFloatCoords = false;
                }
                if (drawString == null) {
                    drawString = drawStringShadow;
                }
                fontHeightField = findField(fontClass, new String[]{"FONT_HEIGHT", "field_78288_b"}, "int");
                accessible(fontHeightField);
            } catch (Throwable t) {
                logOnce("bind.font", t);
            }
        }

        int stringWidth(String text) throws Exception {
            resolveFont();
            if (stringWidth == null) {
                return text == null ? 0 : text.length() * 6;
            }
            Object fr = fontRenderer();
            if (fr == null) {
                return text == null ? 0 : text.length() * 6;
            }
            Object value = stringWidth.invoke(fr, text == null ? "" : text);
            return value instanceof Number ? ((Number) value).intValue() : 0;
        }

        int fontHeight() throws Exception {
            resolveFont();
            Object fr = fontRenderer();
            if (fr == null) {
                return 9;
            }
            if (fontHeight != null) {
                Object value = fontHeight.invoke(fr);
                if (value instanceof Number) {
                    return ((Number) value).intValue();
                }
            }
            if (fontHeightField != null && fontHeightField.getType() == int.class) {
                return fontHeightField.getInt(fr);
            }
            return 9;
        }

        void drawString(String text, int x, int y, int rgb, boolean shadow) throws Exception {
            resolveFont();
            Object fr = fontRenderer();
            if (fr == null) {
                return;
            }
            Method m = shadow && drawStringShadow != null ? drawStringShadow : drawString;
            if (m == null) {
                m = drawStringShadow;
            }
            if (m != null) {
                if ((m == drawStringShadow && drawStringShadowFloatCoords) || (m == drawString && drawStringFloatCoords)) {
                    m.invoke(fr, text, Float.valueOf((float) x), Float.valueOf((float) y), Integer.valueOf(rgb & 0xFFFFFF));
                } else {
                    m.invoke(fr, text, Integer.valueOf(x), Integer.valueOf(y), Integer.valueOf(rgb & 0xFFFFFF));
                }
            }
        }

        int debugFps() throws Exception {
            Object mc = mc();
            Class<?> cls = mcClass();
            if (mc == null || cls == null) {
                return 0;
            }
            if (getDebugFps == null && debugFpsField == null) {
                getDebugFps = namedMethod(cls, new String[]{"getDebugFPS", "func_175610_ah"}, int.class);
                if (getDebugFps == null) {
                    debugFpsField = findField(cls, new String[]{"debugFPS", "field_71470_ab"}, null);
                    accessible(debugFpsField);
                }
            }
            if (getDebugFps != null) {
                Object target = Modifier.isStatic(getDebugFps.getModifiers()) ? null : mc;
                Object value = getDebugFps.invoke(target);
                return value instanceof Number ? Math.max(0, ((Number) value).intValue()) : 0;
            }
            if (debugFpsField != null && debugFpsField.getType() == int.class) {
                return Math.max(0, debugFpsField.getInt(mc));
            }
            return 0;
        }

        boolean isRawKeyDown(int keyCode) throws Exception {
            if (keyboardClass == null) {
                keyboardClass = load("org.lwjgl.input.Keyboard");
            }
            if (keyboardClass == null) {
                return false;
            }
            Method m = methodCache.get("rawKey");
            if (m == null) {
                m = namedMethod(keyboardClass, new String[]{"isKeyDown"}, boolean.class, int.class);
                if (m != null) {
                    methodCache.put("rawKey", m);
                }
            }
            return m != null && Boolean.TRUE.equals(m.invoke(null, Integer.valueOf(keyCode)));
        }

        boolean isMouseButtonDown(int button) throws Exception {
            if (mouseClass == null) {
                mouseClass = load("org.lwjgl.input.Mouse");
            }
            if (mouseClass == null) {
                return false;
            }
            Method m = methodCache.get("mouseButton");
            if (m == null) {
                m = namedMethod(mouseClass, new String[]{"isButtonDown"}, boolean.class, int.class);
                if (m != null) {
                    methodCache.put("mouseButton", m);
                }
            }
            return m != null && Boolean.TRUE.equals(m.invoke(null, Integer.valueOf(button)));
        }

        int mouseWheel() throws Exception {
            if (mouseClass == null) {
                mouseClass = load("org.lwjgl.input.Mouse");
            }
            if (mouseClass == null) {
                return 0;
            }
            Method m = methodCache.get("mouseWheel");
            if (m == null) {
                m = namedMethod(mouseClass, new String[]{"getEventDWheel", "getDWheel"}, int.class);
                if (m != null) {
                    methodCache.put("mouseWheel", m);
                }
            }
            if (m == null) {
                return 0;
            }
            Object value = m.invoke(null);
            return value instanceof Number ? ((Number) value).intValue() : 0;
        }

        private void resolveKeyBindings() {
            if (keyBindingResolved) {
                return;
            }
            keyBindingResolved = true;
            try {
                keyBindingClass = load("net.minecraft.client.settings.KeyBinding");
                if (keyBindingClass == null) {
                    return;
                }
                kbIsDown = namedMethod(keyBindingClass, new String[]{"isKeyDown", "func_151470_d"}, boolean.class);
                if (kbIsDown == null) {
                    for (Method m : keyBindingClass.getDeclaredMethods()) {
                        if (m.getParameterTypes().length == 0 && m.getReturnType() == boolean.class) {
                            kbIsDown = accessible(m);
                            break;
                        }
                    }
                }
                kbPressedField = findField(keyBindingClass, new String[]{"pressed", "field_74513_e"}, null);
                accessible(kbPressedField);
                kbKeyCodeField = findField(keyBindingClass, new String[]{"keyCode", "field_74512_d"}, null);
                if (kbKeyCodeField == null) {
                    int ints = 0;
                    Field only = null;
                    for (Field f : keyBindingClass.getDeclaredFields()) {
                        if (f.getType() == int.class) {
                            ints++;
                            only = f;
                        }
                    }
                    if (ints == 1) {
                        kbKeyCodeField = only;
                    }
                }
                accessible(kbKeyCodeField);
            } catch (Throwable t) {
                logOnce("bind.keybinding.init", t);
            }
        }

        private boolean keyBindingDown(Object kb) throws Exception {
            if (kb == null) {
                return false;
            }
            resolveKeyBindings();
            if (kbIsDown != null) {
                Object value = kbIsDown.invoke(kb);
                if (value instanceof Boolean) {
                    return ((Boolean) value).booleanValue();
                }
            }
            if (kbPressedField != null && kbPressedField.getType() == boolean.class) {
                return kbPressedField.getBoolean(kb);
            }
            return false;
        }

        boolean isBindingDown(String binding, int fallbackKeyCode) {
            try {
                Object gs = gameSettings();
                if (gs == null) {
                    return isRawKeyDown(fallbackKeyCode);
                }
                resolveKeyBindings();
                String[] names = bindingFieldNames(binding);
                Field field = findField(gs.getClass(), names, "KeyBinding");
                if (field != null) {
                    field.setAccessible(true);
                    Object kb = field.get(gs);
                    if (kb != null) {
                        return keyBindingDown(kb);
                    }
                }
                // Fallback: scan keyBindings by key code.
                if (kbArrayField == null) {
                    kbArrayField = findField(gs.getClass(), new String[]{"keyBindings", "field_74324_K"}, null);
                    if (kbArrayField == null) {
                        for (Field f : gs.getClass().getDeclaredFields()) {
                            if (f.getType().isArray() && simpleName(f.getType().getComponentType()).endsWith("KeyBinding")) {
                                kbArrayField = f;
                                break;
                            }
                        }
                    }
                    accessible(kbArrayField);
                }
                if (kbArrayField != null && kbKeyCodeField != null) {
                    Object array = kbArrayField.get(gs);
                    if (array != null && array.getClass().isArray()) {
                        int n = java.lang.reflect.Array.getLength(array);
                        for (int i = 0; i < n; i++) {
                            Object kb = java.lang.reflect.Array.get(array, i);
                            if (kb != null && kbKeyCodeField.getInt(kb) == fallbackKeyCode) {
                                return keyBindingDown(kb);
                            }
                        }
                    }
                }
                return isRawKeyDown(fallbackKeyCode);
            } catch (Throwable t) {
                logOnce("bind.keybinding." + binding, t);
                return false;
            }
        }

        private static String[] bindingFieldNames(String binding) {
            String b = binding == null ? "" : binding.toLowerCase(Locale.ROOT);
            if ("forward".equals(b)) {
                return new String[]{"keyBindForward", "field_74351_w"};
            }
            if ("left".equals(b)) {
                return new String[]{"keyBindLeft", "field_74370_x"};
            }
            if ("back".equals(b)) {
                return new String[]{"keyBindBack", "field_74368_y"};
            }
            if ("right".equals(b)) {
                return new String[]{"keyBindRight", "field_74366_z"};
            }
            if ("jump".equals(b)) {
                return new String[]{"keyBindJump", "field_74314_A"};
            }
            if ("sneak".equals(b)) {
                return new String[]{"keyBindSneak", "field_74311_E"};
            }
            if ("sprint".equals(b)) {
                return new String[]{"keyBindSprint", "field_151444_V"};
            }
            return new String[]{"keyBind" + binding};
        }

        private Method methodOn(Object target, String key, String[] names, Class<?> returnType, Class<?>... params) throws Exception {
            if (target == null) {
                return null;
            }
            String cacheKey = key + "@" + target.getClass().getName();
            Method m = methodCache.get(cacheKey);
            if (m == null) {
                m = namedMethod(target.getClass(), names, returnType, params);
                if (m != null) {
                    methodCache.put(cacheKey, m);
                }
            }
            return m;
        }

        boolean isSneaking(Object player) {
            try {
                Method m = methodOn(player, "sneaking", new String[]{"isSneaking", "func_70093_af"}, boolean.class);
                if (m != null) {
                    Object v = m.invoke(player);
                    return v instanceof Boolean && ((Boolean) v).booleanValue();
                }
            } catch (Throwable t) {
                logOnce("bind.sneaking", t);
            }
            return false;
        }

        float moveForward(Object player) {
            try {
                Field f = fieldOn(player, "moveForward", new String[]{"moveForward", "field_70741_aB"}, float.class);
                return f == null ? 0.0f : f.getFloat(player);
            } catch (Throwable t) {
                logOnce("bind.moveforward", t);
                return 0.0f;
            }
        }

        boolean isSprinting(Object player) {
            try {
                Method m = methodOn(player, "sprinting", new String[]{"isSprinting", "func_70051_ag"}, boolean.class);
                if (m != null) {
                    Object v = m.invoke(player);
                    return v instanceof Boolean && ((Boolean) v).booleanValue();
                }
            } catch (Throwable t) {
                logOnce("bind.sprinting", t);
            }
            return false;
        }

        void setSprinting(Object player, boolean value) {
            try {
                Method m = methodOn(player, "setSprinting", new String[]{"setSprinting", "func_70031_b"}, null, boolean.class);
                if (m != null) {
                    m.invoke(player, Boolean.valueOf(value));
                }
            } catch (Throwable t) {
                logOnce("bind.setsprinting", t);
            }
        }

        int foodLevel(Object player) {
            if (player == null) {
                return 0;
            }
            try {
                Method statsMethod = methodOn(player, "foodStats", new String[]{"getFoodStats", "func_71024_bL"}, null);
                Object stats = statsMethod != null ? statsMethod.invoke(player) : null;
                if (stats == null) {
                    Field f = fieldOn(player, "foodStats", new String[]{"foodStats", "field_71100_bB"}, (Class<?>) null);
                    stats = f == null ? null : f.get(player);
                }
                if (stats == null) {
                    return 0;
                }
                Method level = methodOn(stats, "foodLevel", new String[]{"getFoodLevel", "func_75116_a"}, int.class);
                if (level != null) {
                    Object v = level.invoke(stats);
                    if (v instanceof Number) {
                        return ((Number) v).intValue();
                    }
                }
                Field levelField = fieldOn(stats, "foodLevelField", new String[]{"foodLevel", "field_75127_a"}, int.class);
                return levelField == null ? 0 : levelField.getInt(stats);
            } catch (Throwable t) {
                logOnce("bind.food", t);
                return 0;
            }
        }

        int getItemInUseCount(Object player) {
            try {
                Method m = methodOn(player, "itemInUseCount", new String[]{"getItemInUseCount", "func_71052_bv"}, int.class);
                if (m != null) {
                    Object v = m.invoke(player);
                    if (v instanceof Number) {
                        return ((Number) v).intValue();
                    }
                }
                Field f = fieldOn(player, "itemInUseCountField", new String[]{"itemInUseCount", "field_71074_e"}, int.class);
                return f == null ? 0 : f.getInt(player);
            } catch (Throwable t) {
                return 0;
            }
        }

        boolean isUsingItem(Object player) {
            try {
                Method m = methodOn(player, "isUsingItem", new String[]{"isUsingItem", "func_71039_bw"}, boolean.class);
                if (m != null) {
                    Object v = m.invoke(player);
                    return v instanceof Boolean && ((Boolean) v).booleanValue();
                }
            } catch (Throwable t) {
                logOnce("bind.usingitem", t);
            }
            return false;
        }

        float swingProgress(Object player, float partialTicks) {
            try {
                Method m = methodOn(player, "swingProgress", new String[]{"getSwingProgress", "func_70678_g"}, float.class, float.class);
                if (m != null) {
                    Object v = m.invoke(player, Float.valueOf(partialTicks));
                    return v instanceof Number ? ((Number) v).floatValue() : 0.0f;
                }
            } catch (Throwable t) {
                logOnce("bind.swing", t);
            }
            return 0.0f;
        }

        Object itemToRender(Object itemRenderer) throws Exception {
            Field f = fieldOn(itemRenderer, "itemToRender", new String[]{"itemToRender", "field_78453_b"}, "ItemStack");
            return f == null ? null : f.get(itemRenderer);
        }

        int maxItemUseDuration(Object stack) throws Exception {
            Method m = methodOn(stack, "maxUseDuration", new String[]{"getMaxItemUseDuration", "func_77988_m"}, int.class);
            if (m != null) {
                Object v = m.invoke(stack);
                if (v instanceof Number) {
                    return ((Number) v).intValue();
                }
            }
            return 0;
        }

        String itemUseAction(Object stack) throws Exception {
            Method m = methodOn(stack, "useAction", new String[]{"getItemUseAction", "func_77975_n"}, null);
            if (m == null) {
                return "NONE";
            }
            Object v = m.invoke(stack);
            return v instanceof Enum ? ((Enum<?>) v).name() : String.valueOf(v);
        }

        Object itemOf(Object stack) throws Exception {
            Method m = methodOn(stack, "stackItem", new String[]{"getItem", "func_77973_b"}, null);
            return m == null ? null : m.invoke(stack);
        }

        boolean isFishingRod(Object stack) {
            try {
                if (fishingRodClass == null) {
                    fishingRodClass = load("net.minecraft.item.ItemFishingRod");
                    if (fishingRodClass == null) {
                        fishingRodClass = Void.class;
                    }
                }
                Object item = itemOf(stack);
                if (item == null) {
                    return false;
                }
                if (fishingRodClass != Void.class && fishingRodClass.isInstance(item)) {
                    return true;
                }
                String n = simpleName(item.getClass()).toLowerCase(Locale.ROOT);
                return n.contains("fishingrod") || n.contains("fishing") || n.contains("rod");
            } catch (Throwable t) {
                return false;
            }
        }

        float bowDrawTicks(Object itemRenderer, Object player, float partialTicks) throws Exception {
            Object held = itemToRender(itemRenderer);
            int use = getItemInUseCount(player);
            if (held == null || use <= 0) {
                return 0.0f;
            }
            int max = Math.max(1, maxItemUseDuration(held));
            return max - (use - partialTicks + 1.0f);
        }

        Object arrowStack() {
            if (arrowTried) {
                return arrowStack;
            }
            arrowTried = true;
            try {
                Class<?> items = load("net.minecraft.init.Items");
                if (items == null) {
                    return null;
                }
                Field arrowField = findField(items, new String[]{"arrow", "field_151032_g"}, "ItemArrow");
                if (arrowField == null) {
                    arrowField = findField(items, new String[]{"arrow", "field_151032_g"}, null);
                }
                if (arrowField == null) {
                    return null;
                }
                arrowField.setAccessible(true);
                Object item = arrowField.get(null);
                if (item == null) {
                    return null;
                }
                itemClass = item.getClass();
                itemStackClass = load("net.minecraft.item.ItemStack");
                if (itemStackClass == null) {
                    return null;
                }
                if (!itemStackCtorTried) {
                    itemStackCtorTried = true;
                    for (Constructor<?> ctor : itemStackClass.getDeclaredConstructors()) {
                        Class<?>[] p = ctor.getParameterTypes();
                        if (p.length == 1 && p[0].isAssignableFrom(itemClass)) {
                            itemStackCtor = ctor;
                            itemStackCtor.setAccessible(true);
                            break;
                        }
                    }
                }
                if (itemStackCtor != null) {
                    arrowStack = itemStackCtor.newInstance(item);
                }
            } catch (Throwable t) {
                logOnce("bind.arrow", t);
            }
            return arrowStack;
        }

        Object firstPersonTransform() {
            if (arrowTried && firstPersonTransform != null) {
                return firstPersonTransform;
            }
            try {
                Class<?> type = load("net.minecraft.client.renderer.block.model.ItemCameraTransforms$TransformType");
                if (type != null && type.isEnum()) {
                    for (Object constant : type.getEnumConstants()) {
                        if ("FIRST_PERSON".equals(((Enum<?>) constant).name())) {
                            firstPersonTransform = constant;
                            break;
                        }
                    }
                }
            } catch (Throwable t) {
                logOnce("bind.transformtype", t);
            }
            return firstPersonTransform;
        }

        void renderHeldItem(Object itemRenderer, Object player, Object stack, Object transform) throws Exception {
            if (!renderItemTried) {
                renderItemTried = true;
                try {
                    for (Method m : itemRenderer.getClass().getDeclaredMethods()) {
                        Class<?>[] p = m.getParameterTypes();
                        if (p.length == 3 && m.getReturnType() == void.class
                                && p[1].isInstance(stack) && p[2].isInstance(transform)) {
                            renderItemMethod = accessible(m);
                            break;
                        }
                    }
                } catch (Throwable t) {
                    logOnce("bind.renderitem", t);
                }
            }
            if (renderItemMethod != null) {
                renderItemMethod.invoke(itemRenderer, player, stack, transform);
            }
        }

        Object[] worldBlockLayers() {
            if (blockLayers != null) {
                return blockLayers;
            }
            try {
                Class<?> cls = load("net.minecraft.util.EnumWorldBlockLayer");
                if (cls == null || !cls.isEnum()) {
                    return null;
                }
                enumBlockLayerClass = cls;
                blockLayers = cls.getEnumConstants();
                return blockLayers;
            } catch (Throwable t) {
                logOnce("bind.chunk.layers", t);
                return null;
            }
        }

        Object reusableTessellator() {
            if (tessellatorTried) {
                return reusableTessellator;
            }
            tessellatorTried = true;
            try {
                tessellatorClass = load("net.minecraft.client.renderer.Tessellator");
                if (tessellatorClass == null) {
                    return null;
                }
                Method m = namedMethod(tessellatorClass, new String[]{"getInstance", "func_78325_d"}, tessellatorClass);
                if (m == null) {
                    for (Method candidate : tessellatorClass.getDeclaredMethods()) {
                        if (Modifier.isStatic(candidate.getModifiers()) && candidate.getParameterTypes().length == 0
                                && tessellatorClass.isAssignableFrom(candidate.getReturnType())) {
                            m = accessible(candidate);
                            break;
                        }
                    }
                }
                if (m != null) {
                    reusableTessellator = m.invoke(null);
                }
            } catch (Throwable t) {
                logOnce("bind.chunk.tess", t);
            }
            return reusableTessellator;
        }

        Method compiledChunkIsEmptyMethod(Class<?> cls) {
            String key = "chunkEmpty@" + cls.getName();
            if (methodCache.containsKey(key)) {
                return methodCache.get(key);
            }
            Method m = namedMethod(cls, new String[]{"isLayerEmpty", "func_178491_b"}, boolean.class,
                    enumBlockLayerClass != null ? enumBlockLayerClass : Object.class);
            if (m != null) {
                methodCache.put(key, m);
            }
            return m;
        }

        Method vertexCountMethod(Class<?> cls) {
            String key = "vertexCount@" + cls.getName();
            if (methodCache.containsKey(key)) {
                return methodCache.get(key);
            }
            Method m = namedMethod(cls, new String[]{"getVertexCount", "func_178989_h", "func_179014_c"}, int.class);
            if (m != null) {
                methodCache.put(key, m);
            }
            return m;
        }

        Method cameraFrustumMethod(Class<?> cls) {
            if (cameraInterface == null) {
                cameraInterface = load("net.minecraft.client.renderer.culling.ICamera");
            }
            String key = "cameraFrustum@" + cls.getName();
            if (methodCache.containsKey(key)) {
                return methodCache.get(key);
            }
            Method m = null;
            if (cameraInterface != null) {
                for (Method candidate : cameraInterface.getDeclaredMethods()) {
                    if (candidate.getParameterTypes().length == 1
                            && candidate.getParameterTypes()[0].isAssignableFrom(
                                    load("net.minecraft.util.AxisAlignedBB") != null
                                            ? load("net.minecraft.util.AxisAlignedBB") : candidate.getParameterTypes()[0])
                            && candidate.getReturnType() == boolean.class) {
                        m = candidate;
                        break;
                    }
                }
            }
            if (m == null) {
                m = namedMethod(cls, new String[]{"isBoundingBoxInFrustum", "func_78546_a"}, boolean.class,
                        load("net.minecraft.util.AxisAlignedBB") != null
                                ? load("net.minecraft.util.AxisAlignedBB") : Object.class);
            }
            if (m != null) {
                methodCache.put(key, m);
            }
            return m;
        }

        Object getEntityBoundingBox(Object entity) throws Exception {
            Method m = namedMethod(entity.getClass(), new String[]{"getEntityBoundingBox", "func_174813_aQ"}, null);
            if (m != null) {
                return m.invoke(entity);
            }
            Field f = findField(entity.getClass(), new String[]{"boundingBox", "field_70121_D"}, null);
            accessible(f);
            return f == null ? null : f.get(entity);
        }

        boolean readBoolean(Object target, String... names) {
            try {
                Field f = findField(target.getClass(), names, "boolean");
                accessible(f);
                return f != null && f.getBoolean(target);
            } catch (Throwable t) {
                return false;
            }
        }

        Object readField(Object target, String... names) {
            try {
                Field f = findField(target.getClass(), names, null);
                accessible(f);
                return f == null ? null : f.get(target);
            } catch (Throwable t) {
                return null;
            }
        }

        void forceFramerate(int limit) throws Exception {
            Object gs = gameSettings();
            if (gs == null) {
                return;
            }
            Field f = findField(gs.getClass(), new String[]{"limitFramerate", "field_74350_i"}, "int");
            accessible(f);
            if (f != null && f.getType() == int.class) {
                int current = f.getInt(gs);
                if (originalFramerate < 0) {
                    originalFramerate = current;
                }
                if (current != limit) {
                    f.setInt(gs, limit);
                }
            }
        }

        void restoreFramerate() {
            try {
                if (originalFramerate < 0) {
                    return;
                }
                Object gs = gameSettings();
                if (gs == null) {
                    return;
                }
                Field f = findField(gs.getClass(), new String[]{"limitFramerate", "field_74350_i"}, "int");
                accessible(f);
                if (f != null && f.getType() == int.class) {
                    f.setInt(gs, originalFramerate);
                }
                originalFramerate = -1;
            } catch (Throwable t) {
                logOnce("bind.framerate.restore", t);
            }
        }

        boolean glReady() {
            resolveGl();
            return glPushMatrix != null && glPopMatrix != null && glTranslatef != null
                    && glRotatef != null && glScalef != null;
        }

        private void resolveGl() {
            if (glResolved) {
                return;
            }
            glResolved = true;
            glClass = load("org.lwjgl.opengl.GL11");
            if (glClass == null) {
                return;
            }
            glPushMatrix = namedMethod(glClass, new String[]{"glPushMatrix"}, void.class);
            glPopMatrix = namedMethod(glClass, new String[]{"glPopMatrix"}, void.class);
            glTranslatef = namedMethod(glClass, new String[]{"glTranslatef"}, void.class,
                    float.class, float.class, float.class);
            glRotatef = namedMethod(glClass, new String[]{"glRotatef"}, void.class,
                    float.class, float.class, float.class, float.class);
            glScalef = namedMethod(glClass, new String[]{"glScalef"}, void.class,
                    float.class, float.class, float.class);
        }

        void glPushMatrix() throws Exception {
            glPushMatrix.invoke(null);
        }

        void glPopMatrix() throws Exception {
            glPopMatrix.invoke(null);
        }

        void glTranslatef(float x, float y, float z) throws Exception {
            glTranslatef.invoke(null, Float.valueOf(x), Float.valueOf(y), Float.valueOf(z));
        }

        void glRotatef(float angle, float x, float y, float z) throws Exception {
            glRotatef.invoke(null, Float.valueOf(angle), Float.valueOf(x), Float.valueOf(y), Float.valueOf(z));
        }

        void glScalef(float x, float y, float z) throws Exception {
            glScalef.invoke(null, Float.valueOf(x), Float.valueOf(y), Float.valueOf(z));
        }

        private Field fieldOn(Object target, String key, String[] names, Class<?> type) throws Exception {
            return fieldOn(target, key, names, type == null ? null : simpleName(type));
        }

        private Field fieldOn(Object target, String key, String[] names, String typeSimple) throws Exception {
            if (target == null) {
                return null;
            }
            String cacheKey = key + "@" + target.getClass().getName();
            Field f = fieldCache.get(cacheKey);
            if (f == null) {
                f = findField(target.getClass(), names, typeSimple);
                accessible(f);
                if (f != null) {
                    fieldCache.put(cacheKey, f);
                }
            }
            return f;
        }

        private Method namedMethod(Class<?> cls, String[] names, Class<?> returnType, Class<?>... params) {
            if (cls == null) {
                return null;
            }
            for (String name : names) {
                for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) {
                        if (!matchesName(c, m.getName(), name, true)) {
                            continue;
                        }
                        if (params != null && !parametersMatch(m.getParameterTypes(), params)) {
                            continue;
                        }
                        if (returnType != null && !returnType.isAssignableFrom(m.getReturnType())) {
                            continue;
                        }
                        return accessible(m);
                    }
                }
            }
            // Descriptor-only fallback when explicit parameter types were supplied.
            if (params != null && params.length > 0) {
                for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) {
                        if (parametersMatch(m.getParameterTypes(), params)
                                && (returnType == null || returnType.isAssignableFrom(m.getReturnType()))) {
                            return accessible(m);
                        }
                    }
                }
            }
            return null;
        }

        private static boolean parametersMatch(Class<?>[] actual, Class<?>[] wanted) {
            if (actual.length != wanted.length) {
                return false;
            }
            for (int i = 0; i < actual.length; i++) {
                if (wanted[i] == Object.class) {
                    continue;
                }
                if (actual[i] != wanted[i]) {
                    return false;
                }
            }
            return true;
        }

        private Field findField(Class<?> cls, String[] names, String typeSimpleName) {
            if (cls == null) {
                return null;
            }
            // Exact candidate names first.
            if (names != null) {
                for (String name : names) {
                    for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
                        for (Field f : c.getDeclaredFields()) {
                            if (matchesName(c, f.getName(), name, false)) {
                                return f;
                            }
                        }
                    }
                }
            }
            // Type fallback: one declared field with that simple type, preferring the most derived class.
            if (typeSimpleName != null) {
                for (int depth = 0; depth < 8; depth++) {
                    Class<?> c = cls;
                    for (int i = 0; i < depth && c != null; i++) {
                        c = c.getSuperclass();
                    }
                    if (c == null) {
                        break;
                    }
                    Field only = null;
                    int count = 0;
                    for (Field f : c.getDeclaredFields()) {
                        if (f.isSynthetic()) {
                            continue;
                        }
                        if (matchesType(f.getType(), typeSimpleName)) {
                            only = f;
                            count++;
                        }
                    }
                    if (count == 1) {
                        return only;
                    }
                    if (depth == 0 && count > 1) {
                        return null;
                    }
                }
            }
            return null;
        }

        private boolean matchesName(Class<?> declaring, String declaredName, String candidate, boolean method) {
            if (declaredName.equals(candidate)) {
                return true;
            }
            return obf && TransformerRegistry.Names.memberMatches(declaring, declaredName, candidate, method);
        }

        private String simpleName(Class<?> type) {
            if (type == null) {
                return "";
            }
            return obf ? TransformerRegistry.Names.mcpSimpleName(type) : type.getSimpleName();
        }

        private boolean matchesType(Class<?> type, String simple) {
            if (type == null || simple == null) {
                return false;
            }
            if ("int".equals(simple)) {
                return type == int.class || type == Integer.class;
            }
            if ("float".equals(simple)) {
                return type == float.class || type == Float.class;
            }
            if ("boolean".equals(simple)) {
                return type == boolean.class || type == Boolean.class;
            }
            for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                if (c.getSimpleName().equals(simple)) {
                    return true;
                }
                if (obf && simple.equals(TransformerRegistry.Names.mcpSimpleName(c))) {
                    return true;
                }
            }
            return false;
        }

        private static Method accessible(Method m) {
            if (m != null) {
                try {
                    m.setAccessible(true);
                } catch (Throwable ignored) {
                    // Public invocation still works if setAccessible is denied.
                }
            }
            return m;
        }

        private static Field accessible(Field f) {
            if (f != null) {
                try {
                    f.setAccessible(true);
                } catch (Throwable ignored) {
                    // Public access still works if setAccessible is denied.
                }
            }
            return f;
        }
    }

    // ------------------------------------------------------------------
    // Primitive per-thread GL cache
    // ------------------------------------------------------------------

    private static final class GlCache {
        final IntMap textures = new IntMap();
        final IntMap caps = new IntMap();
        int blendSrc = Integer.MIN_VALUE;
        int blendDst = Integer.MIN_VALUE;
        int generation = -1;

        void clear() {
            textures.clear();
            caps.clear();
            blendSrc = Integer.MIN_VALUE;
            blendDst = Integer.MIN_VALUE;
        }
    }

    private static final class IntMap {
        private int[] keys = new int[32];
        private int[] values = new int[32];
        private boolean[] used = new boolean[32];
        private int size;

        int get(int key, int missing) {
            int mask = keys.length - 1;
            int index = mix(key) & mask;
            while (used[index]) {
                if (keys[index] == key) {
                    return values[index];
                }
                index = (index + 1) & mask;
            }
            return missing;
        }

        void put(int key, int value) {
            if ((size + 1) * 10 >= keys.length * 7) {
                grow();
            }
            int mask = keys.length - 1;
            int index = mix(key) & mask;
            while (used[index]) {
                if (keys[index] == key) {
                    values[index] = value;
                    return;
                }
                index = (index + 1) & mask;
            }
            used[index] = true;
            keys[index] = key;
            values[index] = value;
            size++;
        }

        void clear() {
            java.util.Arrays.fill(used, false);
            size = 0;
        }

        private void grow() {
            int[] oldKeys = keys;
            int[] oldValues = values;
            boolean[] oldUsed = used;
            keys = new int[oldKeys.length * 2];
            values = new int[oldKeys.length * 2];
            used = new boolean[oldKeys.length * 2];
            size = 0;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldUsed[i]) {
                    put(oldKeys[i], oldValues[i]);
                }
            }
        }

        private static int mix(int x) {
            int h = x * 0x9E3779B9;
            return h ^ (h >>> 16);
        }
    }
}
