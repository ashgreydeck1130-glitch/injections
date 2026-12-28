package ai.injections.ui;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.Element;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.io.PrintStream;
import java.awt.Insets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/** Thread-safe styled console with a 5000-line ring buffer and bottom-pinned auto-scroll. */
public final class Console extends JPanel {
    public static final int MAX_LINES = 5000;
    private static final String[] TAGS = {"+", ">", "i", "!", "x", "*"};

    private final JTextPane textPane = new JTextPane();
    private final JScrollPane scrollPane;
    private final Map<String, AttributeSet> styles = new HashMap<String, AttributeSet>();
    private final ConcurrentLinkedQueue<Line> pending = new ConcurrentLinkedQueue<Line>();
    private final AtomicBoolean flushScheduled = new AtomicBoolean(false);
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss.SSS");
    private final PrintStream mirror;
    private int lineCount;

    public Console() {
        this(null);
    }

    /** @param mirror optional stream that receives a plain copy of every console line */
    public Console(PrintStream mirror) {
        super(new BorderLayout());
        this.mirror = mirror;
        setOpaque(false);
        textPane.setEditable(false);
        textPane.setFont(Theme.mono(11, 11));
        textPane.setForeground(Theme.TEXT);
        textPane.setBackground(Theme.CONSOLE_BG);
        textPane.setCaretColor(Theme.GREEN);
        textPane.setSelectionColor(new java.awt.Color(61, 255, 140, 70));
        textPane.setSelectedTextColor(Theme.TEXT);
        textPane.setBorder(BorderFactory.createEmptyBorder(5, 7, 5, 5));
        scrollPane = new JScrollPane(textPane);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        scrollPane.setOpaque(false);
        scrollPane.getViewport().setOpaque(false);
        scrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        scrollPane.getVerticalScrollBar().setUnitIncrement(12);
        scrollPane.getVerticalScrollBar().setPreferredSize(new Dimension(6, 0));
        scrollPane.getVerticalScrollBar().setOpaque(false);
        add(scrollPane, BorderLayout.CENTER);
        for (String tag : TAGS) {
            SimpleAttributeSet attrs = new SimpleAttributeSet();
            StyleConstants.setForeground(attrs, Theme.tagColor(tag));
            StyleConstants.setFontFamily(attrs, java.awt.Font.MONOSPACED);
            StyleConstants.setFontSize(attrs, 11);
            styles.put(tag, attrs);
        }
    }

    private String stamp() {
        synchronized (clock) {
            return clock.format(new Date());
        }
    }

    public void log(String tag, String message) {
        final String normalized = normalizeTag(tag);
        final String timestamp = stamp();
        final String clean = sanitize(message);
        final String line = "[" + timestamp + "] [" + normalized + "] " + clean;
        if (mirror != null) {
            mirror.println(line);
            mirror.flush();
        }
        pending.add(new Line(normalized, line));
        scheduleFlush();
    }

    private void scheduleFlush() {
        if (flushScheduled.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(new Runnable() {
                @Override
                public void run() {
                    flushPending();
                }
            });
        }
    }

    private void flushPending() {
        try {
            Line line;
            while ((line = pending.poll()) != null) {
                appendStyledLine(line.tag, line.text);
            }
        } finally {
            flushScheduled.set(false);
            if (!pending.isEmpty()) {
                scheduleFlush();
            }
        }
    }

    private void appendStyledLine(String tag, String text) {
        StyledDocument doc = textPane.getStyledDocument();
        boolean atBottom = isAtBottom();
        try {
            AttributeSet attrs = styleFor(tag);
            doc.insertString(doc.getLength(), text + "\n", attrs);
            lineCount++;
            trimRing(doc);
            if (atBottom) {
                textPane.setCaretPosition(doc.getLength());
            }
        } catch (BadLocationException e) {
            // A concurrent document edit cannot happen on the EDT; ignore a stale offset.
        }
    }

    private void trimRing(StyledDocument doc) {
        try {
            while (lineCount > MAX_LINES) {
                Element root = doc.getDefaultRootElement();
                if (root.getElementCount() == 0) {
                    break;
                }
                Element first = root.getElement(0);
                int end = first.getEndOffset();
                if (end <= 0) {
                    break;
                }
                doc.remove(0, Math.min(end, doc.getLength()));
                lineCount--;
            }
        } catch (BadLocationException e) {
            lineCount = Math.max(0, lineCount - 1);
        }
    }

    private boolean isAtBottom() {
        JScrollBar bar = scrollPane.getVerticalScrollBar();
        return bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - 3;
    }

    private AttributeSet styleFor(String tag) {
        AttributeSet attrs = styles.get(normalizeTag(tag));
        return attrs != null ? attrs : styles.get("i");
    }

    private static String normalizeTag(String tag) {
        String t = tag == null ? "" : tag.trim();
        if (t.startsWith("[") && t.endsWith("]") && t.length() > 2) {
            t = t.substring(1, t.length() - 1);
        }
        if ("+".equals(t) || ">".equals(t) || "i".equals(t) || "!".equals(t) || "x".equals(t) || "*".equals(t)) {
            return t;
        }
        if ("X".equals(t)) {
            return "x";
        }
        return "i";
    }

    private static String sanitize(String message) {
        if (message == null) {
            return "";
        }
        return message.replace("\r", "").replace("\n", " / ");
    }

    /** Types a multi-line banner one character at a time on the EDT. */
    public void typeBanner(final String[] lines, final int msPerChar, final Runnable onDone) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(new Runnable() {
                @Override
                public void run() {
                    typeBanner(lines, msPerChar, onDone);
                }
            });
            return;
        }
        typeLine(lines, 0, msPerChar, onDone);
    }

    private void typeLine(final String[] lines, final int index, final int msPerChar, final Runnable onDone) {
        if (index >= lines.length) {
            if (onDone != null) {
                onDone.run();
            }
            return;
        }
        final StyledDocument doc = textPane.getStyledDocument();
        final String tag = "+";
        final String prefixFixed = "[" + stamp() + "] [+] ";
        final String body = sanitize(lines[index]);
        final AttributeSet attrs = styleFor(tag);
        try {
            boolean atBottom = isAtBottom();
            doc.insertString(doc.getLength(), prefixFixed, attrs);
            lineCount++;
            if (atBottom) {
                textPane.setCaretPosition(doc.getLength());
            }
        } catch (BadLocationException e) {
            // Ignore and carry on with the animation.
        }
        final int[] cursor = {0};
        final Timer timer = new Timer(msPerChar, null);
        timer.addActionListener(new java.awt.event.ActionListener() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                if (cursor[0] >= body.length()) {
                    timer.stop();
                    try {
                        boolean atBottom = isAtBottom();
                        doc.insertString(doc.getLength(), "\n", attrs);
                        trimRing(doc);
                        if (atBottom) {
                            textPane.setCaretPosition(doc.getLength());
                        }
                    } catch (BadLocationException ignored) {
                        // Ignore.
                    }
                    typeLine(lines, index + 1, msPerChar, onDone);
                    return;
                }
                try {
                    boolean atBottom = isAtBottom();
                    int len = body.charAt(cursor[0]) == '\t' ? 1 : 1;
                    doc.insertString(doc.getLength(), body.substring(cursor[0], cursor[0] + len), attrs);
                    cursor[0] += len;
                    if (atBottom) {
                        textPane.setCaretPosition(doc.getLength());
                    }
                } catch (BadLocationException ignored) {
                    cursor[0]++;
                }
            }
        });
        timer.setInitialDelay(msPerChar);
        timer.start();
    }

    private static final class Line {
        final String tag;
        final String text;

        Line(String tag, String text) {
            this.tag = tag;
            this.text = text;
        }
    }
}
