package ai.injections.agent;

import java.net.URLDecoder;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

/** Agent options parsed from vm.loadAgent options, including module defaults. */
public final class AgentConfig {
    private final Map<String, String> options = new LinkedHashMap<String, String>();
    private String markerPath;
    private boolean uninstall;

    private boolean keystrokes = true;
    private boolean fps = true;
    private boolean cps = true;
    private boolean watermark = true;
    private boolean animations = true;
    private boolean autoSprint = false;
    private boolean perf = true;

    private AgentConfig() {
    }

    public static AgentConfig parse(String args) {
        AgentConfig cfg = new AgentConfig();
        if (args != null && !args.trim().isEmpty()) {
            String[] parts = args.split("[;&]");
            for (String part : parts) {
                int eq = part.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = part.substring(0, eq).trim();
                String value = part.substring(eq + 1).trim();
                cfg.options.put(key, value);
                if ("marker".equals(key)) {
                    cfg.markerPath = decode(value);
                } else if ("uninstall".equals(key)) {
                    cfg.uninstall = "true".equalsIgnoreCase(value);
                } else if ("keystrokes".equals(key)) {
                    cfg.keystrokes = Boolean.parseBoolean(value);
                } else if ("fps".equals(key)) {
                    cfg.fps = Boolean.parseBoolean(value);
                } else if ("cps".equals(key)) {
                    cfg.cps = Boolean.parseBoolean(value);
                } else if ("watermark".equals(key)) {
                    cfg.watermark = Boolean.parseBoolean(value);
                } else if ("animations".equals(key)) {
                    cfg.animations = Boolean.parseBoolean(value);
                } else if ("sprint".equals(key)) {
                    cfg.autoSprint = Boolean.parseBoolean(value);
                } else if ("perf".equals(key)) {
                    cfg.perf = Boolean.parseBoolean(value);
                }
            }
        }
        return cfg;
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }

    public String getMarkerPath() {
        return markerPath;
    }

    public Path markerFile() {
        return markerPath == null || markerPath.trim().isEmpty() ? null : Paths.get(markerPath);
    }

    public boolean isUninstall() {
        return uninstall;
    }

    public boolean defaultEnabled(String id) {
        if ("keystrokes".equals(id)) {
            return keystrokes;
        }
        if ("fps".equals(id)) {
            return fps;
        }
        if ("cps".equals(id)) {
            return cps;
        }
        if ("watermark".equals(id)) {
            return watermark;
        }
        if ("animations".equals(id)) {
            return animations;
        }
        if ("sprint".equals(id)) {
            return autoSprint;
        }
        if ("perf".equals(id)) {
            return perf;
        }
        return false;
    }

    public String option(String key) {
        return options.get(key);
    }

    /** %APPDATA%/Injections with a user.home fallback, shared by modules.json and agent.log. */
    public static Path dataDirectory() {
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.trim().isEmpty()) {
            return Paths.get(appData, "Injections");
        }
        return Paths.get(System.getProperty("user.home", "."), "Injections");
    }
}
