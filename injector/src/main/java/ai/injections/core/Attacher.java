package ai.injections.core;

import ai.injections.util.TempPayload;

import com.sun.tools.attach.AttachNotSupportedException;
import com.sun.tools.attach.VirtualMachine;
import com.sun.tools.attach.VirtualMachineDescriptor;
import com.sun.tools.attach.spi.AttachProvider;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.Reader;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Attach API wrapper with typed failures and raw exception text preserved. */
public final class Attacher {
    public enum ErrorCode {
        VERSION_MISMATCH, NO_TOOLS_JAR, ATTACH_DISABLED, TIMEOUT, AGENT_ERROR
    }

    public static final class AttachmentException extends Exception {
        private final ErrorCode code;

        public AttachmentException(ErrorCode code, String raw) {
            super(raw);
            this.code = code;
        }

        public ErrorCode getCode() {
            return code;
        }

        public String rawText() {
            return getMessage() == null ? "" : getMessage();
        }
    }

    public static final class AgentReport {
        private final Map<String, String> values = new LinkedHashMap<String, String>();

        public String status() {
            return get("status", "");
        }

        public boolean isOk() {
            return "OK".equalsIgnoreCase(status());
        }

        public String get(String key, String fallback) {
            String value = values.get(key);
            return value == null ? fallback : value;
        }

        public int getInt(String key, int fallback) {
            try {
                return Integer.parseInt(get(key, String.valueOf(fallback)).trim());
            } catch (NumberFormatException e) {
                return fallback;
            }
        }

        public String error() {
            return get("error", "agent reported status=" + status());
        }

        void add(String key, String value) {
            values.put(key, value);
        }
    }

    public static final class Session {
        private final VirtualMachine vm;
        private boolean loadProtocolWarning;

        private Session(VirtualMachine vm) {
            this.vm = vm;
        }

        public Properties readProperties() throws AttachmentException {
            try {
                Properties properties = vm.getSystemProperties();
                return properties == null ? new Properties() : properties;
            } catch (Throwable t) {
                throw classify("read system properties from pid " + vm.id(), t);
            }
        }

        public String readProperty(String key) throws AttachmentException {
            return readProperties().getProperty(key);
        }

        public void loadAgent(String agentPath, String options) throws AttachmentException {
            loadProtocolWarning = false;
            try {
                vm.loadAgent(agentPath, options);
            } catch (Throwable t) {
                if (isCrossVersionAttachReply(t)) {
                    // The load command was accepted, but the reply format differs between
                    // attach versions: Java 8 client -> Java 9+ target throws IOException
                    // "Non-numeric value found", newer client -> Java 8 target throws
                    // AgentLoadException "0". The marker file reports the real result.
                    loadProtocolWarning = true;
                    return;
                }
                throw classify("loadAgent " + agentPath, t);
            }
        }

        /** True when loadAgent saw a cross-version reply warning; poll the marker for the result. */
        public boolean loadReportedProtocolWarning() {
            return loadProtocolWarning;
        }

        public void detach() throws AttachmentException {
            try {
                vm.detach();
            } catch (Throwable t) {
                throw classify("detach pid " + vm.id(), t);
            }
        }
    }

    private Attacher() {
    }

    /**
     * Verifies the Attach API classes and the native attach library. Injections.jar bundles both,
     * so this normally succeeds without tools.jar. If the bundled classes are missing, a JDK 8
     * tools.jar is added to the system loader as before.
     */
    public static void requireToolsJar() throws AttachmentException {
        try {
            Class.forName("com.sun.tools.attach.VirtualMachine");
        } catch (Throwable first) {
            loadToolsJar(first);
        }
        try {
            System.loadLibrary("attach");
        } catch (Throwable t) {
            throw new AttachmentException(ErrorCode.NO_TOOLS_JAR,
                    "Attach API native library could not load: " + t
                            + " (java " + safe(System.getProperty("java.version"))
                            + ", " + System.getProperty("os.name", "?") + "/" + System.getProperty("os.arch", "?")
                            + ", java.library.path=" + System.getProperty("java.library.path", "?") + ")");
        }
    }

    private static void loadToolsJar(Throwable first) throws AttachmentException {
        Path tools = locateToolsJar();
        if (tools != null) {
            try {
                ClassLoader system = ClassLoader.getSystemClassLoader();
                if (system instanceof URLClassLoader) {
                    Method addUrl = URLClassLoader.class.getDeclaredMethod("addURL", URL.class);
                    addUrl.setAccessible(true);
                    addUrl.invoke(system, tools.toUri().toURL());
                }
                Class.forName("com.sun.tools.attach.VirtualMachine");
                return;
            } catch (Throwable t) {
                throw new AttachmentException(ErrorCode.NO_TOOLS_JAR,
                        "tools.jar at " + tools + " could not be loaded: " + t);
            }
        }
        String home = System.getProperty("java.home", "?");
        throw new AttachmentException(ErrorCode.NO_TOOLS_JAR,
                "Attach API unavailable: " + first + " (tools.jar not found under " + home + ")");
    }

    private static Path locateToolsJar() {
        String home = System.getProperty("java.home", "");
        List<Path> candidates = new ArrayList<Path>();
        if (!home.isEmpty()) {
            Path jh = Paths.get(home);
            candidates.add(jh.resolve("../lib/tools.jar").normalize());
            candidates.add(jh.resolve("lib/tools.jar").normalize());
            candidates.add(jh.resolve("../jre/lib/tools.jar").normalize());
        }
        String envHome = System.getenv("JAVA_HOME");
        if (envHome != null && !envHome.trim().isEmpty()) {
            candidates.add(Paths.get(envHome, "lib", "tools.jar"));
        }
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    public static List<VirtualMachineDescriptor> listVirtualMachines() throws AttachmentException {
        requireToolsJar();
        try {
            return VirtualMachine.list();
        } catch (Throwable t) {
            throw classify("list JVMs", t);
        }
    }

    public static Session attach(String pid) throws AttachmentException {
        requireToolsJar();
        try {
            return new Session(VirtualMachine.attach(pid));
        } catch (Throwable t) {
            throw classify("attach to pid " + pid, t);
        }
    }

    /** Result of checking one JVM's properties for Minecraft 1.8.9 compatibility. */
    public static final class Compatibility {
        public final boolean minecraft;
        public final boolean version189;
        public final boolean javaOk;
        public final boolean compatible;
        public final String summary;

        Compatibility(boolean minecraft, boolean version189, boolean javaOk, String summary) {
            this.minecraft = minecraft;
            this.version189 = version189;
            this.javaOk = javaOk;
            this.compatible = minecraft && version189 && javaOk;
            this.summary = summary;
        }
    }

    /**
     * Accepts Minecraft 1.8.9 launched by vanilla, Forge/LaunchWrapper, Prism Launcher,
     * Legacy Launcher, or a third-party wrapper. Java 8 or newer is accepted for the game
     * and for the injector.
     */
    public static Compatibility evaluate(String javaVersion, String command, String classPath,
                                         String displayName, Properties properties) {
        String cmd = lower(command);
        String cp = lower(classPath);
        String disp = lower(displayName);
        // Prism Launcher starts the game through org.prismlauncher.EntryPoint and keeps the real
        // main class and game arguments in system properties. Never log the game arguments.
        String prismMain = lower(property(properties, "org.prismlauncher.launch.mainclass"));
        String prismArgs = lower(prismGameArgs(properties));
        String prismVersion = lower(prismGameVersion(properties));
        String launchCmd = cmd + "\n" + prismMain + "\n" + prismArgs;
        String combined = cmd + "\n" + cp + "\n" + disp + "\n" + prismMain + "\n" + prismArgs;
        // Use only Prism's --version token: instance paths and names may contain "1.8.9".
        boolean version189 = contains189(cmd) || contains189(cp) || contains189(disp)
                || contains189(prismVersion) || propertiesMention189(properties);
        // The Legacy Launcher window accepts --version and --username as its own options, so
        // exclude the launcher JVMs before the generic launcher-argument rules run.
        boolean minecraft = !looksLikeLegacyLauncherWindow(command, displayName, properties)
                && looksLikeMinecraft(combined, launchCmd, version189, properties);
        boolean javaOk = isJava8Plus(javaVersion);
        String summary;
        if (!minecraft) {
            summary = "not Minecraft";
        } else if (!version189) {
            summary = "Minecraft, but not 1.8.9";
        } else if (!javaOk) {
            summary = "Minecraft 1.8.9 needs Java 8+ (found " + safe(javaVersion) + ")";
        } else {
            summary = "Minecraft 1.8.9 on Java " + safe(javaVersion);
        }
        return new Compatibility(minecraft, version189, javaOk, summary);
    }

    /** Backwards-compatible check for callers that only have java.version and sun.java.command. */
    public static boolean isCompatible(String javaVersion, String command) {
        return evaluate(javaVersion, command, null, null, null).compatible;
    }

    private static boolean looksLikeMinecraft(String combined, String commandLower, boolean version189, Properties properties) {
        if (combined.contains("net.minecraft.client.main.main")
                || combined.contains("net.minecraft.launchwrapper.launch")
                || combined.contains("minecraft.client")
                || combined.contains("net.minecraftforge")
                || combined.contains("fmltweaker")
                || combined.contains("lunar")
                || combined.contains("badlion")
                || combined.contains("labymod")
                || combined.contains("--gamedir")
                || combined.contains("--assetindex")
                || combined.contains("--assetsdir")
                || combined.contains("--tweakclass")) {
            return true;
        }
        if (commandLower.contains("--username") && commandLower.contains("--version")) {
            return true;
        }
        if (combined.contains("minecraft") && version189) {
            return true;
        }
        if (properties != null) {
            if (!property(properties, "ll.emu").trim().isEmpty()) {
                return true;
            }
            for (String key : properties.stringPropertyNames()) {
                String k = lower(key);
                if (k.contains("minecraft") || k.contains("lunar") || k.contains("badlion") || k.contains("fml")) {
                    String v = properties.getProperty(key, "");
                    if (v != null && !v.trim().isEmpty()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean propertiesMention189(Properties properties) {
        if (properties == null) {
            return false;
        }
        for (String key : properties.stringPropertyNames()) {
            String k = lower(key);
            // Prism properties are checked through their --version token and class path only.
            if (k.startsWith("org.prismlauncher.")) {
                continue;
            }
            if (!(k.contains("version") || k.contains("minecraft") || k.contains("lunar")
                    || k.contains("badlion") || k.contains("fml") || k.contains("game"))) {
                continue;
            }
            if (contains189(lower(properties.getProperty(key, "")))) {
                return true;
            }
        }
        return false;
    }

    private static boolean contains189(String text) {
        if (text == null) {
            return false;
        }
        int from = 0;
        while (true) {
            int index = text.indexOf("1.8.9", from);
            if (index < 0) {
                return false;
            }
            boolean leftOk = index == 0 || !Character.isDigit(text.charAt(index - 1));
            int end = index + 5;
            boolean rightOk = end >= text.length() || !Character.isDigit(text.charAt(end));
            if (leftOk && rightOk) {
                return true;
            }
            from = index + 1;
        }
    }

    private static boolean isJava8Plus(String javaVersion) {
        if (javaVersion == null) {
            return false;
        }
        String v = javaVersion.trim();
        int i = 0;
        while (i < v.length() && Character.isDigit(v.charAt(i))) {
            i++;
        }
        if (i == 0) {
            return false;
        }
        try {
            int first = Integer.parseInt(v.substring(0, i));
            if (first == 1) {
                if (i >= v.length() || v.charAt(i) != '.') {
                    return false;
                }
                int j = i + 1;
                int k = j;
                while (k < v.length() && Character.isDigit(v.charAt(k))) {
                    k++;
                }
                if (k == j) {
                    return false;
                }
                return Integer.parseInt(v.substring(j, k)) >= 8;
            }
            return first >= 8;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Redacts session tokens before command lines appear in logs or errors. */
    public static String redactCommand(String command) {
        if (command == null) {
            return "";
        }
        return command.replaceAll("(?i)(--(?:accessToken|clientToken|session|token|password)[=\\s]+)\\S+", "$1<redacted>");
    }

    /**
     * Lunar Client 1.8.9. Lunar starts its JVM with -XX:+DisableAttachMechanism, so the
     * Attach API cannot inspect it; its launcher command line is the reliable signal.
     */
    public static boolean looksLikeLunar189(String command) {
        String cmd = lower(command);
        if (cmd.isEmpty() || !contains189(cmd)) {
            return false;
        }
        return cmd.contains("moonsworth") || cmd.contains("ichor")
                || (cmd.contains("lunar") && (cmd.contains("genesis") || cmd.contains("--version")));
    }

    private static String property(Properties properties, String key) {
        if (properties == null) {
            return "";
        }
        String value = properties.getProperty(key, "");
        return value == null ? "" : value;
    }

    /** Prism's unit-separator delimited game arguments. They contain session tokens; never log them. */
    private static String prismGameArgs(Properties properties) {
        return property(properties, "org.prismlauncher.launch.gameargs").replace('\u001F', ' ');
    }

    /** Value after --version in Prism's game arguments, or "" when it is absent. */
    private static String prismGameVersion(Properties properties) {
        String raw = property(properties, "org.prismlauncher.launch.gameargs");
        if (raw.isEmpty()) {
            return "";
        }
        String[] tokens = raw.split("\u001F");
        for (int i = 0; i + 1 < tokens.length; i++) {
            if ("--version".equals(tokens[i].trim())) {
                return tokens[i + 1].trim();
            }
        }
        return "";
    }

    /** True when the game JVM was started by Prism Launcher. */
    public static boolean looksLikePrism(Properties properties, String command, String classPath,
                                         String displayName) {
        if (properties != null) {
            for (String key : properties.stringPropertyNames()) {
                String k = lower(key);
                if (k.startsWith("org.prismlauncher.")) {
                    return true;
                }
                if ("minecraft.launcher.brand".equals(k)
                        && lower(properties.getProperty(key, "")).contains("prism")) {
                    return true;
                }
            }
        }
        String all = lower(command) + "\n" + lower(classPath) + "\n" + lower(displayName);
        return all.contains("org.prismlauncher.entrypoint") || all.contains("prismlauncher");
    }

    /** Prism instance name from the game JVM properties, or "" when it is not set. */
    public static String prismInstanceName(Properties properties) {
        return property(properties, "org.prismlauncher.instance.name").trim();
    }

    /**
     * True when the game JVM was started by Legacy Launcher (llaun.ch, formerly TL Legacy).
     * Legacy Launcher marks Java 9+ launches with ll.emu, keeps its JREs and game folders
     * under .tlauncher, and uses the old-Mojang compatibility brand for 1.8.9.
     */
    public static boolean looksLikeLegacyLauncher(Properties properties, String command,
                                                  String classPath, String displayName) {
        if (properties != null) {
            if (!property(properties, "ll.emu").trim().isEmpty()) {
                return true;
            }
            String brand = lower(property(properties, "minecraft.launcher.brand")).trim();
            String launcherVersion = lower(property(properties, "minecraft.launcher.version")).trim();
            if (brand.contains("legacylauncher") || (brand.contains("legacy") && brand.contains("launcher"))) {
                return true;
            }
            if ("java-minecraft-launcher".equals(brand) && "1.6.84-j".equals(launcherVersion)) {
                return true;
            }
            String javaHome = lower(property(properties, "java.home"));
            if (javaHome.contains(".tlauncher") || javaHome.contains("mojang_jre")) {
                return true;
            }
        }
        String all = lower(command) + "\n" + lower(classPath) + "\n" + lower(displayName);
        return all.contains("legacylauncher") || all.contains(".tlauncher")
                || all.contains("mojang_jre");
    }

    /**
     * True when the JVM is the Legacy Launcher window itself, not a Minecraft game. The
     * bootstrap runs as java -jar ...\.tlauncher\bin\legacy.jar and its child launcher JVM
     * runs PropertiesLauncher with -Dloader.main=net.legacylauncher.bootstrap.Bootstrap.
     * Both accept --version and --username as launcher options, so neither is a game target.
     */
    public static boolean looksLikeLegacyLauncherWindow(String command, String displayName,
                                                        Properties properties) {
        String cmd = lower(command).trim();
        String disp = lower(displayName).trim();
        if (cmd.startsWith("net.legacylauncher.") || cmd.startsWith("ru.turikhay.tlauncher.")
                || disp.startsWith("net.legacylauncher.") || disp.startsWith("ru.turikhay.tlauncher.")) {
            return true;
        }
        String loaderMain = lower(property(properties, "loader.main")).trim();
        if (loaderMain.startsWith("net.legacylauncher.") || loaderMain.startsWith("ru.turikhay.tlauncher.")) {
            return true;
        }
        return isLauncherJarLaunch(cmd);
    }

    /** True for `java -jar <Legacy Launcher bootstrap jar>` (sun.java.command starts with the jar). */
    private static boolean isLauncherJarLaunch(String commandLower) {
        String cmd = commandLower == null ? "" : commandLower.trim();
        if (cmd.startsWith("\"")) {
            cmd = cmd.substring(1);
        }
        int end = -1;
        int from = 0;
        while (true) {
            int idx = cmd.indexOf(".jar", from);
            if (idx < 0) {
                return false;
            }
            int after = idx + 4;
            if (after < cmd.length() && cmd.charAt(after) == '"') {
                after++;
            }
            if (after == cmd.length() || Character.isWhitespace(cmd.charAt(after))) {
                end = idx + 4;
                break;
            }
            from = idx + 4;
        }
        String path = cmd.substring(0, end);
        // A class launch followed by options is not a -jar launch.
        if (path.contains(" --")) {
            return false;
        }
        String name = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
        return path.contains(".tlauncher")
                || "legacy.jar".equals(name) || "legacy_beta.jar".equals(name)
                || "tlauncher.jar".equals(name) || "legacylauncher.jar".equals(name);
    }

    /** Extra runtime hint when the injector itself is 32-bit on 64-bit Windows. */
    public static String runtimeArchNote() {
        boolean windows = lower(System.getProperty("os.name")).contains("win");
        boolean is64 = "64".equals(System.getProperty("sun.arch.data.model", ""));
        if (windows && !is64 && is64BitWindows()) {
            return "injector is 32-bit on 64-bit Windows - 64-bit Minecraft needs 64-bit Java 8; "
                    + "install 64-bit Java 8 or let Injections find Minecraft's runtime";
        }
        return null;
    }

    public static String mismatchDetail(String javaVersion, String command) {
        Compatibility compatibility = evaluate(javaVersion, command, null, null, null);
        return describeMismatch(compatibility, javaVersion, command);
    }

    public static String describeMismatch(Compatibility compatibility, String javaVersion, String command) {
        return compatibility.summary + " (java.version=" + safe(javaVersion)
                + ", sun.java.command=" + redactCommand(command) + ")";
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static String safe(String value) {
        return value == null || value.trim().isEmpty() ? "?" : value;
    }

    private static boolean isCrossVersionAttachReply(Throwable t) {
        if (t == null) {
            return false;
        }
        String msg = t.getMessage() == null ? "" : t.getMessage().trim();
        if (msg.contains("Non-numeric value found")) {
            return true;
        }
        return t.getClass().getName().endsWith("AgentLoadException") && "0".equals(msg);
    }

    public static AttachmentException classify(String context, Throwable t) {
        if (t instanceof AttachmentException) {
            return (AttachmentException) t;
        }
        String raw = context + ": " + t;
        if (t instanceof NoClassDefFoundError || t instanceof ClassNotFoundException) {
            String msg = String.valueOf(t.getMessage());
            if (msg.contains("com/sun/tools/attach") || msg.contains("com.sun.tools.attach")) {
                return new AttachmentException(ErrorCode.NO_TOOLS_JAR, raw);
            }
        }
        String name = t.getClass().getName();
        String lower = String.valueOf(t.getMessage()).toLowerCase(Locale.ROOT);
        if (name.contains("AttachNotSupportedException") || t instanceof SecurityException
                || lower.contains("permission") || lower.contains("denied") || lower.contains("not permitted")
                || lower.contains("not supported") || lower.contains("disabled") || lower.contains("well-known")
                || lower.contains("non-secure") || lower.contains("socket file") || lower.contains("attach listener")
                || lower.contains("cannot attach")) {
            return new AttachmentException(ErrorCode.ATTACH_DISABLED, raw);
        }
        return new AttachmentException(ErrorCode.AGENT_ERROR, raw);
    }

    // ------------------------------------------------------------------
    // Self-contained Attach API bootstrap
    // ------------------------------------------------------------------

    private static final String ATTACH_READY = "injections.attach.ready";
    private static final String ATTACH_NO_RELAUNCH = "injections.attach.norelaunch";
    private static final String ATTACH_ORIGIN32 = "injections.attach.origin32";
    private static String[] bootArgs = new String[0];
    private static boolean bootConsole;

    /**
     * Makes sure the Attach API can be used before the first scan. Injections.jar bundles the
     * JDK 8 Attach API classes and the native attach library, so a plain JRE 8 works without
     * tools.jar. On 32-bit Java under 64-bit Windows, or on a newer JRE that has no attach
     * module, this may start a child process with a better runtime and return false.
     */
    public static boolean bootstrap(String[] appArgs, boolean consoleFirst) {
        String[] args = appArgs == null ? new String[0] : appArgs;
        bootArgs = args;
        bootConsole = consoleFirst;
        if (Boolean.getBoolean(ATTACH_READY) || Boolean.getBoolean(ATTACH_NO_RELAUNCH)) {
            return true;
        }
        String osName = lower(System.getProperty("os.name"));
        boolean windows = osName.contains("win");
        boolean is64 = "64".equals(System.getProperty("sun.arch.data.model", ""));
        int major = javaMajor(System.getProperty("java.specification.version", ""));

        // A 32-bit JVM cannot attach to the 64-bit Minecraft runtime. Restart with a 64-bit
        // Java 8 runtime when one is installed (the Minecraft launcher ships one). The
        // original 32-bit executable is passed along so a 32-bit Minecraft can still work.
        if (windows && !is64 && is64BitWindows()) {
            String runtime = findJava8Runtime(true);
            if (runtime != null) {
                String nativeDir = extractBundledNative(true, true);
                String origin = currentJavaExecutable(true, consoleFirst);
                if (nativeDir != null && relaunch(runtime, nativeDir, consoleFirst, args, origin)) {
                    return false;
                }
            }
        }

        boolean classes = attachClassesPresent();
        boolean nativeOk = classes && attachNativeLoadable();

        if (classes && nativeOk) {
            // A newer JRE without the jdk.attach module falls back to the bundled Java 8 Attach
            // API. Prefer a Java 8 runtime when one is available, because the bundled JVM
            // listing relies on runtime internals that newer runtimes removed.
            if (windows && major >= 9 && !modulePresent("jdk.attach")) {
                String runtime = findJava8Runtime(is64);
                if (runtime != null) {
                    String nativeDir = extractBundledNative(true, is64);
                    if (nativeDir != null && relaunch(runtime, nativeDir, consoleFirst, args, null)) {
                        return false;
                    }
                }
            }
            return true;
        }

        if (classes) {
            // A Java 8 JRE has no attach.dll / libattach.so on java.library.path. Extract the
            // bundled library, add its directory to java.library.path, and restart once.
            String nativeDir = extractBundledNative(windows, is64);
            if (nativeDir != null) {
                if (windows && major >= 9 && !modulePresent("jdk.attach")) {
                    String runtime = findJava8Runtime(is64);
                    if (runtime != null && relaunch(runtime, nativeDir, consoleFirst, args, null)) {
                        return false;
                    }
                }
                String current = currentJavaExecutable(windows, consoleFirst);
                if (relaunch(current, nativeDir, consoleFirst, args, null)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * When the 64-bit restart cannot attach to a 32-bit Minecraft JVM, switch back to the
     * 32-bit runtime that started the injector. Returns true when a new process was started.
     */
    public static boolean relaunchFor32BitTarget(ProcessScanner.ScanReport report) {
        if (report == null || !report.targets.isEmpty()) {
            return false;
        }
        String origin = System.getProperty(ATTACH_ORIGIN32, "");
        if (origin == null || origin.trim().isEmpty()) {
            return false;
        }
        boolean saw32BitProcess = false;
        for (ProcessScanner.Probe probe : report.probes) {
            if (probe.error != null && lower(probe.error).contains("32-bit process")) {
                saw32BitProcess = true;
                break;
            }
        }
        if (!saw32BitProcess) {
            return false;
        }
        String nativeDir = extractBundledNative(true, false);
        if (nativeDir == null) {
            return false;
        }
        if (relaunch(origin, nativeDir, bootConsole, bootArgs, null)) {
            if (!bootConsole) {
                System.exit(0);
            }
            return true;
        }
        return false;
    }

    private static boolean attachClassesPresent() {
        try {
            Class.forName("com.sun.tools.attach.VirtualMachine");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean attachNativeLoadable() {
        try {
            System.loadLibrary("attach");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int javaMajor(String spec) {
        if (spec == null) {
            return 0;
        }
        String v = spec.trim();
        try {
            if (v.startsWith("1.")) {
                int dot = v.indexOf('.', 2);
                return Integer.parseInt(dot > 2 ? v.substring(2, dot) : v.substring(2));
            }
            int dot = v.indexOf('.');
            return Integer.parseInt(dot > 0 ? v.substring(0, dot) : v);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static boolean modulePresent(String name) {
        try {
            Class<?> finderClass = Class.forName("java.lang.module.ModuleFinder");
            Object finder = finderClass.getMethod("ofSystem").invoke(null);
            Object found = finderClass.getMethod("find", String.class).invoke(finder, name);
            return found instanceof java.util.Optional && ((java.util.Optional<?>) found).isPresent();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean is64BitWindows() {
        String wow = System.getenv("PROCESSOR_ARCHITEW6432");
        if (wow != null && !wow.trim().isEmpty()) {
            return true;
        }
        String proc = System.getenv("PROCESSOR_ARCHITECTURE");
        return proc != null && proc.toUpperCase(Locale.ROOT).contains("64");
    }

    private static String currentJavaExecutable(boolean windows, boolean consoleFirst) {
        String home = System.getProperty("java.home", "");
        if (home.trim().isEmpty()) {
            return null;
        }
        File bin = new File(home, "bin");
        if (windows) {
            String first = consoleFirst ? "java.exe" : "javaw.exe";
            String second = consoleFirst ? "javaw.exe" : "java.exe";
            File exe = new File(bin, first);
            if (!exe.isFile()) {
                exe = new File(bin, second);
            }
            return exe.isFile() ? exe.getAbsolutePath() : null;
        }
        File exe = new File(bin, "java");
        return exe.isFile() ? exe.getAbsolutePath() : null;
    }

    /**
     * Restarts Injections with the given Java executable and JVM library path. The child gets
     * the same application arguments and class path, plus a marker so it never restarts again.
     */
    private static boolean relaunch(String javaExe, String nativeDir, boolean consoleFirst, String[] appArgs,
                                    String origin32) {
        if (javaExe == null || javaExe.trim().isEmpty()) {
            return false;
        }
        try {
            File exeFile = new File(javaExe);
            String osName = lower(System.getProperty("os.name"));
            if (osName.contains("win")) {
                File sibling = consoleFirst
                        ? new File(exeFile.getParentFile(), "java.exe")
                        : new File(exeFile.getParentFile(), "javaw.exe");
                if (sibling.isFile()) {
                    exeFile = sibling;
                }
            }
            List<String> command = new ArrayList<String>();
            command.add(exeFile.getAbsolutePath());
            for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
                if (arg == null) {
                    continue;
                }
                if (arg.startsWith("-Djava.library.path=")) {
                    continue;
                }
                if (arg.startsWith("-Dinjections.attach.")) {
                    continue;
                }
                command.add(arg);
            }
            command.add("-D" + ATTACH_READY + "=true");
            if (origin32 != null && !origin32.trim().isEmpty()) {
                command.add("-D" + ATTACH_ORIGIN32 + "=" + origin32);
            }
            if (nativeDir != null && !nativeDir.trim().isEmpty()) {
                String existing = System.getProperty("java.library.path", "");
                String joined = existing == null || existing.trim().isEmpty()
                        ? nativeDir : nativeDir + File.pathSeparator + existing;
                command.add("-Djava.library.path=" + joined);
            }
            String classPath = absoluteClassPath();
            if (classPath == null) {
                return false;
            }
            command.add("-cp");
            command.add(classPath);
            command.add("ai.injections.Main");
            for (String arg : appArgs) {
                if (arg != null) {
                    command.add(arg);
                }
            }
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(new File(System.getProperty("user.dir", ".")));
            builder.inheritIO();
            Process child = builder.start();
            if (consoleFirst) {
                int code = 0;
                try {
                    code = child.waitFor();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                System.exit(code);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String absoluteClassPath() {
        String cp = System.getProperty("java.class.path", "");
        if (cp.trim().isEmpty()) {
            return null;
        }
        String userDir = System.getProperty("user.dir", ".");
        StringBuilder out = new StringBuilder();
        for (String entry : cp.split(Pattern.quote(File.pathSeparator))) {
            if (entry == null || entry.isEmpty()) {
                continue;
            }
            File file = new File(entry);
            if (!file.isAbsolute()) {
                file = new File(userDir, entry);
            }
            if (out.length() > 0) {
                out.append(File.pathSeparator);
            }
            out.append(file.getAbsolutePath());
        }
        return out.length() == 0 ? null : out.toString();
    }

    /** Extracts the bundled native attach library for this OS/arch and returns its directory. */
    private static String extractBundledNative(boolean windows, boolean is64) {
        String osName = lower(System.getProperty("os.name"));
        String key;
        String fileName;
        if (windows) {
            key = is64 ? "win-x64" : "win-x86";
            fileName = "attach.dll";
        } else if (osName.contains("linux") && is64) {
            key = "linux-x64";
            fileName = "libattach.so";
        } else {
            return null;
        }
        String base = "/ai/injections/native/" + key + "/";
        try {
            byte[] data = readResource(base + fileName);
            if (data == null) {
                return null;
            }
            // attach.dll from JDK 8 links against vcruntime140.dll, so ship that next to it.
            byte[] runtime = windows ? readResource(base + "vcruntime140.dll") : null;
            String tag = key + "-" + data.length;
            try {
                Path dir = Config.dataDirectory().resolve("native").resolve(tag);
                writeNativeFiles(dir, fileName, data, runtime);
                return dir.toAbsolutePath().toString();
            } catch (IOException dataDirFailed) {
                // Data directory not writable: use a stable temp directory, never deleteOnExit,
                // because a relaunched child process still needs the files.
                Path dir = Paths.get(System.getProperty("java.io.tmpdir", "."), "injections-native").resolve(tag);
                writeNativeFiles(dir, fileName, data, runtime);
                return dir.toAbsolutePath().toString();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] readResource(String resource) throws IOException {
        InputStream in = Attacher.class.getResourceAsStream(resource);
        if (in == null) {
            return null;
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) >= 0) {
                out.write(buffer, 0, n);
            }
            return out.size() == 0 ? null : out.toByteArray();
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void writeNativeFiles(Path dir, String fileName, byte[] data, byte[] runtime) throws IOException {
        Files.createDirectories(dir);
        writeNativeFile(dir, fileName, data);
        if (runtime != null) {
            writeNativeFile(dir, "vcruntime140.dll", runtime);
        }
    }

    private static void writeNativeFile(Path dir, String name, byte[] data) throws IOException {
        Path target = dir.resolve(name);
        if (Files.isRegularFile(target) && Files.size(target) == data.length) {
            return;
        }
        Path temp = dir.resolve(name + ".tmp");
        Files.write(temp, data);
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException replaceFailed) {
            Files.deleteIfExists(temp);
            if (!(Files.isRegularFile(target) && Files.size(target) == data.length)) {
                throw replaceFailed;
            }
        }
    }

    /**
     * Finds a Java 8 runtime of the requested architecture on Windows. The Minecraft launcher
     * runtime (jre-legacy) and common installed JRE/JDK folders are checked.
     */
    private static String findJava8Runtime(boolean want64) {
        if (!lower(System.getProperty("os.name")).contains("win")) {
            return null;
        }
        List<File> runtimes = new ArrayList<File>();
        String userHome = System.getProperty("user.home", "");
        String archDir = want64 ? "windows-x64" : "windows-x86";
        // Runtimes downloaded by the official Minecraft launcher: the new launcher keeps
        // them under Program Files (x86)\Minecraft Launcher\runtime, older launchers under
        // %APPDATA%\.minecraft\runtime and the Microsoft Store build under LocalCache.
        List<File> runtimeRoots = new ArrayList<File>();
        addRoot(runtimeRoots, envDir("ProgramFiles(x86)", "Minecraft Launcher", "runtime"));
        addRoot(runtimeRoots, envDir("ProgramFiles", "Minecraft Launcher", "runtime"));
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.trim().isEmpty()) {
            addRoot(runtimeRoots, Paths.get(appData, ".minecraft", "runtime").toFile());
        }
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.trim().isEmpty()) {
            File packages = new File(localAppData, "Packages");
            File[] pkgDirs = packages.listFiles();
            if (pkgDirs != null) {
                for (File pkg : pkgDirs) {
                    if (!pkg.isDirectory() || !lower(pkg.getName()).startsWith("microsoft.4297127d64ec6")) {
                        continue;
                    }
                    addRoot(runtimeRoots, new File(pkg, "LocalCache" + File.separator + "Local"
                            + File.separator + "runtime"));
                }
            }
        }
        for (File root : runtimeRoots) {
            addMinecraftRuntimes(runtimes, root, archDir);
        }
        // Lunar Client keeps its own Java runtime under %USERPROFILE%\.lunarclient\jre.
        if (!userHome.isEmpty()) {
            File lunar = new File(userHome, ".lunarclient");
            addNestedRuntimes(runtimes, new File(lunar, "jre"), 2);
            addNestedRuntimes(runtimes, new File(lunar, "offline" + File.separator + "jre"), 2);
        }
        // Prism Launcher keeps managed Java runtimes under <data folder>\java and stores
        // custom Java paths in prismlauncher.cfg and each instance.cfg.
        List<File> prismRoots = new ArrayList<File>();
        if (appData != null && !appData.trim().isEmpty()) {
            addRoot(prismRoots, new File(appData, "PrismLauncher"));
        }
        addRoot(prismRoots, envDir("PRISMLAUNCHER_DATA_DIR"));
        if (!userHome.isEmpty()) {
            addRoot(prismRoots, new File(userHome, "scoop" + File.separator + "persist"
                    + File.separator + "prismlauncher"));
        }
        for (File root : prismRoots) {
            addPrismRuntimes(runtimes, root);
        }
        // Legacy Launcher keeps JREs under %APPDATA%\.tlauncher\<branch>\Minecraft\jre,
        // and older builds under %APPDATA%\.tlauncher\mojang_jre.
        List<File> legacyRoots = new ArrayList<File>();
        if (appData != null && !appData.trim().isEmpty()) {
            addRoot(legacyRoots, new File(appData, ".tlauncher"));
        }
        if (localAppData != null && !localAppData.trim().isEmpty()) {
            addRoot(legacyRoots, new File(localAppData, ".tlauncher"));
        }
        if (!userHome.isEmpty()) {
            addRoot(legacyRoots, new File(userHome, ".tlauncher"));
            addRoot(legacyRoots, new File(userHome, "Library" + File.separator + "Application Support"
                    + File.separator + "tlauncher"));
        }
        for (File root : legacyRoots) {
            addLegacyLauncherRuntimes(runtimes, root);
        }
        // Java 8 JDK and JRE installs: %JAVA_HOME%, Oracle, Adoptium, Zulu, Corretto, and more.
        List<File> roots = new ArrayList<File>();
        addRoot(roots, System.getenv("ProgramFiles"));
        if (!want64) {
            addRoot(roots, System.getenv("ProgramFiles(x86)"));
        }
        if (localAppData != null && !localAppData.trim().isEmpty()) {
            addRoot(roots, new File(localAppData, "Programs").getAbsolutePath());
        }
        String javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.trim().isEmpty()) {
            addRuntimeLayout(runtimes, new File(javaHome));
        }
        if (!userHome.isEmpty()) {
            File jdks = new File(userHome, ".jdks");
            File[] dirs = jdks.listFiles();
            if (dirs != null) {
                for (File dir : dirs) {
                    if (dir.isDirectory() && isJava8Dir(dir)) {
                        addRuntimeLayout(runtimes, dir);
                    }
                }
            }
        }
        for (File root : roots) {
            addVersionedRuntimes(runtimes, new File(root, "Java"), "jre1.8", "jdk1.8");
            addVersionedRuntimes(runtimes, new File(root, "Eclipse Adoptium"), "jre-8", "jdk-8");
            addVersionedRuntimes(runtimes, new File(root, "AdoptOpenJDK"), "jre-8", "jdk-8");
            addVersionedRuntimes(runtimes, new File(root, "Zulu"), "zulu-8");
            addVersionedRuntimes(runtimes, new File(root, "Amazon Corretto"), "jdk1.8");
            addVersionedRuntimes(runtimes, new File(root, "Microsoft"), "jdk-8");
            addVersionedRuntimes(runtimes, new File(root, "BellSoft"), "LibericaJRE-8", "LibericaJDK-8");
        }
        for (File dir : runtimes) {
            File bin = new File(dir, "bin");
            File exe = new File(bin, "javaw.exe");
            if (!exe.isFile()) {
                exe = new File(bin, "java.exe");
            }
            if (exe.isFile() && isExecutableArch(exe, want64)) {
                return exe.getAbsolutePath();
            }
        }
        return null;
    }

    private static void addRoot(List<File> roots, String path) {
        if (path != null && !path.trim().isEmpty()) {
            roots.add(new File(path));
        }
    }

    private static void addRoot(List<File> roots, File dir) {
        if (dir != null) {
            roots.add(dir);
        }
    }

    private static File envDir(String envName, String... parts) {
        String base = System.getenv(envName);
        if (base == null || base.trim().isEmpty()) {
            return null;
        }
        File dir = new File(base);
        for (String part : parts) {
            dir = new File(dir, part);
        }
        return dir;
    }

    /** Collects Java 8 runtimes from a Minecraft launcher runtime root. */
    private static void addMinecraftRuntimes(List<File> runtimes, File root, String archDir) {
        File[] components = root.listFiles();
        if (components == null) {
            return;
        }
        for (File component : components) {
            if (!component.isDirectory()) {
                continue;
            }
            String name = component.getName();
            // runtime/<component>/windows-x64/<component>/bin/javaw.exe
            addRuntimeLayout(runtimes, new File(component, archDir + File.separator + name));
            // runtime/<component>/windows-x64/bin/javaw.exe and old runtime/jre-x64/bin/javaw.exe
            addRuntimeLayout(runtimes, new File(component, archDir));
            addRuntimeLayout(runtimes, component);
        }
    }

    private static void addNestedRuntimes(List<File> runtimes, File root, int depth) {
        if (root == null) {
            return;
        }
        addRuntimeLayout(runtimes, root);
        if (depth <= 0) {
            return;
        }
        File[] dirs = root.listFiles();
        if (dirs == null) {
            return;
        }
        for (File dir : dirs) {
            if (dir.isDirectory()) {
                addNestedRuntimes(runtimes, dir, depth - 1);
            }
        }
    }

    /** Collects Prism Launcher managed and configured Java 8 runtimes from one data folder. */
    private static void addPrismRuntimes(List<File> runtimes, File dataRoot) {
        if (dataRoot == null) {
            return;
        }
        addNestedRuntimes(runtimes, new File(dataRoot, "java"), 2);
        addJavaPathsFromIni(runtimes, new File(dataRoot, "prismlauncher.cfg"), dataRoot);
        File[] instances = new File(dataRoot, "instances").listFiles();
        if (instances == null) {
            return;
        }
        for (File instance : instances) {
            if (instance.isDirectory()) {
                addJavaPathsFromIni(runtimes, new File(instance, "instance.cfg"), dataRoot);
            }
        }
    }

    /**
     * Collects Legacy Launcher Java 8 runtimes from one .tlauncher data folder. Supports
     * installed branches (<branch>/Minecraft/jre), older mojang_jre layouts, and the
     * configured minecraft.jre.dir / minecraft.jre.custom.path values.
     */
    private static void addLegacyLauncherRuntimes(List<File> runtimes, File tlauncherRoot) {
        if (tlauncherRoot == null) {
            return;
        }
        addNestedRuntimes(runtimes, new File(tlauncherRoot, "mojang_jre"), 3);
        File[] children = tlauncherRoot.listFiles();
        if (children != null) {
            for (File child : children) {
                if (!child.isDirectory()) {
                    continue;
                }
                File minecraft = new File(child, "Minecraft");
                if (minecraft.isDirectory()) {
                    addNestedRuntimes(runtimes, new File(minecraft, "jre"), 3);
                    addLegacyLauncherProperties(runtimes, new File(minecraft, "tl.properties"), minecraft);
                }
            }
        }
        addLegacyLauncherProperties(runtimes, new File(tlauncherRoot, "legacy.properties"), tlauncherRoot);
        addLegacyLauncherProperties(runtimes, new File(tlauncherRoot, "tl.properties"), tlauncherRoot);
    }

    /** Reads Legacy Launcher Java locations from its properties file. */
    private static void addLegacyLauncherProperties(List<File> runtimes, File file, File baseDir) {
        if (file == null || !file.isFile()) {
            return;
        }
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (Throwable ignored) {
            // Config parsing is best-effort; the standard locations are still checked.
            return;
        }
        String jreDir = properties.getProperty("minecraft.jre.dir", "").trim();
        if (!jreDir.isEmpty()) {
            addNestedRuntimes(runtimes, resolveLauncherPath(jreDir, baseDir), 3);
        }
        String custom = properties.getProperty("minecraft.jre.custom.path", "").trim();
        if (!custom.isEmpty()) {
            File exe = resolveLauncherPath(custom, baseDir);
            File bin = exe.getParentFile();
            addRuntimeLayout(runtimes, bin == null ? null : bin.getParentFile());
        }
    }

    private static File resolveLauncherPath(String value, File baseDir) {
        String path = value == null ? "" : value.trim();
        if (path.length() >= 2 && path.startsWith("\"") && path.endsWith("\"")) {
            path = path.substring(1, path.length() - 1).trim();
        }
        File file = new File(path);
        if (!file.isAbsolute() && baseDir != null) {
            file = new File(baseDir, path);
        }
        return file.toPath().normalize().toFile();
    }

    /** Reads JavaPath and JavaDir entries from a Prism INI file (QSettings format). */
    private static void addJavaPathsFromIni(List<File> runtimes, File ini, File dataRoot) {
        if (ini == null || !ini.isFile()) {
            return;
        }
        try {
            for (String line : Files.readAllLines(ini.toPath(), StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = line.substring(0, eq).trim();
                String value = unescapeIniValue(line.substring(eq + 1));
                if (value.isEmpty()) {
                    continue;
                }
                if ("JavaPath".equals(key)) {
                    File exe = new File(value);
                    if (!exe.isAbsolute()) {
                        exe = new File(dataRoot, value);
                    }
                    File bin = exe.getParentFile();
                    File home = bin == null ? null : bin.getParentFile();
                    addRuntimeLayout(runtimes, home);
                } else if ("JavaDir".equals(key)) {
                    File dir = new File(value);
                    if (!dir.isAbsolute()) {
                        dir = new File(dataRoot, value);
                    }
                    addNestedRuntimes(runtimes, dir, 2);
                }
            }
        } catch (Throwable ignored) {
            // Config parsing is best-effort; the standard locations are still checked.
        }
    }

    private static String unescapeIniValue(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length()) {
                char next = value.charAt(i + 1);
                if (next == '\\' || next == '"') {
                    out.append(next);
                    i++;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString().trim();
    }

    private static void addVersionedRuntimes(List<File> runtimes, File parent, String... prefixes) {
        File[] dirs = parent.listFiles();
        if (dirs == null) {
            return;
        }
        for (File dir : dirs) {
            if (!dir.isDirectory()) {
                continue;
            }
            String name = lower(dir.getName());
            for (String prefix : prefixes) {
                if (name.startsWith(lower(prefix))) {
                    addRuntimeLayout(runtimes, dir);
                    break;
                }
            }
        }
    }

    private static void addRuntimeLayout(List<File> runtimes, File dir) {
        if (dir != null && new File(dir, "bin").isDirectory() && isJava8Dir(dir)) {
            runtimes.add(dir);
        }
    }

    private static boolean isJava8Dir(File dir) {
        try {
            File release = new File(dir, "release");
            if (!release.isFile()) {
                release = new File(dir.getParentFile(), "release");
            }
            if (release.isFile()) {
                String text = new String(Files.readAllBytes(release.toPath()), StandardCharsets.UTF_8);
                String[] lines = text.split("\\r?\\n");
                for (String line : lines) {
                    if (line.startsWith("JAVA_VERSION=")) {
                        String version = line.substring("JAVA_VERSION=".length()).replace("\"", "").trim();
                        return version.startsWith("1.8");
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fall back to the directory name.
        }
        String name = lower(dir.getName());
        return name.contains("1.8") || name.contains("jre-legacy") || name.contains("jre-8")
                || name.contains("jdk-8") || name.contains("zulu-8") || name.contains("java-8")
                || name.contains("corretto-1.8") || name.contains("liberica");
    }

    /** Checks the PE machine field so a 64-bit target never gets a 32-bit Java and vice versa. */
    private static boolean isExecutableArch(File exe, boolean want64) {
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(exe, "r");
            byte[] dos = new byte[64];
            if (raf.read(dos) != dos.length || dos[0] != 'M' || dos[1] != 'Z') {
                return false;
            }
            int peOffset = (dos[0x3C] & 0xFF) | ((dos[0x3D] & 0xFF) << 8)
                    | ((dos[0x3E] & 0xFF) << 16) | ((dos[0x3F] & 0xFF) << 24);
            if (peOffset < 64 || peOffset > 4 * 1024 * 1024) {
                return false;
            }
            raf.seek(peOffset);
            byte[] pe = new byte[6];
            if (raf.read(pe) != pe.length || pe[0] != 'P' || pe[1] != 'E' || pe[2] != 0 || pe[3] != 0) {
                return false;
            }
            int machine = (pe[4] & 0xFF) | ((pe[5] & 0xFF) << 8);
            return machine == (want64 ? 0x8664 : 0x014C);
        } catch (Throwable t) {
            return false;
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Lunar Client support: Lunar starts with -XX:+DisableAttachMechanism, so
    // live attach is blocked. Injections adds its agent JAR to Lunar's own
    // JVM arguments and loads with the next Lunar start (premain).
    // ------------------------------------------------------------------

    private static final String LUNAR_AGENT_NAME = "injections-agent.jar";
    private static final Pattern SETTINGS_OBJECT = Pattern.compile("\"settings\"\\s*:\\s*\\{");
    private static final Pattern JVM_ARGS_VALUE = Pattern.compile("\"jvmArgs\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern ADVANCED_MODE = Pattern.compile("\"advancedMode\"\\s*:\\s*(true|false)");
    private static final String LUNAR_HELPER_VBS =
            "Option Explicit\r\n"
            + "On Error Resume Next\r\n"
            + "Dim shell, mode, value\r\n"
            + "Set shell = CreateObject(\"WScript.Shell\")\r\n"
            + "If WScript.Arguments.Count < 2 Then WScript.Quit 1\r\n"
            + "mode = WScript.Arguments(0)\r\n"
            + "value = WScript.Arguments(1)\r\n"
            + "If mode = \"list\" Then\r\n"
            + "  shell.Run \"cmd.exe /c tasklist.exe /FO CSV /NH > \" & Chr(34) & value & Chr(34) & \" 2>&1\", 0, True\r\n"
            + "ElseIf mode = \"kill\" Then\r\n"
            + "  shell.Run \"taskkill.exe /F /T /PID \" & value, 0, True\r\n"
            + "End If\r\n";

    /** Lunar Client's launcher settings file, or the default path when it does not exist yet. */
    public static Path lunarSettingsFile() {
        File primary = new File(System.getProperty("user.home", "."),
                ".lunarclient" + File.separator + "settings" + File.separator + "launcher.json");
        if (primary.isFile()) {
            return primary.toPath();
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.trim().isEmpty()) {
            File fallback = new File(appData, ".lunarclient" + File.separator + "settings"
                    + File.separator + "launcher.json");
            if (fallback.isFile()) {
                return fallback.toPath();
            }
        }
        return primary.toPath();
    }

    /** Copies the embedded agent JAR to a stable path for Lunar's -javaagent argument. */
    public static Path ensureStableAgent() throws IOException {
        byte[] jar = TempPayload.agentBytes();
        IOException last = null;
        for (Path dir : stableAgentDirectories()) {
            try {
                Files.createDirectories(dir);
                Path target = dir.resolve(LUNAR_AGENT_NAME);
                if (Files.isRegularFile(target) && Files.size(target) == jar.length
                        && java.util.Arrays.equals(Files.readAllBytes(target), jar)) {
                    return target.toAbsolutePath();
                }
                Path temp = dir.resolve(LUNAR_AGENT_NAME + ".tmp");
                Files.write(temp, jar);
                try {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicFailed) {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return target.toAbsolutePath();
            } catch (IOException e) {
                last = e;
            }
        }
        throw last != null ? last : new IOException("no writable directory for " + LUNAR_AGENT_NAME);
    }

    private static List<Path> stableAgentDirectories() {
        List<Path> candidates = new ArrayList<Path>();
        candidates.add(Config.dataDirectory());
        String pub = System.getenv("PUBLIC");
        if (pub == null || pub.trim().isEmpty()) {
            String drive = System.getenv("SystemDrive");
            pub = (drive == null || drive.trim().isEmpty() ? "C:" : drive)
                    + File.separator + "Users" + File.separator + "Public";
        }
        candidates.add(Paths.get(pub, "Injections"));
        candidates.add(Paths.get(System.getProperty("java.io.tmpdir", "."), "Injections"));
        List<Path> preferred = new ArrayList<Path>();
        List<Path> rest = new ArrayList<Path>();
        for (Path candidate : candidates) {
            Path absolute = candidate.toAbsolutePath().normalize();
            // Lunar splits its JVM arguments on spaces, so prefer a path without spaces.
            if (absolute.toString().indexOf(' ') < 0) {
                if (!preferred.contains(absolute)) {
                    preferred.add(absolute);
                }
            } else if (!rest.contains(absolute)) {
                rest.add(absolute);
            }
        }
        preferred.addAll(rest);
        return preferred;
    }

    /**
     * Adds -javaagent:<agentJar> to Lunar's JVM arguments and turns advanced mode on so
     * Lunar keeps them. Keeps every other argument and any other agent. Returns true when
     * launcher.json changed.
     */
    static boolean armLunarSettings(Path settings, Path agentJar) throws IOException {
        String text = new String(Files.readAllBytes(settings), StandardCharsets.UTF_8);
        String updated = text;
        String agentArg = "-javaagent:" + agentJar.toAbsolutePath().normalize();
        Integer[] span = settingsSpan(updated);
        if (span == null) {
            throw new IOException("unsupported launcher.json layout (no \"settings\" object)");
        }
        String region = updated.substring(span[0], span[1] + 1);
        Matcher args = JVM_ARGS_VALUE.matcher(region);
        if (args.find()) {
            String current = unescapeJson(args.group(1));
            List<String> existing = new ArrayList<String>();
            for (String token : current.trim().split("\\s+")) {
                if (!token.isEmpty()) {
                    existing.add(token);
                }
            }
            List<String> wanted = new ArrayList<String>();
            wanted.add(agentArg);
            for (String token : existing) {
                if (!isInjectionsAgentArg(token)) {
                    wanted.add(token);
                }
            }
            if (!joinArgs(wanted).equals(joinArgs(existing))) {
                String replacement = "\"jvmArgs\": \"" + escapeJson(joinArgs(wanted)) + "\"";
                int start = span[0] + args.start();
                int end = span[0] + args.end();
                updated = updated.substring(0, start) + replacement + updated.substring(end);
            }
        } else {
            String insert = "\"jvmArgs\": \"" + escapeJson(agentArg) + "\",";
            updated = updated.substring(0, span[0] + 1) + System.lineSeparator() + "    " + insert
                    + updated.substring(span[0] + 1);
        }
        span = settingsSpan(updated);
        if (span == null) {
            throw new IOException("unsupported launcher.json layout (no \"settings\" object)");
        }
        String region2 = updated.substring(span[0], span[1] + 1);
        Matcher advanced = ADVANCED_MODE.matcher(region2);
        if (advanced.find()) {
            if (!"true".equals(advanced.group(1))) {
                int start = span[0] + advanced.start(1);
                int end = span[0] + advanced.end(1);
                updated = updated.substring(0, start) + "true" + updated.substring(end);
            }
        } else {
            String insert = "\"advancedMode\": true,";
            updated = updated.substring(0, span[0] + 1) + System.lineSeparator() + "    " + insert
                    + updated.substring(span[0] + 1);
        }
        if (updated.equals(text)) {
            return false;
        }
        Path absolute = settings.toAbsolutePath();
        Path dir = absolute.getParent();
        if (dir != null) {
            Files.createDirectories(dir);
            Path backup = dir.resolve(absolute.getFileName().toString() + ".injections.bak");
            if (!Files.isRegularFile(backup)) {
                Files.copy(settings, backup, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Path temp = Files.createTempFile(dir, absolute.getFileName().toString() + ".", ".tmp");
        try {
            Files.write(temp, updated.getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        return true;
    }

    private static boolean isInjectionsAgentArg(String token) {
        String value = lower(token);
        return value.startsWith("-javaagent:") && value.contains(LUNAR_AGENT_NAME);
    }

    private static Integer[] settingsSpan(String text) {
        Matcher matcher = SETTINGS_OBJECT.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        int open = matcher.end() - 1;
        int close = matchingBrace(text, open);
        return close < 0 ? null : new Integer[]{Integer.valueOf(open), Integer.valueOf(close)};
    }

    private static int matchingBrace(String text, int open) {
        int depth = 0;
        boolean inString = false;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String unescapeJson(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length()) {
                char next = value.charAt(++i);
                if (next == 'u' && i + 4 < value.length()) {
                    try {
                        out.append((char) Integer.parseInt(value.substring(i + 1, i + 5), 16));
                        i += 4;
                    } catch (NumberFormatException e) {
                        out.append(next);
                    }
                } else {
                    out.append(next);
                }
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String joinArgs(List<String> args) {
        StringBuilder out = new StringBuilder();
        for (String arg : args) {
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(arg);
        }
        return out.toString();
    }

    /**
     * Stops the Lunar Client game and its launcher so Lunar cannot overwrite launcher.json
     * when it exits. Uses a hidden wscript host, so no console window can appear.
     */
    public static List<String> stopLunarProcesses(String gamePid) throws IOException {
        List<String> stopped = new ArrayList<String>();
        if (!lower(System.getProperty("os.name")).contains("win")) {
            return stopped;
        }
        String self = selfPid();
        long deadline = System.currentTimeMillis() + 20000L;
        Path dir = null;
        try {
            dir = Files.createTempDirectory("injections-lunar");
            Path vbs = dir.resolve("hidden.vbs");
            Files.write(vbs, LUNAR_HELPER_VBS.getBytes(StandardCharsets.US_ASCII));
            while (System.currentTimeMillis() < deadline) {
                List<String[]> processes = listProcesses(vbs, dir);
                List<String> targets = new ArrayList<String>();
                for (String[] proc : processes) {
                    String name = lower(proc[0]);
                    String pid = proc[1];
                    if (pid.equals(self)) {
                        continue;
                    }
                    if (pid.equals(gamePid) || name.contains("lunar")) {
                        if (!targets.contains(pid)) {
                            targets.add(pid);
                        }
                    }
                }
                if (targets.isEmpty()) {
                    return stopped;
                }
                for (String pid : targets) {
                    runHiddenTaskKill(vbs, pid);
                    if (!stopped.contains(pid)) {
                        stopped.add(pid);
                    }
                }
                Thread.sleep(400L);
            }
            throw new IOException("could not stop Lunar Client - close it and try again");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while stopping Lunar Client");
        } finally {
            deleteDirQuietly(dir);
        }
    }

    private static List<String[]> listProcesses(Path vbs, Path dir) throws IOException, InterruptedException {
        List<String[]> result = new ArrayList<String[]>();
        Path out = dir.resolve("tasklist.txt");
        Files.deleteIfExists(out);
        runWscript(vbs, "list", out.toAbsolutePath().toString());
        if (!Files.isRegularFile(out)) {
            throw new IOException("could not list Windows processes for Lunar Client");
        }
        for (String line : Files.readAllLines(out, StandardCharsets.US_ASCII)) {
            String[] parsed = parseTaskListLine(line);
            if (parsed != null) {
                result.add(parsed);
            }
        }
        return result;
    }

    private static void runHiddenTaskKill(Path vbs, String pid) throws IOException, InterruptedException {
        runWscript(vbs, "kill", pid);
    }

    private static void runWscript(Path vbs, String mode, String value) throws IOException, InterruptedException {
        List<String> command = new ArrayList<String>();
        command.add("wscript.exe");
        command.add("//B");
        command.add("//Nologo");
        command.add("//E:vbscript");
        command.add(vbs.toAbsolutePath().toString());
        command.add(mode);
        command.add(value);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            process.getOutputStream().close();
            if (!process.waitFor(8, TimeUnit.SECONDS)) {
                process.destroy();
            }
        } finally {
            process.destroy();
        }
    }

    private static String[] parseTaskListLine(String line) {
        if (line == null || !line.startsWith("\"")) {
            return null;
        }
        int nameEnd = line.indexOf('"', 1);
        if (nameEnd < 0) {
            return null;
        }
        String name = line.substring(1, nameEnd);
        int pidStart = line.indexOf('"', nameEnd + 1);
        if (pidStart < 0) {
            return null;
        }
        int pidEnd = line.indexOf('"', pidStart + 1);
        if (pidEnd < 0) {
            return null;
        }
        String pid = line.substring(pidStart + 1, pidEnd);
        if (!pid.matches("[0-9]+")) {
            return null;
        }
        return new String[]{name, pid};
    }

    private static String selfPid() {
        try {
            String name = ManagementFactory.getRuntimeMXBean().getName();
            int at = name.indexOf('@');
            return at > 0 ? name.substring(0, at) : name;
        } catch (Throwable t) {
            return "";
        }
    }

    private static void deleteDirQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        File[] files = dir.toFile().listFiles();
        if (files != null) {
            for (File file : files) {
                try {
                    Files.deleteIfExists(file.toPath());
                } catch (IOException ignored) {
                }
            }
        }
        try {
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
        }
    }

    /**
     * Service-provider bridge for the bundled JDK 8 Attach API. On Windows it lists processes
     * and attaches directly through attach.dll, skipping the jvmstat pre-check (which needs
     * sun.misc.Perf on newer runtimes). On Linux it delegates to the bundled Linux provider.
     */
    public static final class PlatformProvider extends AttachProvider {
        private final AttachProvider delegate;
        private final boolean windows;
        private final String platform;

        public PlatformProvider() {
            String os = System.getProperty("os.name", "");
            String name = lower(os);
            this.platform = os;
            this.windows = name.contains("win");
            String impl;
            if (windows) {
                impl = "sun.tools.attach.WindowsAttachProvider";
            } else if (name.contains("linux")) {
                impl = "sun.tools.attach.LinuxAttachProvider";
            } else {
                impl = null;
            }
            AttachProvider chosen = null;
            if (impl != null) {
                try {
                    chosen = (AttachProvider) Class.forName(impl).newInstance();
                } catch (Throwable ignored) {
                    chosen = null;
                }
            }
            this.delegate = chosen;
        }

        public String name() {
            return delegate == null ? "injections" : delegate.name();
        }

        public String type() {
            return delegate == null ? "none" : delegate.type();
        }

        public VirtualMachine attachVirtualMachine(String id) throws AttachNotSupportedException, IOException {
            if (delegate == null) {
                throw new AttachNotSupportedException("Attach API is not available on " + platform);
            }
            String vmClass = windows
                    ? "sun.tools.attach.WindowsVirtualMachine" : "sun.tools.attach.LinuxVirtualMachine";
            try {
                Class<?> cls = Class.forName(vmClass);
                Constructor<?> ctor = cls.getDeclaredConstructor(AttachProvider.class, String.class);
                ctor.setAccessible(true);
                return (VirtualMachine) ctor.newInstance(delegate, id);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                if (cause instanceof AttachNotSupportedException) {
                    throw (AttachNotSupportedException) cause;
                }
                if (cause instanceof IOException) {
                    throw (IOException) cause;
                }
                throw new AttachNotSupportedException("attach to " + id + " failed: " + cause);
            } catch (Throwable t) {
                throw new AttachNotSupportedException("cannot attach on " + platform + ": " + t);
            }
        }

        public List<VirtualMachineDescriptor> listVirtualMachines() {
            if (delegate == null) {
                return Collections.emptyList();
            }
            if (windows) {
                // Combine the jvmstat list with the attach.dll process scan. jvmstat can miss
                // JVMs with a custom temp directory or disabled perf memory, and on Java 8 its
                // list can contain only the injector itself. Newer JREs fail in jvmstat, and
                // the attach.dll scan still works there.
                List<VirtualMachineDescriptor> result = new ArrayList<VirtualMachineDescriptor>();
                Set<String> seen = new HashSet<String>();
                try {
                    List<VirtualMachineDescriptor> listed = delegate.listVirtualMachines();
                    if (listed != null) {
                        for (VirtualMachineDescriptor descriptor : listed) {
                            if (descriptor != null && seen.add(descriptor.id())) {
                                result.add(descriptor);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    // Keep going with the native process list.
                }
                try {
                    Method list = delegate.getClass().getDeclaredMethod("listJavaProcesses");
                    list.setAccessible(true);
                    Object value = list.invoke(delegate);
                    if (value instanceof List) {
                        for (Object item : (List<?>) value) {
                            if (item instanceof VirtualMachineDescriptor) {
                                VirtualMachineDescriptor descriptor = (VirtualMachineDescriptor) item;
                                if (seen.add(descriptor.id())) {
                                    result.add(descriptor);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    // Keep whatever jvmstat returned.
                }
                return result;
            }
            try {
                return delegate.listVirtualMachines();
            } catch (Throwable t) {
                // Newer runtimes removed sun.misc internals used by jvmstat; list hsperfdata files.
                return listLinuxPerfdata();
            }
        }

        private List<VirtualMachineDescriptor> listLinuxPerfdata() {
            List<VirtualMachineDescriptor> result = new ArrayList<VirtualMachineDescriptor>();
            Set<String> seen = new HashSet<String>();
            String user = System.getProperty("user.name", "");
            List<File> dirs = new ArrayList<File>();
            String tmp = System.getProperty("java.io.tmpdir");
            if (tmp != null && !tmp.trim().isEmpty()) {
                dirs.add(new File(tmp, "hsperfdata_" + user));
            }
            String envTmp = System.getenv("TMPDIR");
            if (envTmp != null && !envTmp.trim().isEmpty()) {
                dirs.add(new File(envTmp, "hsperfdata_" + user));
            }
            dirs.add(new File("/tmp", "hsperfdata_" + user));
            for (File dir : dirs) {
                File[] files = dir.listFiles();
                if (files == null) {
                    continue;
                }
                for (File file : files) {
                    String name = file.getName();
                    if (!file.isFile() || !name.matches("[0-9]+") || !seen.add(name)) {
                        continue;
                    }
                    result.add(new VirtualMachineDescriptor(this, name, name));
                }
            }
            return result;
        }
    }

    /** Polls the marker every intervalMs for timeoutMs, reporting button percentages 50..89. */
    public static AgentReport waitForMarker(Path marker, long timeoutMs, long intervalMs, IntConsumer progress)
            throws AttachmentException {
        long start = System.nanoTime();
        long deadline = start + timeoutMs * 1_000_000L;
        int lastPct = -1;
        while (true) {
            if (Files.isRegularFile(marker)) {
                try {
                    AgentReport report = readMarker(marker);
                    if (!report.status().isEmpty()) {
                        if (progress != null) {
                            progress.accept(90);
                        }
                        return report;
                    }
                } catch (IOException ignored) {
                    // Agent may still be finishing the atomic move; poll again.
                }
            }
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            if (System.nanoTime() >= deadline) {
                throw new AttachmentException(ErrorCode.TIMEOUT,
                        "marker file was not written within " + timeoutMs + " ms: " + marker.toAbsolutePath());
            }
            int pct = 50 + (int) Math.min(39L, elapsedMs * 39L / Math.max(1L, timeoutMs));
            if (pct != lastPct && progress != null) {
                lastPct = pct;
                progress.accept(pct);
            }
            try {
                Thread.sleep(intervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AttachmentException(ErrorCode.TIMEOUT,
                        "interrupted while polling marker " + marker.toAbsolutePath() + ": " + e);
            }
        }
    }

    public static AgentReport readMarker(Path marker) throws IOException {
        byte[] bytes = Files.readAllBytes(marker);
        String text = new String(bytes, StandardCharsets.UTF_8);
        AgentReport report = new AgentReport();
        String[] lines = text.split("\\r?\\n");
        for (String line : lines) {
            int eq = line.indexOf('=');
            if (eq > 0) {
                report.add(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        }
        return report;
    }
}
