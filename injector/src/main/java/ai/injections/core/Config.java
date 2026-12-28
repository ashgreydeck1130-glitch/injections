package ai.injections.core;

import ai.injections.util.Json;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Bounds persistence: %APPDATA%/Injections/config.json with a user.home fallback. */
public final class Config {
    private static final Logger LOG = Logger.getLogger("ai.injections.config");
    public static final int WIDTH = 268;
    public static final int HEIGHT = 196;

    private final Rectangle bounds = new Rectangle(-1, -1, WIDTH, HEIGHT);

    public static Path dataDirectory() {
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.trim().isEmpty()) {
            return Paths.get(appData, "Injections");
        }
        String home = System.getProperty("user.home", ".");
        return Paths.get(home, "Injections");
    }

    public Path file() {
        return dataDirectory().resolve("config.json");
    }

    public Rectangle getBounds() {
        return new Rectangle(bounds);
    }

    public void setBounds(Rectangle value) {
        if (value == null) {
            return;
        }
        bounds.setBounds(value.x, value.y, value.width, value.height);
    }

    public void load() {
        Path path = file();
        if (!Files.isRegularFile(path)) {
            return;
        }
        try {
            String text = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            Map<String, Object> root = Json.parseObject(text);
            int x = (int) Math.round(Json.number(root, "x", bounds.x));
            int y = (int) Math.round(Json.number(root, "y", bounds.y));
            int w = (int) Math.round(Json.number(root, "width", WIDTH));
            int h = (int) Math.round(Json.number(root, "height", HEIGHT));
            bounds.setBounds(x, y, w > 0 ? w : WIDTH, h > 0 ? h : HEIGHT);
        } catch (RuntimeException | IOException e) {
            LOG.log(Level.WARNING, "Could not read " + path + ": " + e.getMessage());
        }
    }

    public boolean save() {
        Path path = file();
        try {
            Files.createDirectories(path.getParent());
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("x", Integer.valueOf(bounds.x));
            root.put("y", Integer.valueOf(bounds.y));
            root.put("width", Integer.valueOf(bounds.width));
            root.put("height", Integer.valueOf(bounds.height));
            Files.write(path, (Json.stringify(root) + System.lineSeparator()).getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Could not write " + path + ": " + e.getMessage());
            return false;
        }
    }
}
