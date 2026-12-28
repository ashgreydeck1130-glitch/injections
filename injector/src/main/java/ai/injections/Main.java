package ai.injections;

import ai.injections.core.Attacher;
import ai.injections.core.Config;
import ai.injections.ui.DragHandler;
import ai.injections.ui.InjectorPanel;
import ai.injections.ui.Theme;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Color;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.RoundRectangle2D;
import java.io.PrintStream;

/**
 * Entry point for the Injections injector. A terminal launch runs the console loader first:
 * it scans, picks Minecraft 1.8.9 and injects it automatically while mirroring every step
 * to the terminal. A window launch opens the injector menu for manual INJECT.
 */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) {
        if (wantsHelp(args)) {
            printHelp();
            return;
        }
        final boolean consoleFirst = useConsoleFirst(args);
        if (!Attacher.bootstrap(args, consoleFirst)) {
            return;
        }
        if (consoleFirst) {
            printConsoleBanner();
        }
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                configureLookAndFeel();
                new InjectorFrame(consoleFirst).open();
            }
        });
    }

    private static boolean wantsHelp(String[] args) {
        if (args == null) {
            return false;
        }
        for (String arg : args) {
            if ("--help".equalsIgnoreCase(arg) || "-h".equalsIgnoreCase(arg) || "-?".equals(arg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean useConsoleFirst(String[] args) {
        if (args != null) {
            for (String arg : args) {
                if ("--gui".equalsIgnoreCase(arg)) {
                    return false;
                }
            }
            for (String arg : args) {
                if ("--console".equalsIgnoreCase(arg) || "-c".equalsIgnoreCase(arg)) {
                    return true;
                }
            }
        }
        if (System.console() != null) {
            return true;
        }
        String term = System.getenv("TERM");
        if (term != null && !term.trim().isEmpty() && !"dumb".equalsIgnoreCase(term.trim())) {
            return true;
        }
        String wt = System.getenv("WT_SESSION");
        return wt != null && !wt.trim().isEmpty();
    }

    private static void printConsoleBanner() {
        printLine("");
        printLine("  INJECTIONS " + InjectorPanel.VERSION + " // console loader");
        printLine("  Minecraft 1.8.9 // scanning Java processes...");
        printLine("");
    }

    private static void printHelp() {
        printLine("Injections " + InjectorPanel.VERSION);
        printLine("usage: java -jar Injections.jar [--console | --gui]");
        printLine("  --console, -c   scan in the terminal, auto-select Minecraft 1.8.9 and inject first");
        printLine("  --gui           open the injector menu without automatic terminal injection");
        printLine("  --help, -h      show this help");
        printLine("");
        printLine("With no option, a terminal launch uses console-first mode and a window launch opens the menu.");
    }

    private static void printLine(String text) {
        PrintStream out = System.out;
        if (out != null) {
            out.println(text);
            out.flush();
        }
    }

    private static void configureLookAndFeel() {
        UIManager.put("ToolTip.background", new Color(16, 22, 24, 245));
        UIManager.put("ToolTip.foreground", Theme.TEXT);
        UIManager.put("ToolTip.font", Theme.mono(java.awt.Font.PLAIN, 11));
        UIManager.put("ToolTip.border", javax.swing.BorderFactory.createLineBorder(Theme.alpha(Theme.GREEN, 150)));
        UIManager.put("ComboBox.selectionBackground", new Color(36, 74, 54));
        UIManager.put("ComboBox.selectionForeground", Theme.TEXT);
        UIManager.put("ComboBox.background", Theme.FIELD);
        UIManager.put("ComboBox.foreground", Theme.TEXT);
        UIManager.put("ScrollBar.width", 6);
    }

    private static final class InjectorFrame extends JFrame {
        private final Config config = new Config();
        private final InjectorPanel panel;

        InjectorFrame(boolean consoleFirst) {
            super("Injections");
            setUndecorated(true);
            setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            setAlwaysOnTop(true);
            setResizable(false);
            config.load();
            panel = new InjectorPanel(config, consoleFirst);
            setContentPane(panel);
            setSize(Config.WIDTH, Config.HEIGHT);

            try {
                setBackground(new Color(0, 0, 0, 0));
            } catch (RuntimeException e) {
                setBackground(Theme.BG);
            }
            try {
                setOpacity(0.95f);
            } catch (RuntimeException e) {
                // Opacity is optional on headless/non-translucent graphics configurations.
            }
            try {
                setShape(new RoundRectangle2D.Double(0, 0, Config.WIDTH, Config.HEIGHT, 20, 20));
            } catch (RuntimeException e) {
                // Shape clipping is optional on non-translucent graphics configurations.
            }

            Rectangle usable = DragHandler.usableBounds(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds().x + 1,
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds().y + 1);
            Rectangle saved = config.getBounds();
            int x;
            int y;
            if (saved.x < 0 || saved.y < 0) {
                x = usable.x + Math.max(0, (usable.width - Config.WIDTH) / 2);
                y = usable.y + Math.max(0, (usable.height - Config.HEIGHT) / 2);
            } else {
                x = saved.x;
                y = saved.y;
            }
            x = DragHandler.clamp(x, usable.x, usable.x + Math.max(0, usable.width - Config.WIDTH));
            y = DragHandler.clamp(y, usable.y, usable.y + Math.max(0, usable.height - Config.HEIGHT));
            setLocation(x, y);

            DragHandler.install(this, config, panel.getDragSurfaces());
            addWindowListener(new WindowAdapter() {
                @Override
                public void windowOpened(WindowEvent e) {
                    panel.startBootSequence();
                }

                @Override
                public void windowClosed(WindowEvent e) {
                    panel.shutdown();
                }

                @Override
                public void windowClosing(WindowEvent e) {
                    panel.shutdown();
                }
            });
        }

        void open() {
            setVisible(true);
        }
    }
}
