package ai.injections.agent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Minimal thread-safe logger. Failures inside the agent must never reach the game thread. */
public final class AgentLog {
    private static final Set<String> ONCE = ConcurrentHashMap.newKeySet();
    private static final Object LOCK = new Object();
    private static final SimpleDateFormat CLOCK = new SimpleDateFormat("HH:mm:ss.SSS");

    private AgentLog() {
    }

    public static void info(String message) {
        write("INFO", message);
    }

    public static void warn(String message) {
        write("WARN", message);
    }

    public static void error(String message) {
        write("ERROR", message);
    }

    public static void error(String message, Throwable t) {
        write("ERROR", message + ": " + t);
    }

    public static void once(String key, String message) {
        if (ONCE.add(key)) {
            write("ONCE", message);
        }
    }

    private static void write(String level, String message) {
        String line;
        synchronized (CLOCK) {
            line = "[" + CLOCK.format(new Date()) + "] [" + level + "] " + message;
        }
        synchronized (LOCK) {
            System.err.println("[Injections] " + line);
            try {
                Path dir = AgentConfig.dataDirectory();
                Files.createDirectories(dir);
                Path log = dir.resolve("agent.log");
                Files.write(log, (line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException | RuntimeException ignored) {
                // Logging to disk is best effort only.
            }
        }
    }
}
