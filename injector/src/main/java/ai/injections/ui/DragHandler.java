package ai.injections.ui;

import ai.injections.core.Config;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** Drags the frameless menu from empty pixels, clamps it to the screen, snaps to edges and saves. */
public final class DragHandler extends MouseAdapter {
    private static final int SNAP = 24;

    private final JFrame frame;
    private final Config config;
    private Point pressMouse;
    private Point pressLocation;
    private boolean dragging;
    private boolean moved;

    private DragHandler(JFrame frame, Config config) {
        this.frame = frame;
        this.config = config;
    }

    public static void install(JFrame frame, Config config, Component... surfaces) {
        DragHandler handler = new DragHandler(frame, config);
        for (Component surface : surfaces) {
            surface.addMouseListener(handler);
            surface.addMouseMotionListener(handler);
        }
    }

    @Override
    public void mousePressed(MouseEvent e) {
        if (!SwingUtilities.isLeftMouseButton(e)) {
            return;
        }
        dragging = true;
        moved = false;
        pressMouse = e.getLocationOnScreen();
        pressLocation = frame.getLocation();
    }

    @Override
    public void mouseDragged(MouseEvent e) {
        if (!dragging || !SwingUtilities.isLeftMouseButton(e) || pressMouse == null) {
            return;
        }
        Point now = e.getLocationOnScreen();
        int nx = pressLocation.x + (now.x - pressMouse.x);
        int ny = pressLocation.y + (now.y - pressMouse.y);
        if (nx != frame.getX() || ny != frame.getY()) {
            moved = true;
        }
        Rectangle usable = usableBounds(nx + frame.getWidth() / 2, ny + frame.getHeight() / 2);
        nx = clamp(nx, usable.x, usable.x + Math.max(0, usable.width - frame.getWidth()));
        ny = clamp(ny, usable.y, usable.y + Math.max(0, usable.height - frame.getHeight()));
        frame.setLocation(nx, ny);
    }

    @Override
    public void mouseReleased(MouseEvent e) {
        if (!dragging) {
            return;
        }
        dragging = false;
        if (moved) {
            snapAndSave();
        }
        pressMouse = null;
        pressLocation = null;
    }

    private void snapAndSave() {
        Rectangle usable = usableBounds(frame.getX() + frame.getWidth() / 2, frame.getY() + frame.getHeight() / 2);
        int x = frame.getX();
        int y = frame.getY();
        int w = frame.getWidth();
        int h = frame.getHeight();
        if (Math.abs(x - usable.x) <= SNAP) {
            x = usable.x;
        } else if (Math.abs((x + w) - (usable.x + usable.width)) <= SNAP) {
            x = usable.x + usable.width - w;
        }
        if (Math.abs(y - usable.y) <= SNAP) {
            y = usable.y;
        } else if (Math.abs((y + h) - (usable.y + usable.height)) <= SNAP) {
            y = usable.y + usable.height - h;
        }
        x = clamp(x, usable.x, usable.x + Math.max(0, usable.width - w));
        y = clamp(y, usable.y, usable.y + Math.max(0, usable.height - h));
        frame.setLocation(x, y);
        config.setBounds(frame.getBounds());
        config.save();
    }

    public static Rectangle usableBounds(int centerX, int centerY) {
        GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
        GraphicsConfiguration chosen = env.getDefaultScreenDevice().getDefaultConfiguration();
        for (GraphicsDevice device : env.getScreenDevices()) {
            GraphicsConfiguration gc = device.getDefaultConfiguration();
            Rectangle bounds = gc.getBounds();
            if (bounds.contains(centerX, centerY)) {
                chosen = gc;
                break;
            }
        }
        Rectangle bounds = chosen.getBounds();
        Insets insets = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(chosen);
        return new Rectangle(bounds.x + insets.left, bounds.y + insets.top,
                Math.max(0, bounds.width - insets.left - insets.right),
                Math.max(0, bounds.height - insets.top - insets.bottom));
    }

    public static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
