package ai.injections.agent.module;

import ai.injections.agent.AgentConfig;
import ai.injections.agent.AgentLog;
import ai.injections.agent.Runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Module registry, ordered render/tick dispatch, and modules.json persistence. */
public final class ModuleManager {
    private static final Pattern OBJECT_PATTERN =
            Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\\{([^{}]*)\\}");
    private static final Pattern ENABLED_PATTERN = Pattern.compile("\"enabled\"\\s*:\\s*(true|false)");
    private static final Pattern X_PATTERN = Pattern.compile("\"x\"\\s*:\\s*(-?\\d+)");
    private static final Pattern Y_PATTERN = Pattern.compile("\"y\"\\s*:\\s*(-?\\d+)");

    public static final int NO_WINDOW_POSITION = Integer.MIN_VALUE;

    private final Map<String, Module> modules = new LinkedHashMap<String, Module>();
    private final List<Module> ordered = new ArrayList<Module>();
    private int windowX = NO_WINDOW_POSITION;
    private int windowY = NO_WINDOW_POSITION;

    public synchronized void load(AgentConfig cfg) {
        modules.clear();
        ordered.clear();
        keystrokes = new KeystrokesModule(cfg.defaultEnabled("keystrokes"), 6, 96);
        fps = new FpsModule(cfg.defaultEnabled("fps"), 6, 6);
        cps = new CpsModule(cfg.defaultEnabled("cps"), 6, 20);
        watermark = new WatermarkModule(cfg.defaultEnabled("watermark"), 78, 6);
        sprint = new AutoSprintModule(cfg.defaultEnabled("sprint"), 0, 0);
        animations = new Module("animations", "1.7 animations", false, cfg.defaultEnabled("animations"), 0, 0, 0, 0);
        perf = new Module("perf", "perf patches", false, cfg.defaultEnabled("perf"), 0, 0, 0, 0);
        register(keystrokes);
        register(fps);
        register(cps);
        register(watermark);
        register(sprint);
        register(animations);
        register(perf);
        windowX = NO_WINDOW_POSITION;
        windowY = NO_WINDOW_POSITION;
        readFile();
    }

    private KeystrokesModule keystrokes;
    private FpsModule fps;
    private CpsModule cps;
    private WatermarkModule watermark;
    private AutoSprintModule sprint;
    private Module animations;
    private Module perf;

    private void register(Module module) {
        modules.put(module.getId(), module);
        ordered.add(module);
    }

    public synchronized List<Module> all() {
        return Collections.unmodifiableList(new ArrayList<Module>(ordered));
    }

    public synchronized List<Module> hudModules() {
        List<Module> list = new ArrayList<Module>();
        for (Module module : ordered) {
            if (module.isHud() && module.isEnabled()) {
                list.add(module);
            }
        }
        return list;
    }

    public synchronized Module get(String id) {
        return modules.get(id);
    }

    public synchronized boolean isEnabled(String id) {
        Module module = modules.get(id);
        return module != null && module.isEnabled();
    }

    public synchronized void toggle(String id) {
        Module module = modules.get(id);
        if (module == null) {
            return;
        }
        module.toggle();
        persist();
        Runtime.onModuleToggled(id, module.isEnabled());
    }

    public synchronized void tick() {
        for (Module module : ordered) {
            if (module.isEnabled()) {
                try {
                    module.onTick();
                } catch (Throwable t) {
                    Runtime.logOnce("tick." + module.getId(), t);
                }
            }
        }
    }

    public void recordClick() {
        CpsModule module = cps;
        if (module != null) {
            module.recordClick();
        }
    }

    public synchronized int getWindowX() {
        return windowX;
    }

    public synchronized int getWindowY() {
        return windowY;
    }

    public synchronized void saveWindowPosition(int x, int y) {
        windowX = x;
        windowY = y;
        persist();
    }

    public synchronized void persist() {
        Path file = AgentConfig.dataDirectory().resolve("modules.json");
        StringBuilder json = new StringBuilder();
        json.append("{\n");
        if (windowX != NO_WINDOW_POSITION && windowY != NO_WINDOW_POSITION) {
            json.append("  \"window\": {\"x\": ").append(windowX).append(", \"y\": ").append(windowY).append("},\n");
        }
        int index = 0;
        for (Module module : ordered) {
            json.append("  \"").append(module.getId()).append("\": {")
                    .append("\"enabled\": ").append(module.isEnabled())
                    .append(", \"x\": ").append(module.getX())
                    .append(", \"y\": ").append(module.getY()).append("}");
            index++;
            json.append(index < ordered.size() ? ",\n" : "\n");
        }
        json.append("}\n");
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, json.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            AgentLog.warn("could not write " + file + ": " + e);
        }
    }

    private void readFile() {
        Path file = AgentConfig.dataDirectory().resolve("modules.json");
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            Matcher matcher = OBJECT_PATTERN.matcher(text);
            while (matcher.find()) {
                String key = matcher.group(1);
                String body = matcher.group(2);
                if ("window".equals(key)) {
                    Integer x = readInt(X_PATTERN, body);
                    Integer y = readInt(Y_PATTERN, body);
                    if (x != null && y != null) {
                        windowX = x.intValue();
                        windowY = y.intValue();
                    }
                    continue;
                }
                Module module = modules.get(key);
                if (module == null) {
                    continue;
                }
                Boolean enabled = readBoolean(body);
                Integer x = readInt(X_PATTERN, body);
                Integer y = readInt(Y_PATTERN, body);
                if (enabled != null) {
                    module.setEnabled(enabled.booleanValue());
                }
                if (module.isHud() && x != null && y != null) {
                    module.setPosition(x.intValue(), y.intValue());
                }
            }
        } catch (IOException | RuntimeException e) {
            AgentLog.warn("could not read " + file + ": " + e);
        }
    }

    private static Boolean readBoolean(String body) {
        Matcher m = ENABLED_PATTERN.matcher(body);
        return m.find() ? Boolean.valueOf("true".equals(m.group(1))) : null;
    }

    private static Integer readInt(Pattern pattern, String body) {
        Matcher m = pattern.matcher(body);
        if (!m.find()) {
            return null;
        }
        try {
            return Integer.valueOf(Integer.parseInt(m.group(1)));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
