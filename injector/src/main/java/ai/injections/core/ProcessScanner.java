package ai.injections.core;

import com.sun.tools.attach.VirtualMachineDescriptor;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Finds running Minecraft 1.8.9 JVMs. Every visible Java process is inspected through the
 * Attach API; the display name from VirtualMachine.list() is only a hint, because launchers,
 * wrappers and Forge often use a different main class.
 */
public final class ProcessScanner {
    private static final long CACHE_MS = 2000L;
    private static final int MAX_FALLBACK_ATTACHES = 8;
    private static final long WINDOWS_PROBE_TIMEOUT_MS = 7000L;

    interface JvmLister {
        List<VirtualMachineDescriptor> list() throws Attacher.AttachmentException;
    }

    interface OsProbe {
        List<OsProcess> run();
    }

    public static final class Target {
        public final String pid;
        public final String displayName;
        public final String javaVersion;
        public final String command;
        public final String classPath;
        public final int score;
        /** Lunar Client 1.8.9: live attach is disabled, so Injections loads at the next launch. */
        public final boolean lunar;
        /** Prism Launcher 1.8.9: live attach works; the picker and console name the launcher. */
        public final boolean prism;
        /** Legacy Launcher 1.8.9: live attach works; the picker and console name the launcher. */
        public final boolean legacy;
        /** Prism instance name when the game runs through Prism Launcher, else "". */
        public final String instance;

        public Target(String pid, String displayName, String javaVersion, String command) {
            this(pid, displayName, javaVersion, command, "", false, false, "", false);
        }

        public Target(String pid, String displayName, String javaVersion, String command, String classPath) {
            this(pid, displayName, javaVersion, command, classPath, false, false, "", false);
        }

        public Target(String pid, String displayName, String javaVersion, String command, String classPath,
                      boolean lunar) {
            this(pid, displayName, javaVersion, command, classPath, lunar, false, "", false);
        }

        public Target(String pid, String displayName, String javaVersion, String command, String classPath,
                      boolean lunar, boolean prism, String instance) {
            this(pid, displayName, javaVersion, command, classPath, lunar, prism, instance, false);
        }

        public Target(String pid, String displayName, String javaVersion, String command, String classPath,
                      boolean lunar, boolean prism, String instance, boolean legacy) {
            this.pid = pid;
            this.displayName = displayName == null ? "" : displayName;
            this.javaVersion = javaVersion == null ? "" : javaVersion;
            this.command = command == null ? "" : command;
            this.classPath = classPath == null ? "" : classPath;
            this.lunar = lunar;
            this.prism = prism;
            this.legacy = legacy && !lunar && !prism;
            this.instance = instance == null ? "" : instance;
            this.score = scoreLaunch(command, classPath, displayName);
        }

        public String label() {
            if (lunar) {
                return "Lunar Client 1.8.9  |  PID " + pid;
            }
            if (prism) {
                return "Prism Launcher 1.8.9  |  PID " + pid;
            }
            if (legacy) {
                return "Legacy Launcher 1.8.9  |  PID " + pid;
            }
            return "Minecraft 1.8.9  |  PID " + pid;
        }

        /** Used by the target picker's default cell renderer. */
        @Override
        public String toString() {
            return label();
        }

        public String detail() {
            StringBuilder sb = new StringBuilder();
            sb.append("java ").append(blank(javaVersion) ? "?" : javaVersion);
            if (lunar) {
                sb.append(" | Lunar Client (loads Injections from its JVM arguments)");
                return sb.toString();
            }
            if (prism) {
                sb.append(" | Prism Launcher");
                if (!blank(instance)) {
                    sb.append(" (instance ").append(instance).append(")");
                }
                return sb.toString();
            }
            if (legacy) {
                sb.append(" | Legacy Launcher");
                return sb.toString();
            }
            String launch = launchLabel(command, classPath, displayName);
            if (!launch.isEmpty()) {
                sb.append(" | ").append(launch);
            }
            return sb.toString();
        }
    }

    public static final class Probe {
        public final String pid;
        public final String displayName;
        public final String javaVersion;
        public final String command;
        public final String classPath;
        public final String source;
        public final boolean compatible;
        public final String summary;
        public final String error;
        public final Target target;

        Probe(String pid, String displayName, String javaVersion, String command, String classPath,
              String source, boolean compatible, String summary, String error, Target target) {
            this.pid = pid;
            this.displayName = displayName == null ? "" : displayName;
            this.javaVersion = javaVersion == null ? "" : javaVersion;
            this.command = command == null ? "" : command;
            this.classPath = classPath == null ? "" : classPath;
            this.source = source;
            this.compatible = compatible;
            this.summary = summary;
            this.error = error;
            this.target = target;
        }

        public String diagnostic() {
            StringBuilder sb = new StringBuilder();
            sb.append("pid ").append(pid).append(" [").append(source).append("] ");
            if (error != null) {
                sb.append("attach failed: ").append(error);
            } else {
                sb.append("java ").append(blank(javaVersion) ? "?" : javaVersion).append(" | ").append(summary);
                String cmd = shortCommand(command);
                if (!cmd.isEmpty()) {
                    sb.append(" | ").append(cmd);
                }
            }
            return sb.toString();
        }
    }

    public static final class ScanReport {
        public final List<Target> targets;
        public final List<Probe> probes;
        public final boolean usedWindowsFallback;
        public final int listedJvms;

        ScanReport(List<Target> targets, List<Probe> probes, boolean usedWindowsFallback, int listedJvms) {
            this.targets = Collections.unmodifiableList(new ArrayList<Target>(targets));
            this.probes = Collections.unmodifiableList(new ArrayList<Probe>(probes));
            this.usedWindowsFallback = usedWindowsFallback;
            this.listedJvms = listedJvms;
        }

        public boolean hasAttachFailures() {
            for (Probe probe : probes) {
                if (probe.error != null) {
                    return true;
                }
            }
            return false;
        }
    }

    static final class OsProcess {
        final String pid;
        final String commandLine;

        OsProcess(String pid, String commandLine) {
            this.pid = pid;
            this.commandLine = commandLine;
        }
    }

    private final boolean windows;
    private final JvmLister jvmLister;
    private final OsProbe osProbe;
    private ScanReport cachedReport;
    private long cacheTime;
    private List<Target> osFallbackTargets = Collections.emptyList();

    public ProcessScanner() {
        this(isWindows(), new JvmLister() {
            public List<VirtualMachineDescriptor> list() throws Attacher.AttachmentException {
                return Attacher.listVirtualMachines();
            }
        }, new OsProbe() {
            public List<OsProcess> run() {
                return runHiddenWindowsProbe();
            }
        });
    }

    ProcessScanner(boolean windows, JvmLister jvmLister, OsProbe osProbe) {
        this.windows = windows;
        this.jvmLister = jvmLister;
        this.osProbe = osProbe;
    }

    public synchronized void invalidate() {
        cachedReport = null;
        cacheTime = 0L;
        osFallbackTargets = Collections.emptyList();
    }

    public List<Target> scan(boolean force) throws Attacher.AttachmentException {
        return scan(force, force);
    }

    public List<Target> scan(boolean force, boolean allowOsProbe) throws Attacher.AttachmentException {
        return new ArrayList<Target>(scanDetailed(force, allowOsProbe).targets);
    }

    public synchronized ScanReport scanDetailed(boolean force) throws Attacher.AttachmentException {
        return scanDetailed(force, force);
    }

    /**
     * @param force        bypass the 2 second scan cache
     * @param allowOsProbe true only for the first scan and manual refresh; periodic scans stay on
     *                     the Attach API and re-verify previously found OS-probe targets directly
     */
    public synchronized ScanReport scanDetailed(boolean force, boolean allowOsProbe) throws Attacher.AttachmentException {
        long now = System.currentTimeMillis();
        if (!force && cachedReport != null && now - cacheTime < CACHE_MS) {
            return cachedReport;
        }
        Attacher.requireToolsJar();
        String selfPid = selfPid();
        List<Probe> probes = new ArrayList<Probe>();
        Map<String, Probe> seen = new LinkedHashMap<String, Probe>();
        List<Target> targets = new ArrayList<Target>();
        Set<String> listedPids = new HashSet<String>();
        Attacher.AttachmentException listFailure = null;
        int listed = 0;

        try {
            List<VirtualMachineDescriptor> descriptors = jvmLister.list();
            listed = descriptors.size();
            for (VirtualMachineDescriptor descriptor : descriptors) {
                String pid = descriptor.id();
                if (blank(pid) || pid.equals(selfPid) || seen.containsKey(pid)) {
                    continue;
                }
                listedPids.add(pid);
                Probe probe = inspect(pid, descriptor.displayName(), "jvm list");
                probes.add(probe);
                seen.put(pid, probe);
                if (probe.compatible && probe.target != null) {
                    targets.add(probe.target);
                }
            }
        } catch (Attacher.AttachmentException e) {
            listFailure = e;
        } catch (Throwable t) {
            listFailure = Attacher.classify("list JVMs", t);
        }

        boolean usedWindowsFallback = false;
        if (allowOsProbe) {
            osFallbackTargets = Collections.emptyList();
            if (targets.isEmpty() && windows) {
                usedWindowsFallback = true;
                List<OsProcess> osProcesses;
                try {
                    osProcesses = osProbe.run();
                } catch (Throwable t) {
                    osProcesses = Collections.emptyList();
                }
                if (osProcesses == null) {
                    osProcesses = Collections.emptyList();
                }
                List<Target> fallbackFound = new ArrayList<Target>();
                int attempts = 0;
                for (OsProcess os : osProcesses) {
                    if (blank(os.pid) || os.pid.equals(selfPid)) {
                        continue;
                    }
                    if (Attacher.looksLikeLunar189(os.commandLine)) {
                        // Lunar disables the Attach API, so its command line is the target signal.
                        Target lunarTarget = new Target(os.pid, "Lunar Client", "", os.commandLine, "", true);
                        Probe lunarProbe = new Probe(os.pid, "Lunar Client", "", os.commandLine, "", "process list",
                                true, "Lunar Client 1.8.9 (live attach disabled by Lunar)", null, lunarTarget);
                        Probe previous = seen.get(os.pid);
                        if (previous == null) {
                            probes.add(lunarProbe);
                        } else {
                            replaceProbe(probes, previous, lunarProbe);
                        }
                        seen.put(os.pid, lunarProbe);
                        targets.add(lunarTarget);
                        fallbackFound.add(lunarTarget);
                        continue;
                    }
                    if (seen.containsKey(os.pid)) {
                        continue;
                    }
                    if (!looksRelevantCommandLine(os.commandLine)) {
                        continue;
                    }
                    if (attempts >= MAX_FALLBACK_ATTACHES) {
                        break;
                    }
                    attempts++;
                    Probe probe = inspect(os.pid, "", "process list");
                    probes.add(probe);
                    seen.put(os.pid, probe);
                    if (probe.compatible && probe.target != null) {
                        targets.add(probe.target);
                        fallbackFound.add(probe.target);
                    }
                }
                osFallbackTargets = fallbackFound;
            }
        } else if (windows && !osFallbackTargets.isEmpty()) {
            // Periodic scans never start PowerShell. Keep OS-probe targets visible: live
            // targets are re-checked through the Attach API, Lunar targets stay while
            // their PID is still listed or still has a hsperfdata file.
            Set<String> targetPids = new HashSet<String>();
            for (Target target : targets) {
                targetPids.add(target.pid);
            }
            List<Target> stillAlive = new ArrayList<Target>();
            for (Target previous : osFallbackTargets) {
                if (targetPids.contains(previous.pid)) {
                    stillAlive.add(previous);
                    continue;
                }
                if (previous.lunar) {
                    if (listedPids.contains(previous.pid) || perfDataFileExists(previous.pid)) {
                        targets.add(previous);
                        stillAlive.add(previous);
                    }
                    continue;
                }
                Probe probe = inspect(previous.pid, previous.displayName, "fallback recheck");
                if (probe.compatible && probe.target != null) {
                    probes.add(probe);
                    targets.add(probe.target);
                    stillAlive.add(probe.target);
                }
            }
            osFallbackTargets = stillAlive;
        }

        if (targets.isEmpty() && listFailure != null) {
            throw listFailure;
        }

        Collections.sort(targets, new Comparator<Target>() {
            public int compare(Target a, Target b) {
                if (a.score != b.score) {
                    return b.score - a.score;
                }
                return a.pid.compareTo(b.pid);
            }
        });

        cachedReport = new ScanReport(targets, probes, usedWindowsFallback, listed);
        cacheTime = System.currentTimeMillis();
        return cachedReport;
    }

    private static Probe inspect(String pid, String displayName, String source) {
        Attacher.Session session = null;
        try {
            session = Attacher.attach(pid);
            Properties properties = session.readProperties();
            String version = properties.getProperty("java.version", "");
            String command = properties.getProperty("sun.java.command", "");
            String classPath = properties.getProperty("java.class.path", "");
            Attacher.Compatibility compatibility = Attacher.evaluate(version, command, classPath, displayName, properties);
            Target target = null;
            if (compatibility.compatible) {
                boolean prism = Attacher.looksLikePrism(properties, command, classPath, displayName);
                String instance = prism ? Attacher.prismInstanceName(properties) : "";
                boolean legacy = !prism && Attacher.looksLikeLegacyLauncher(properties, command, classPath,
                        displayName);
                target = new Target(pid, displayName, version, command, classPath, false, prism, instance,
                        legacy);
            }
            return new Probe(pid, displayName, version, command, classPath, source,
                    compatibility.compatible, compatibility.summary, null, target);
        } catch (Attacher.AttachmentException e) {
            return new Probe(pid, displayName, "", "", "", source, false, "not inspected",
                    e.getCode().name() + ": " + e.rawText(), null);
        } catch (Throwable t) {
            Attacher.AttachmentException e = Attacher.classify("inspect pid " + pid, t);
            return new Probe(pid, displayName, "", "", "", source, false, "not inspected",
                    e.getCode().name() + ": " + e.rawText(), null);
        } finally {
            if (session != null) {
                try {
                    session.detach();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Runs the Windows process query without a console window. wscript.exe is a GUI-subsystem
     * host, so starting it cannot create or flash a console. The VBScript then launches
     * PowerShell hidden (window style 0) and waits; PowerShell writes the result to a temp file.
     */
    private static List<OsProcess> runHiddenWindowsProbe() {
        List<OsProcess> found = new ArrayList<OsProcess>();
        Path dir = null;
        Process process = null;
        try {
            dir = Files.createTempDirectory("injections-probe");
            Path ps1 = dir.resolve("probe.ps1");
            Path vbs = dir.resolve("probe.vbs");
            Path out = dir.resolve("out.txt");

            String ps = "$ErrorActionPreference = 'SilentlyContinue'\r\n"
                    + "$procs = @(Get-CimInstance Win32_Process -Filter \"Name='java.exe' OR Name='javaw.exe'\""
                    + " | ForEach-Object { ($_.ProcessId.ToString() + '|' + [string]$_.CommandLine) })\r\n"
                    + "[System.IO.File]::WriteAllLines($env:INJECTIONS_PROBE_OUT, [string[]]$procs, [System.Text.Encoding]::ASCII)\r\n";
            Files.write(ps1, ps.getBytes(StandardCharsets.US_ASCII));

            String script = "Option Explicit\r\n"
                    + "On Error Resume Next\r\n"
                    + "Dim shell, cmd\r\n"
                    + "Set shell = CreateObject(\"WScript.Shell\")\r\n"
                    + "cmd = \"powershell.exe -NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File \" & Chr(34) & WScript.Arguments(0) & Chr(34)\r\n"
                    + "shell.Run cmd, 0, True\r\n";
            Files.write(vbs, script.getBytes(StandardCharsets.US_ASCII));

            ProcessBuilder builder = new ProcessBuilder("wscript.exe", "//B", "//Nologo", "//E:vbscript",
                    vbs.toAbsolutePath().toString(), ps1.toAbsolutePath().toString());
            builder.environment().put("INJECTIONS_PROBE_OUT", out.toAbsolutePath().toString());
            builder.redirectErrorStream(true);
            process = builder.start();
            final Process running = process;
            Thread drainer = new Thread(new Runnable() {
                public void run() {
                    InputStream in = null;
                    try {
                        in = running.getInputStream();
                        byte[] buffer = new byte[1024];
                        while (in.read(buffer) >= 0) {
                            // Discard; the probe result goes through the temp file.
                        }
                    } catch (IOException ignored) {
                    } finally {
                        if (in != null) {
                            try {
                                in.close();
                            } catch (IOException ignored) {
                            }
                        }
                    }
                }
            }, "injections-os-probe-drain");
            drainer.setDaemon(true);
            drainer.start();
            if (!process.waitFor(WINDOWS_PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                process.destroy();
            }
            if (Files.isRegularFile(out)) {
                List<String> lines = Files.readAllLines(out, StandardCharsets.US_ASCII);
                for (String line : lines) {
                    int bar = line.indexOf('|');
                    if (bar <= 0) {
                        continue;
                    }
                    String pid = line.substring(0, bar).trim();
                    String commandLine = line.substring(bar + 1).trim();
                    if (!pid.isEmpty() && pid.matches("[0-9]+")) {
                        found.add(new OsProcess(pid, commandLine));
                    }
                }
            }
        } catch (Throwable ignored) {
            // Hidden process probe is best-effort; Attach API probes still explain failures.
        } finally {
            if (process != null) {
                try {
                    process.destroy();
                } catch (Throwable ignored) {
                }
            }
            deleteProbeDir(dir);
        }
        return found;
    }

    private static void deleteProbeDir(Path dir) {
        if (dir == null) {
            return;
        }
        try {
            Files.deleteIfExists(dir.resolve("probe.ps1"));
        } catch (IOException ignored) {
        }
        try {
            Files.deleteIfExists(dir.resolve("probe.vbs"));
        } catch (IOException ignored) {
        }
        try {
            Files.deleteIfExists(dir.resolve("out.txt"));
        } catch (IOException ignored) {
        }
        try {
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
        }
    }

    private static boolean looksRelevantCommandLine(String commandLine) {
        if (blank(commandLine)) {
            return true;
        }
        String lower = commandLine.toLowerCase(Locale.ROOT);
        return lower.contains("minecraft") || lower.contains("1.8.9") || lower.contains("launchwrapper")
                || lower.contains("lunar") || lower.contains("badlion") || lower.contains("labymod")
                || lower.contains("--gamedir") || lower.contains("--assetindex") || lower.contains("--tweakclass");
    }

    private static int scoreLaunch(String command, String classPath, String displayName) {
        String all = ((command == null ? "" : command) + " " + (classPath == null ? "" : classPath)
                + " " + (displayName == null ? "" : displayName)).toLowerCase(Locale.ROOT);
        int score = 0;
        if (all.contains("net.minecraft.client.main.main")) {
            score += 10;
        }
        if (all.contains("net.minecraft.launchwrapper.launch")) {
            score += 8;
        }
        if (all.contains("--gamedir")) {
            score += 4;
        }
        if (all.contains("--assetindex")) {
            score += 2;
        }
        if (all.contains("--tweakclass")) {
            score += 1;
        }
        if (all.contains("lunar") || all.contains("badlion") || all.contains("labymod")) {
            score += 3;
        }
        if (all.contains("moonsworth") || all.contains("ichor")) {
            score += 6;
        }
        return score;
    }

    private static String launchLabel(String command, String classPath, String displayName) {
        String all = ((command == null ? "" : command) + " " + (classPath == null ? "" : classPath)
                + " " + (displayName == null ? "" : displayName)).toLowerCase(Locale.ROOT);
        if (all.contains("net.minecraft.launchwrapper.launch")) {
            return "Forge / LaunchWrapper";
        }
        if (all.contains("net.minecraft.client.main.main")) {
            return "vanilla main";
        }
        if (all.contains("lunar") || all.contains("moonsworth") || all.contains("ichor")) {
            return "Lunar Client";
        }
        if (all.contains("badlion")) {
            return "Badlion wrapper";
        }
        if (all.contains("labymod")) {
            return "LabyMod wrapper";
        }
        if (all.contains("legacylauncher") || all.contains(".tlauncher") || all.contains("mojang_jre")) {
            return "Legacy Launcher";
        }
        if (!blank(command)) {
            String first = command.trim();
            int space = first.indexOf(' ');
            if (space > 0) {
                first = first.substring(0, space);
            }
            return "main " + shorten(first, 60);
        }
        if (!blank(displayName)) {
            return "main " + shorten(displayName.trim(), 60);
        }
        return "";
    }

    private static String shortCommand(String command) {
        if (blank(command)) {
            return "";
        }
        return shorten(Attacher.redactCommand(command.trim()).replace('\n', ' ').replace('\r', ' '), 180);
    }

    private static String shorten(String text, int max) {
        if (text == null) {
            return "";
        }
        if (text.length() <= max) {
            return text;
        }
        return text.substring(0, Math.max(0, max - 3)) + "...";
    }

    private static void replaceProbe(List<Probe> probes, Probe previous, Probe replacement) {
        for (int i = 0; i < probes.size(); i++) {
            if (probes.get(i) == previous) {
                probes.set(i, replacement);
                return;
            }
        }
        probes.add(replacement);
    }

    /** Cheap PID liveness check for the Windows temp directory when attach is disabled. */
    private static boolean perfDataFileExists(String pid) {
        String user = System.getProperty("user.name", "");
        List<File> dirs = new ArrayList<File>();
        String tmp = System.getProperty("java.io.tmpdir");
        if (!blank(tmp)) {
            dirs.add(new File(tmp, "hsperfdata_" + user));
        }
        String temp = System.getenv("TEMP");
        if (!blank(temp)) {
            dirs.add(new File(temp, "hsperfdata_" + user));
        }
        String envTmp = System.getenv("TMP");
        if (!blank(envTmp)) {
            dirs.add(new File(envTmp, "hsperfdata_" + user));
        }
        for (File dir : dirs) {
            if (new File(dir, pid).isFile()) {
                return true;
            }
        }
        return false;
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

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
