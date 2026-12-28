package ai.injections.agent.render;

import ai.injections.agent.AgentLog;
import ai.injections.agent.Runtime;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayDeque;

/**
 * Reflection-only 2D renderer over LWJGL GL11. No compile-time game or LWJGL types.
 * beginOverlay pushes the projection/model-view matrices and saves blend/colour state;
 * endOverlay restores everything and is always called from a finally block.
 */
public final class Render2D {
    private static final int GL_PROJECTION = 0x1701;
    private static final int GL_MODELVIEW = 0x1700;
    private static final int GL_BLEND = 0x0BE2;
    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_ALPHA_TEST = 0x0BC0;
    private static final int GL_DEPTH_TEST = 0x0B71;
    private static final int GL_CULL_FACE = 0x0B44;
    private static final int GL_BLEND_SRC = 0x80C9;
    private static final int GL_BLEND_DST = 0x80C8;
    private static final int GL_CURRENT_COLOR = 0x0B00;
    private static final int GL_QUADS = 7;
    private static final int GL_LINES = 1;
    private static final int GL_LINE_LOOP = 2;
    private static final int GL_TRIANGLE_FAN = 6;
    private static final int GL_SRC_ALPHA = 770;
    private static final int GL_ONE_MINUS_SRC_ALPHA = 771;
    private static final int CORNER_SEGMENTS = 5;

    private static final ThreadLocal<ArrayDeque<State>> STATES = new ThreadLocal<ArrayDeque<State>>() {
        @Override
        protected ArrayDeque<State> initialValue() {
            return new ArrayDeque<State>();
        }
    };

    private static boolean initialized;
    private static boolean failed;
    private static Method glPushMatrix;
    private static Method glPopMatrix;
    private static Method glMatrixMode;
    private static Method glLoadIdentity;
    private static Method glOrtho;
    private static Method glTranslatef;
    private static Method glColor4f;
    private static Method glEnable;
    private static Method glDisable;
    private static Method glIsEnabled;
    private static Method glBlendFunc;
    private static Method glGetInteger;
    private static Method glGetFloatv;
    private static Method glBegin;
    private static Method glEnd;
    private static Method glVertex2f;
    private static Method glLineWidth;

    private Render2D() {
    }

    public static synchronized boolean init(ClassLoader gameLoader) {
        if (initialized) {
            return !failed;
        }
        initialized = true;
        try {
            Class<?> gl = Class.forName("org.lwjgl.opengl.GL11", false, gameLoader);
            glPushMatrix = method(gl, "glPushMatrix");
            glPopMatrix = method(gl, "glPopMatrix");
            glMatrixMode = method(gl, "glMatrixMode", int.class);
            glLoadIdentity = method(gl, "glLoadIdentity");
            glOrtho = method(gl, "glOrtho", double.class, double.class, double.class, double.class,
                    double.class, double.class);
            glTranslatef = method(gl, "glTranslatef", float.class, float.class, float.class);
            glColor4f = method(gl, "glColor4f", float.class, float.class, float.class, float.class);
            glEnable = method(gl, "glEnable", int.class);
            glDisable = method(gl, "glDisable", int.class);
            glIsEnabled = method(gl, "glIsEnabled", int.class);
            glBlendFunc = method(gl, "glBlendFunc", int.class, int.class);
            glGetInteger = method(gl, "glGetInteger", int.class, IntBuffer.class);
            // LWJGL 2 exposes glGetFloat(int, FloatBuffer); older stubs may only have glGetFloatv.
            try {
                glGetFloatv = method(gl, "glGetFloat", int.class, FloatBuffer.class);
            } catch (NoSuchMethodException missingGlGetFloat) {
                glGetFloatv = method(gl, "glGetFloatv", int.class, FloatBuffer.class);
            }
            glBegin = method(gl, "glBegin", int.class);
            glEnd = method(gl, "glEnd");
            glVertex2f = method(gl, "glVertex2f", float.class, float.class);
            glLineWidth = method(gl, "glLineWidth", float.class);
            failed = false;
        } catch (Throwable t) {
            failed = true;
            AgentLog.once("render.init", "Render2D unavailable: " + t);
        }
        return !failed;
    }

    private static Method method(Class<?> owner, String name, Class<?>... params) throws NoSuchMethodException {
        Method m = owner.getMethod(name, params);
        m.setAccessible(true);
        return m;
    }

    public static boolean beginOverlay() {
        if (failed || !initialized) {
            if (!initialized) {
                init(Runtime.getGameLoader());
            }
            if (failed) {
                return false;
            }
        }
        State state = new State();
        try {
            state.blend = isEnabled(GL_BLEND);
            state.alpha = isEnabled(GL_ALPHA_TEST);
            state.texture = isEnabled(GL_TEXTURE_2D);
            state.depth = isEnabled(GL_DEPTH_TEST);
            state.cull = isEnabled(GL_CULL_FACE);
            IntBuffer ints = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder()).asIntBuffer();
            // GL11.getInteger/getFloatv are void; the values land in the buffers.
            glGetInteger.invoke(null, Integer.valueOf(GL_BLEND_SRC), ints);
            state.blendSrc = ints.get(0);
            ints.clear();
            glGetInteger.invoke(null, Integer.valueOf(GL_BLEND_DST), ints);
            state.blendDst = ints.get(0);
            FloatBuffer floats = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
            glGetFloatv.invoke(null, Integer.valueOf(GL_CURRENT_COLOR), floats);
            state.r = floats.get(0);
            state.g = floats.get(1);
            state.b = floats.get(2);
            state.a = floats.get(3);
            STATES.get().push(state);

            int sw = Math.max(1, Runtime.scaledWidth());
            int sh = Math.max(1, Runtime.scaledHeight());
            glMatrixMode.invoke(null, Integer.valueOf(GL_PROJECTION));
            glPushMatrix.invoke(null);
            glLoadIdentity.invoke(null);
            glOrtho.invoke(null, Double.valueOf(0.0), Double.valueOf(sw), Double.valueOf(sh), Double.valueOf(0.0),
                    Double.valueOf(1000.0), Double.valueOf(3000.0));
            glMatrixMode.invoke(null, Integer.valueOf(GL_MODELVIEW));
            glPushMatrix.invoke(null);
            glLoadIdentity.invoke(null);
            glTranslatef.invoke(null, Float.valueOf(0.0f), Float.valueOf(0.0f), Float.valueOf(-2000.0f));

            glEnable.invoke(null, Integer.valueOf(GL_BLEND));
            glBlendFunc.invoke(null, Integer.valueOf(GL_SRC_ALPHA), Integer.valueOf(GL_ONE_MINUS_SRC_ALPHA));
            glDisable.invoke(null, Integer.valueOf(GL_TEXTURE_2D));
            glDisable.invoke(null, Integer.valueOf(GL_ALPHA_TEST));
            glDisable.invoke(null, Integer.valueOf(GL_DEPTH_TEST));
            glDisable.invoke(null, Integer.valueOf(GL_CULL_FACE));
            glColor4f.invoke(null, Float.valueOf(1f), Float.valueOf(1f), Float.valueOf(1f), Float.valueOf(1f));
            return true;
        } catch (Throwable t) {
            AgentLog.once("render.begin", "Render2D begin failed: " + t);
            if (STATES.get().peek() == state) {
                endOverlay();
            }
            return false;
        }
    }

    public static void endOverlay() {
        if (failed) {
            return;
        }
        ArrayDeque<State> stack = STATES.get();
        State state = stack.poll();
        if (state == null) {
            return;
        }
        try {
            try {
                glMatrixMode.invoke(null, Integer.valueOf(GL_MODELVIEW));
                glPopMatrix.invoke(null);
                glMatrixMode.invoke(null, Integer.valueOf(GL_PROJECTION));
                glPopMatrix.invoke(null);
                glMatrixMode.invoke(null, Integer.valueOf(GL_MODELVIEW));
            } catch (Throwable ignored) {
                // Matrix restore is best effort before restoring render state.
            }
            glColor4f.invoke(null, Float.valueOf(state.r), Float.valueOf(state.g), Float.valueOf(state.b),
                    Float.valueOf(state.a));
            glBlendFunc.invoke(null, Integer.valueOf(state.blendSrc), Integer.valueOf(state.blendDst));
            toggle(GL_BLEND, state.blend);
            toggle(GL_ALPHA_TEST, state.alpha);
            toggle(GL_TEXTURE_2D, state.texture);
            toggle(GL_DEPTH_TEST, state.depth);
            toggle(GL_CULL_FACE, state.cull);
        } catch (Throwable t) {
            AgentLog.once("render.end", "Render2D end failed: " + t);
        }
    }

    private static void toggle(int cap, boolean enabled) throws Exception {
        if (enabled) {
            glEnable.invoke(null, Integer.valueOf(cap));
        } else {
            glDisable.invoke(null, Integer.valueOf(cap));
        }
    }

    private static boolean isEnabled(int cap) throws Exception {
        Object result = glIsEnabled.invoke(null, Integer.valueOf(cap));
        return result instanceof Boolean && ((Boolean) result).booleanValue();
    }

    private static void paintState(int argb) throws Exception {
        glEnable.invoke(null, Integer.valueOf(GL_BLEND));
        glBlendFunc.invoke(null, Integer.valueOf(GL_SRC_ALPHA), Integer.valueOf(GL_ONE_MINUS_SRC_ALPHA));
        glDisable.invoke(null, Integer.valueOf(GL_TEXTURE_2D));
        glDisable.invoke(null, Integer.valueOf(GL_ALPHA_TEST));
        glDisable.invoke(null, Integer.valueOf(GL_CULL_FACE));
        float a = ((argb >>> 24) & 0xFF) / 255.0f;
        float r = ((argb >>> 16) & 0xFF) / 255.0f;
        float g = ((argb >>> 8) & 0xFF) / 255.0f;
        float b = (argb & 0xFF) / 255.0f;
        glColor4f.invoke(null, Float.valueOf(r), Float.valueOf(g), Float.valueOf(b), Float.valueOf(a));
    }

    public static void fillRect(float x, float y, float w, float h, int argb) {
        if (failed || w <= 0 || h <= 0 || ((argb >>> 24) & 0xFF) == 0) {
            return;
        }
        try {
            paintState(argb);
            glBegin.invoke(null, Integer.valueOf(GL_QUADS));
            vertex(x, y);
            vertex(x + w, y);
            vertex(x + w, y + h);
            vertex(x, y + h);
            glEnd.invoke(null);
        } catch (Throwable t) {
            AgentLog.once("render.fillRect", "Render2D fillRect failed: " + t);
        }
    }

    public static void fillRoundedRect(float x, float y, float w, float h, float radius, int argb) {
        if (radius <= 0f || w <= 0 || h <= 0) {
            fillRect(x, y, w, h, argb);
            return;
        }
        float r = Math.min(radius, Math.min(w, h) / 2f);
        try {
            paintState(argb);
            glBegin.invoke(null, Integer.valueOf(GL_TRIANGLE_FAN));
            vertex(x + w / 2f, y + h / 2f);
            perimeter(x, y, w, h, r);
            vertex(x + r, y);
            glEnd.invoke(null);
        } catch (Throwable t) {
            AgentLog.once("render.fillRounded", "Render2D fillRoundedRect failed: " + t);
        }
    }

    public static void drawRoundedOutline(float x, float y, float w, float h, float radius, int argb, float thickness) {
        float r = Math.max(0f, Math.min(radius, Math.min(w, h) / 2f));
        try {
            paintState(argb);
            glLineWidth.invoke(null, Float.valueOf(Math.max(1f, thickness)));
            glBegin.invoke(null, Integer.valueOf(GL_LINE_LOOP));
            perimeter(x, y, w, h, r);
            glEnd.invoke(null);
            glLineWidth.invoke(null, Float.valueOf(1f));
        } catch (Throwable t) {
            AgentLog.once("render.outline", "Render2D drawRoundedOutline failed: " + t);
        }
    }

    private static void perimeter(float x, float y, float w, float h, float r) throws Exception {
        corner(x + r, y + r, r, Math.PI, Math.PI * 1.5);
        corner(x + w - r, y + r, r, Math.PI * 1.5, Math.PI * 2.0);
        corner(x + w - r, y + h - r, r, 0.0, Math.PI * 0.5);
        corner(x + r, y + h - r, r, Math.PI * 0.5, Math.PI);
    }

    private static void corner(float cx, float cy, float r, double start, double end) throws Exception {
        for (int i = 0; i <= CORNER_SEGMENTS; i++) {
            double angle = start + (end - start) * (i / (double) CORNER_SEGMENTS);
            vertex(cx + (float) Math.cos(angle) * r, cy + (float) Math.sin(angle) * r);
        }
    }

    private static void vertex(float x, float y) throws Exception {
        glVertex2f.invoke(null, Float.valueOf(x), Float.valueOf(y));
    }

    public static void drawLine(float x1, float y1, float x2, float y2, int argb, float width) {
        try {
            paintState(argb);
            glLineWidth.invoke(null, Float.valueOf(Math.max(1f, width)));
            glBegin.invoke(null, Integer.valueOf(GL_LINES));
            vertex(x1, y1);
            vertex(x2, y2);
            glEnd.invoke(null);
            glLineWidth.invoke(null, Float.valueOf(1f));
        } catch (Throwable t) {
            AgentLog.once("render.line", "Render2D drawLine failed: " + t);
        }
    }

    public static void drawDashedRect(float x, float y, float w, float h, float dash, float gap, int argb, float thickness) {
        float step = dash + gap;
        float tx = x;
        while (tx < x + w) {
            float len = Math.min(dash, x + w - tx);
            fillRect(tx, y, len, thickness, argb);
            fillRect(tx, y + h - thickness, len, thickness, argb);
            tx += step;
        }
        float ty = y;
        while (ty < y + h) {
            float len = Math.min(dash, y + h - ty);
            fillRect(x, ty, thickness, len, argb);
            fillRect(x + w - thickness, ty, thickness, len, argb);
            ty += step;
        }
    }

    public static void drawString(String text, float x, float y, int argb, boolean shadow) {
        if (text == null || text.isEmpty() || ((argb >>> 24) & 0xFF) < 8) {
            return;
        }
        try {
            glEnable.invoke(null, Integer.valueOf(GL_TEXTURE_2D));
            glEnable.invoke(null, Integer.valueOf(GL_BLEND));
            glBlendFunc.invoke(null, Integer.valueOf(GL_SRC_ALPHA), Integer.valueOf(GL_ONE_MINUS_SRC_ALPHA));
            glColor4f.invoke(null, Float.valueOf(1f), Float.valueOf(1f), Float.valueOf(1f), Float.valueOf(1f));
            Runtime.drawString(text, x, y, argb & 0xFFFFFF, shadow);
        } catch (Throwable t) {
            AgentLog.once("render.text", "Render2D drawString failed: " + t);
        }
    }

    public static int stringWidth(String text) {
        return Runtime.stringWidth(text);
    }

    public static int fontHeight() {
        return Runtime.fontHeight();
    }

    private static final class State {
        boolean blend;
        boolean alpha;
        boolean texture;
        boolean depth;
        boolean cull;
        int blendSrc = GL_SRC_ALPHA;
        int blendDst = GL_ONE_MINUS_SRC_ALPHA;
        float r = 1f;
        float g = 1f;
        float b = 1f;
        float a = 1f;
    }
}
