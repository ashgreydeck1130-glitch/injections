package ai.injections.ui;

import ai.injections.audio.Jingle;
import ai.injections.core.Config;
import ai.injections.core.Pipeline;
import ai.injections.core.ProcessScanner;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JToolTip;
import javax.swing.ListCellRenderer;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.plaf.basic.BasicComboBoxUI;
import javax.swing.plaf.basic.BasicComboPopup;
import javax.swing.plaf.basic.ComboPopup;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** The frameless injector menu: title strip, target picker, INJECT button, console. Nothing else. */
public final class InjectorPanel extends JPanel {
    public static final String VERSION = "1.2.0";
    private static final int W = Config.WIDTH;
    private static final int H = Config.HEIGHT;

    private final Config config;
    private final boolean consoleFirst;
    private final Console console;
    private final Pipeline pipeline;
    private final TitleStrip titleStrip;
    private final JComboBox<ProcessScanner.Target> combo;
    private final RefreshButton refreshButton;
    private final NeonButton injectButton;
    private final Timer repaintTimer;
    private final Timer rescanTimer;
    private final AtomicBoolean booted = new AtomicBoolean(false);

    private Pipeline.ButtonState buttonState = Pipeline.ButtonState.INJECT;
    private List<ProcessScanner.Target> targets = new ArrayList<ProcessScanner.Target>();
    private boolean updatingCombo;
    private boolean autoInjectPending;

    public InjectorPanel(Config config) {
        this(config, false);
    }

    /** @param consoleFirst when true, mirror the console to stdout and auto-inject the first target */
    public InjectorPanel(Config config, boolean consoleFirst) {
        super(null);
        this.config = config;
        this.consoleFirst = consoleFirst;
        setOpaque(false);
        setPreferredSize(new Dimension(W, H));
        console = consoleFirst ? new Console(System.out) : new Console();
        pipeline = new Pipeline(console, new Pipeline.Listener() {
            @Override
            public void onTargets(final List<ProcessScanner.Target> list, final boolean initial) {
                SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        applyTargets(list);
                    }
                });
            }

            @Override
            public void onStatus(final Pipeline.Status status) {
                SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        titleStrip.setStatus(status);
                    }
                });
            }

            @Override
            public void onButtonState(final Pipeline.ButtonState state, final int percent) {
                SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        applyButtonState(state, percent);
                    }
                });
            }
        });

        titleStrip = new TitleStrip();
        add(titleStrip);
        titleStrip.setBounds(0, 0, W, 30);

        combo = new JComboBox<ProcessScanner.Target>();
        combo.setUI(new DarkComboUI());
        combo.setFont(Theme.mono(Font.PLAIN, 11));
        combo.setForeground(Theme.TEXT);
        combo.setBackground(Theme.FIELD);
        combo.setBorder(BorderFactory.createLineBorder(Theme.FIELD_BORDER));
        combo.setFocusable(false);
        combo.setMaximumRowCount(6);
        combo.setRenderer(new TargetRenderer());
        combo.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (!updatingCombo && buttonState != Pipeline.ButtonState.WORKING) {
                    if (buttonState == Pipeline.ButtonState.INJECTED || buttonState == Pipeline.ButtonState.RETRY) {
                        buttonState = Pipeline.ButtonState.INJECT;
                    }
                    updateInjectButton();
                }
            }
        });
        add(combo);
        combo.setBounds(12, 36, 198, 26);

        refreshButton = new RefreshButton();
        refreshButton.setToolTipText("refresh targets");
        refreshButton.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                pipeline.requestScan(true, false);
            }
        });
        add(refreshButton);
        refreshButton.setBounds(216, 36, 40, 26);

        injectButton = new NeonButton();
        injectButton.setText("INJECT");
        injectButton.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (buttonState == Pipeline.ButtonState.WORKING) {
                    return;
                }
                ProcessScanner.Target selected = (ProcessScanner.Target) combo.getSelectedItem();
                if (selected == null && !targets.isEmpty()) {
                    selected = targets.get(0);
                }
                if (selected == null) {
                    return;
                }
                pipeline.requestInject(selected);
            }
        });
        add(injectButton);
        injectButton.setBounds(12, 68, 244, 44);

        add(console);
        console.setBounds(12, 118, 244, 66);

        repaintTimer = new Timer(50, new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                titleStrip.repaint();
            }
        });
        repaintTimer.setRepeats(true);
        repaintTimer.start();

        rescanTimer = new Timer(3000, new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (isShowing() && !pipeline.isBusy()) {
                    pipeline.requestScan(false, false);
                }
            }
        });
        rescanTimer.setRepeats(true);

        applyButtonState(Pipeline.ButtonState.INJECT, 0);
        updateInjectButton();
    }

    public Component[] getDragSurfaces() {
        return new Component[]{this, titleStrip};
    }

    public void startBootSequence() {
        if (!booted.compareAndSet(false, true)) {
            return;
        }
        Thread jingle = new Thread(new Runnable() {
            @Override
            public void run() {
                Jingle.playOpen();
            }
        }, "injections-open-jingle");
        jingle.setDaemon(true);
        jingle.start();
        titleStrip.setStatus(Pipeline.Status.SCANNING);
        final String[] banner = {
                "+----------------------+",
                "|      INJECTIONS      |",
                "|  attach / transform  |",
                "+----------------------+"
        };
        console.typeBanner(banner, 30, new Runnable() {
            @Override
            public void run() {
                console.log("i", "Injections " + VERSION + " - Minecraft 1.8.9 external overlay");
                console.log("i", "right shift opens the menu once injected");
                console.log("*", "config " + config.file());
                if (consoleFirst) {
                    console.log("i", "console loader - scanning, selecting and injecting automatically");
                }
                autoInjectPending = consoleFirst;
                rescanTimer.start();
                pipeline.requestScan(true, true);
            }
        });
    }

    public void shutdown() {
        repaintTimer.stop();
        rescanTimer.stop();
        pipeline.shutdown();
    }

    private void applyTargets(List<ProcessScanner.Target> list) {
        this.targets = list == null ? new ArrayList<ProcessScanner.Target>() : new ArrayList<ProcessScanner.Target>(list);
        updatingCombo = true;
        try {
            ProcessScanner.Target previous = (ProcessScanner.Target) combo.getSelectedItem();
            String previousPid = previous == null ? null : previous.pid;
            combo.removeAllItems();
            int keepIndex = -1;
            for (int i = 0; i < targets.size(); i++) {
                ProcessScanner.Target target = targets.get(i);
                combo.addItem(target);
                if (previousPid != null && previousPid.equals(target.pid)) {
                    keepIndex = i;
                }
            }
            if (keepIndex >= 0) {
                combo.setSelectedIndex(keepIndex);
            } else if (!targets.isEmpty()) {
                combo.setSelectedIndex(0);
            }
        } catch (RuntimeException e) {
            // A broken look-and-feel or font setup must not block detection or auto-inject.
            console.log("!", "target picker refresh warning: " + e);
        } finally {
            updatingCombo = false;
        }
        boolean hasTargets = !targets.isEmpty();
        combo.setEnabled(hasTargets && buttonState != Pipeline.ButtonState.WORKING);
        if (buttonState == Pipeline.ButtonState.INJECTED && !hasTargets) {
            buttonState = Pipeline.ButtonState.INJECT;
        }
        updateInjectButton();
        maybeAutoInject();
    }

    private void applyButtonState(Pipeline.ButtonState state, int percent) {
        Pipeline.ButtonState previous = this.buttonState;
        this.buttonState = state;
        if (state == Pipeline.ButtonState.INJECTED && previous != Pipeline.ButtonState.INJECTED) {
            Jingle.playSuccess();
        } else if (state == Pipeline.ButtonState.RETRY && previous != Pipeline.ButtonState.RETRY) {
            Jingle.playFailure();
        }
        switch (state) {
            case WORKING:
                injectButton.setText("WORKING " + Math.max(0, Math.min(100, percent)) + "%");
                injectButton.setAccent(Theme.AMBER);
                break;
            case INJECTED:
                injectButton.setText("INJECTED");
                injectButton.setAccent(Theme.GREEN);
                break;
            case RETRY:
                injectButton.setText("RETRY");
                injectButton.setAccent(Theme.RED);
                break;
            case INJECT:
            default:
                injectButton.setText("INJECT");
                injectButton.setAccent(Theme.GREEN);
                break;
        }
        refreshButton.setEnabled(state != Pipeline.ButtonState.WORKING);
        refreshButton.repaint();
        combo.setEnabled(!targets.isEmpty() && state != Pipeline.ButtonState.WORKING);
        if (consoleFirst) {
            if (state == Pipeline.ButtonState.INJECTED && previous != Pipeline.ButtonState.INJECTED) {
                console.log("i", "console loader complete - press RIGHT SHIFT in game");
            } else if (state == Pipeline.ButtonState.RETRY && previous != Pipeline.ButtonState.RETRY) {
                console.log("!", "console auto-inject failed - read the error above, fix it, then press RETRY");
            }
        }
        updateInjectButton();
    }

    private void updateInjectButton() {
        boolean working = buttonState == Pipeline.ButtonState.WORKING;
        boolean hasTargets = !targets.isEmpty();
        boolean enabled;
        if (working) {
            enabled = false;
        } else if (buttonState == Pipeline.ButtonState.INJECTED) {
            enabled = false;
        } else {
            enabled = hasTargets;
        }
        injectButton.setEnabled(enabled);
        if (working) {
            injectButton.setToolTipText(null);
        } else if (!hasTargets) {
            injectButton.setToolTipText("launch 1.8.9 first");
        } else if (buttonState == Pipeline.ButtonState.INJECTED) {
            injectButton.setToolTipText("right shift opens the menu in game");
        } else {
            injectButton.setToolTipText(null);
        }
        injectButton.repaint();
    }

    private void maybeAutoInject() {
        if (!consoleFirst || !autoInjectPending || buttonState != Pipeline.ButtonState.INJECT) {
            return;
        }
        if (targets.isEmpty() || pipeline.isBusy()) {
            return;
        }
        ProcessScanner.Target chosen = (ProcessScanner.Target) combo.getSelectedItem();
        if (chosen == null) {
            chosen = targets.get(0);
        }
        autoInjectPending = false;
        console.log(">", "console loader: auto-selecting pid " + chosen.pid + " (" + chosen.javaVersion + ")");
        pipeline.requestInject(chosen);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            Theme.aa(g);
            int w = getWidth();
            int h = getHeight();
            RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, 20f, 20f);
            g.setPaint(new GradientPaint(0, 0, Theme.BG, 0, h, Theme.BG_BOTTOM));
            g.fill(shape);

            // Subtle glass sheen across the top half.
            g.setPaint(new GradientPaint(0, 0, new Color(255, 255, 255, 16), 0, 54, new Color(255, 255, 255, 0)));
            g.fill(new RoundRectangle2D.Float(1f, 1f, w - 2f, 54f, 18f, 18f));

            // Faint scanlines clipped to the rounded glass.
            java.awt.Shape oldClip = g.getClip();
            g.clip(shape);
            g.setColor(new Color(255, 255, 255, 7));
            for (int y = 0; y < h; y += 3) {
                g.drawLine(0, y, w, y);
            }
            g.setColor(new Color(0, 0, 0, 46));
            for (int y = 1; y < h; y += 3) {
                g.drawLine(0, y, w, y);
            }
            // Green top accent hairline, fading out at both ends.
            g.setColor(new Color(61, 255, 140, 28));
            g.fillRect(14, 0, w - 28, 1);
            g.setColor(new Color(61, 255, 140, 120));
            g.fillRect(48, 0, Math.max(0, w - 96), 1);
            g.setClip(oldClip);

            g.setColor(new Color(61, 255, 140, 56));
            g.setStroke(new BasicStroke(1f));
            g.draw(shape);
        } finally {
            g.dispose();
        }
    }

    /** Title strip: glitching wordmark, pulsing status dot, close. */
    private final class TitleStrip extends JComponent {
        private Pipeline.Status status = Pipeline.Status.IDLE;
        private final CloseButton closeButton;

        TitleStrip() {
            setOpaque(false);
            setLayout(null);
            closeButton = new CloseButton();
            closeButton.setToolTipText("close");
            closeButton.addActionListener(new ActionListener() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    Window window = SwingUtilities.getWindowAncestor(InjectorPanel.this);
                    if (window != null) {
                        window.dispatchEvent(new WindowEvent(window, WindowEvent.WINDOW_CLOSING));
                    }
                }
            });
            add(closeButton);
            closeButton.setBounds(W - 24, 4, 22, 22);
            setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
        }

        void setStatus(Pipeline.Status status) {
            this.status = status == null ? Pipeline.Status.IDLE : status;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                Theme.aa(g);
                long now = System.nanoTime();
                Font wordmark = Theme.mono(Font.BOLD, 13);
                GlitchText.paint(g, "INJECTIONS", 14, 20, wordmark, now, Theme.GREEN);

                // Pulsing status dot at x=228.
                Color dotColor;
                switch (status) {
                    case SCANNING:
                        dotColor = Theme.AMBER;
                        break;
                    case ATTACHED:
                        dotColor = Theme.GREEN;
                        break;
                    case FAILED:
                        dotColor = Theme.RED;
                        break;
                    case IDLE:
                    default:
                        dotColor = Theme.GREY;
                        break;
                }
                double pulse = 0.5 + 0.5 * Math.sin(now / 240_000_000.0);
                int cx = W - 36;
                int cy = 15;
                g.setColor(Theme.alpha(dotColor, (int) (20 + pulse * 46)));
                g.fillOval(cx - 6, cy - 6, 12, 12);
                g.setColor(Theme.alpha(dotColor, (int) (150 + pulse * 105)));
                g.fillOval(cx - 3, cy - 3, 6, 6);
                g.setColor(Theme.alpha(dotColor, 90));
                g.drawOval(cx - 4, cy - 4, 8, 8);
            } finally {
                g.dispose();
            }
        }
    }

    private static final class CloseButton extends JButton {
        CloseButton() {
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(BorderFactory.createEmptyBorder());
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                Theme.aa(g);
                int w = getWidth();
                int h = getHeight();
                if (getModel().isRollover() || getModel().isPressed()) {
                    g.setColor(new Color(255, 86, 94, getModel().isPressed() ? 90 : 52));
                    g.fillRoundRect(2, 2, w - 4, h - 4, 8, 8);
                }
                g.setColor(getModel().isRollover() ? Theme.RED : Theme.alpha(Theme.TEXT, 180));
                g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int p = 7;
                g.drawLine(p, p, w - p, h - p);
                g.drawLine(w - p, p, p, h - p);
            } finally {
                g.dispose();
            }
        }
    }

    /** Full-width 44px pill with neon accent states. */
    private static final class NeonButton extends JButton {
        private Color accent = Theme.GREEN;

        NeonButton() {
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(BorderFactory.createEmptyBorder());
            setFont(Theme.mono(Font.BOLD, 13));
        }

        void setAccent(Color accent) {
            this.accent = accent;
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                Theme.aa(g);
                int w = getWidth();
                int h = getHeight();
                ButtonModel model = getModel();
                boolean enabled = isEnabled();
                Color a = enabled ? accent : Theme.DIM;
                Color fillTop;
                Color fillBottom;
                Color border;
                Color text;
                if (!enabled) {
                    fillTop = new Color(18, 24, 26, 220);
                    fillBottom = new Color(12, 17, 19, 220);
                    border = new Color(54, 68, 68, 190);
                    text = new Color(120, 132, 134, 220);
                } else {
                    float brighten = model.isPressed() ? -0.18f : (model.isRollover() ? 0.16f : 0f);
                    fillTop = Theme.mix(new Color(a.getRed(), a.getGreen(), a.getBlue(), 46), Color.WHITE, Math.max(0f, brighten) * 0.25f);
                    fillBottom = new Color(a.getRed(), a.getGreen(), a.getBlue(), 26);
                    border = Theme.alpha(a, model.isRollover() ? 235 : 170);
                    text = Theme.mix(Theme.TEXT, a, model.isRollover() ? 0.55f : 0.25f);
                }
                RoundRectangle2D rect = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, 10f, 10f);
                g.setPaint(new GradientPaint(0, 0, fillTop, 0, h, fillBottom));
                g.fill(rect);
                if (enabled) {
                    // Neon edge glow.
                    g.setColor(Theme.alpha(a, model.isRollover() ? 70 : 36));
                    g.setStroke(new BasicStroke(4f));
                    g.draw(new RoundRectangle2D.Float(2f, 2f, w - 4f, h - 4f, 8f, 8f));
                }
                g.setColor(border);
                g.setStroke(new BasicStroke(1.2f));
                g.draw(rect);

                String label = getText() == null ? "" : getText();
                g.setFont(getFont());
                FontMetrics fm = g.getFontMetrics();
                int tx = (w - fm.stringWidth(label)) / 2;
                int ty = (h - fm.getHeight()) / 2 + fm.getAscent();
                if (enabled) {
                    g.setColor(Theme.alpha(a, 80));
                    g.drawString(label, tx, ty + 1);
                }
                g.setColor(text);
                g.drawString(label, tx, ty);
            } finally {
                g.dispose();
            }
        }
    }

    /** 40x26 refresh chip with a hand-drawn circular arrow. */
    private static final class RefreshButton extends JButton {
        RefreshButton() {
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(BorderFactory.createEmptyBorder());
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                Theme.aa(g);
                int w = getWidth();
                int h = getHeight();
                boolean enabled = isEnabled();
                Color fg = enabled ? (getModel().isRollover() ? Theme.GREEN : Theme.alpha(Theme.TEXT, 190)) : Theme.DIM;
                RoundRectangle2D rect = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, 8f, 8f);
                g.setColor(getModel().isPressed() && enabled ? new Color(61, 255, 140, 32) : Theme.FIELD);
                g.fill(rect);
                g.setColor(enabled && getModel().isRollover() ? Theme.alpha(Theme.GREEN, 190) : Theme.FIELD_BORDER);
                g.setStroke(new BasicStroke(1f));
                g.draw(rect);

                int cx = w / 2;
                int cy = h / 2;
                int r = 6;
                g.setColor(fg);
                g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawArc(cx - r, cy - r, r * 2, r * 2, 35, 285);
                int ax = cx + (int) Math.round(Math.cos(Math.toRadians(35)) * r);
                int ay = cy - (int) Math.round(Math.sin(Math.toRadians(35)) * r);
                g.drawLine(ax, ay, ax - 3, ay - 3);
                g.drawLine(ax, ay, ax + 3, ay - 2);
            } finally {
                g.dispose();
            }
        }
    }

    private static final class TargetRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
            super.getListCellRendererComponent(list, value, index, selected, focus);
            setFont(Theme.mono(Font.PLAIN, 11));
            setBorder(BorderFactory.createEmptyBorder(3, 7, 3, 7));
            if (selected) {
                setBackground(new Color(36, 74, 54));
                setForeground(Theme.TEXT);
            } else {
                setBackground(Theme.FIELD);
                setForeground(Theme.TEXT);
            }
            if (value == null) {
                setText(targetsPlaceholder());
            }
            return this;
        }

        private static String targetsPlaceholder() {
            return "no 1.8.9 target";
        }
    }

    /** Dark combo UI with a custom neon chevron and dark popup. */
    private static final class DarkComboUI extends BasicComboBoxUI {
        @Override
        protected JButton createArrowButton() {
            JButton arrow = new JButton() {
                @Override
                protected void paintComponent(Graphics graphics) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    try {
                        Theme.aa(g);
                        g.setColor(isEnabled() ? Theme.GREEN : Theme.DIM);
                        g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        int cx = getWidth() / 2;
                        int cy = getHeight() / 2;
                        g.drawLine(cx - 4, cy - 2, cx, cy + 2);
                        g.drawLine(cx, cy + 2, cx + 4, cy - 2);
                    } finally {
                        g.dispose();
                    }
                }
            };
            arrow.setContentAreaFilled(false);
            arrow.setBorderPainted(false);
            arrow.setFocusPainted(false);
            arrow.setOpaque(false);
            arrow.setBorder(BorderFactory.createEmptyBorder());
            return arrow;
        }

        @Override
        public void paintCurrentValueBackground(Graphics graphics, java.awt.Rectangle bounds, boolean hasFocus) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setColor(Theme.FIELD);
                g.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);
            } finally {
                g.dispose();
            }
        }

        @Override
        protected ComboPopup createPopup() {
            BasicComboPopup popup = new BasicComboPopup(comboBox) {
                @Override
                protected JScrollPane createScroller() {
                    JScrollPane pane = super.createScroller();
                    pane.setBorder(BorderFactory.createEmptyBorder());
                    pane.getViewport().setBackground(Theme.FIELD);
                    pane.setBackground(Theme.FIELD);
                    return pane;
                }
            };
            popup.setBorder(BorderFactory.createLineBorder(Theme.FIELD_BORDER));
            return popup;
        }
    }
}
