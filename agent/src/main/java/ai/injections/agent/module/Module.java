package ai.injections.agent.module;

import ai.injections.agent.render.Render2D;

/** Base module: name, enabled, anchor, size, render and tick hooks. */
public class Module {
    private final String id;
    private final String name;
    private final boolean hud;
    private boolean enabled;
    protected int x;
    protected int y;
    protected int width;
    protected int height;

    public Module(String id, String name, boolean hud, boolean enabled, int x, int y, int width, int height) {
        this.id = id;
        this.name = name;
        this.hud = hud;
        this.enabled = enabled;
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public boolean isHud() {
        return hud;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean value) {
        if (enabled == value) {
            return;
        }
        enabled = value;
        if (enabled) {
            onEnable();
        } else {
            onDisable();
        }
    }

    public void toggle() {
        setEnabled(!enabled);
    }

    public int getX() {
        return x;
    }

    public int getY() {
        return y;
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public void setPosition(int x, int y) {
        this.x = x;
        this.y = y;
    }

    public void setSize(int width, int height) {
        this.width = Math.max(0, width);
        this.height = Math.max(0, height);
    }

    public void onRender() {
        // HUD modules draw themselves through Render2D.
    }

    public void onTick() {
        // Tick-driven modules override this.
    }

    public void onEnable() {
        // Optional hook.
    }

    public void onDisable() {
        // Optional hook.
    }
}
