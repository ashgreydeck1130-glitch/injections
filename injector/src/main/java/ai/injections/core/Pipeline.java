package ai.injections.core;

import ai.injections.ui.Console;
import ai.injections.util.TempPayload;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;

/** Runs all scanning and attach work on one single-threaded executor, never on the EDT. */
public final class Pipeline {
    public enum Status {
        IDLE, SCANNING, ATTACHED, FAILED
    }

    public enum ButtonState {
        INJECT, WORKING, INJECTED, RETRY
    }

    public interface Listener {
        void onTargets(List<ProcessScanner.Target> targets, boolean initial);

        void onStatus(Status status);

        void onButtonState(ButtonState state, int percent);
    }

    private static final long MARKER_TIMEOUT_MS = 15000L;
    private static final long MARKER_INTERVAL_MS = 50L;

    private final Console console;
    private final Listener listener;
    private final ProcessScanner scanner = new ProcessScanner();
    private final ExecutorService executor;
    private final AtomicBoolean scanQueued = new AtomicBoolean(false);
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private volatile boolean injected;
    private volatile boolean failed;
    private volatile ProcessScanner.Target injectedTarget;
    private int lastTargetSignature = Integer.MIN_VALUE;

    public Pipeline(Console console, Listener listener) {
        this.console = console;
        this.listener = listener;
        this.executor = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "injections-pipeline");
                t.setDaemon(true);
                return t;
            }
        });
    }

    public boolean isBusy() {
        return busy.get();
    }

    public void requestScan(final boolean force, final boolean initial) {
        if (executor.isShutdown()) {
            return;
        }
        if (!scanQueued.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.submit(new Runnable() {
                @Override
                public void run() {
                    runScan(force, initial);
                }
            });
        } catch (RuntimeException e) {
            scanQueued.set(false);
        }
    }

    private void runScan(boolean force, boolean initial) {
        boolean announce = initial || force || lastTargetSignature == Integer.MIN_VALUE;
        try {
            notifyStatus(Status.SCANNING);
            if (announce) {
                console.log(">", "scanning all Java processes for Minecraft 1.8.9 (any launcher) ...");
            }
            // The Windows OS probe runs only on the first scan or a manual refresh (force).
            ProcessScanner.ScanReport report = scanner.scanDetailed(force, force || initial);
            if (report.targets.isEmpty() && Attacher.relaunchFor32BitTarget(report)) {
                return;
            }
            List<ProcessScanner.Target> targets = report.targets;
            int signature = signature(targets);
            boolean changed = signature != lastTargetSignature;
            lastTargetSignature = signature;
            if (changed || announce) {
                if (targets.isEmpty()) {
                    console.log("!", "no Minecraft 1.8.9 target found");
                    logScanDiagnostics(report);
                    console.log("i", "open Minecraft 1.8.9 and keep it running, then press refresh");
                } else {
                    console.log("+", "found " + targets.size() + " target(s): " + targets.get(0).label());
                    for (int i = 0; i < targets.size() && i < 4; i++) {
                        ProcessScanner.Target target = targets.get(i);
                        console.log("i", "target pid " + target.pid + " | " + target.detail());
                    }
                    if (report.hasAttachFailures() && (announce || force)) {
                        int skipped = 0;
                        for (ProcessScanner.Probe probe : report.probes) {
                            if (probe.compatible || probe.error == null || skipped >= 3) {
                                continue;
                            }
                            console.log("i", probe.diagnostic());
                            skipped++;
                        }
                    }
                }
            }
            if (injected && injectedTarget != null && !containsPid(targets, injectedTarget.pid)) {
                injected = false;
                injectedTarget = null;
                console.log("i", "injected process is gone - dot reset to idle");
            }
            listener.onTargets(new java.util.ArrayList<ProcessScanner.Target>(targets), initial);
        } catch (Attacher.AttachmentException e) {
            failed = true;
            console.log("x", "scan failed " + e.getCode() + ": " + e.rawText());
            logRuntime();
            listener.onTargets(Collections.<ProcessScanner.Target>emptyList(), initial);
        } catch (Throwable t) {
            failed = true;
            console.log("x", "scan failed AGENT_ERROR: " + t);
            logRuntime();
            listener.onTargets(Collections.<ProcessScanner.Target>emptyList(), initial);
        } finally {
            scanQueued.set(false);
            notifyStatus(stableStatus());
        }
    }

    public void requestInject(final ProcessScanner.Target target) {
        if (target == null || executor.isShutdown() || !busy.compareAndSet(false, true)) {
            return;
        }
        executor.submit(new Runnable() {
            @Override
            public void run() {
                runInjection(target);
            }
        });
    }

    private void runInjection(ProcessScanner.Target target) {
        if (target.lunar) {
            runLunarInjection(target);
            return;
        }
        final long startNanos = System.nanoTime();
        final int[] percent = {0};
        boolean success = false;
        Attacher.Session session = null;
        Path payload = null;
        Attacher.AttachmentException failure = null;
        int currentStep = 1;
        String currentStepName = "resolve PID";
        long stepStart = startNanos;
        int currentPct = 0;

        failed = false;
        injected = false;
        setButton(ButtonState.WORKING, 0);
        console.log(">", "inject requested for pid " + target.pid + " (" + target.javaVersion + ")");
        if (target.prism) {
            console.log("i", "Prism Launcher target - attaching live with the normal pipeline");
        } else if (target.legacy) {
            console.log("i", "Legacy Launcher target - attaching live with the normal pipeline");
        }
        try {
            // 1 - resolve PID
            stepStart = System.nanoTime();
            currentStep = 1;
            currentStepName = "resolve PID";
            setPercent(percent, 4);
            String pid = target.pid == null ? "" : target.pid.trim();
            if (!pid.matches("\\d+")) {
                throw new Attacher.AttachmentException(Attacher.ErrorCode.AGENT_ERROR, "invalid PID: " + target.pid);
            }
            List<ProcessScanner.Target> live = scanner.scan(false, false);
            if (!containsPid(live, pid)) {
                throw new Attacher.AttachmentException(Attacher.ErrorCode.AGENT_ERROR,
                        "process " + pid + " is no longer a running Minecraft 1.8.9 target");
            }
            currentPct = 8;
            setPercent(percent, currentPct);
            logStep(currentStep, currentStepName, stepStart, currentPct, "pid " + pid);

            // 2 - re-verify version
            stepStart = System.nanoTime();
            currentStep = 2;
            currentStepName = "re-verify version";
            setPercent(percent, 14);
            session = Attacher.attach(pid);
            Properties properties = session.readProperties();
            String javaVersion = properties.getProperty("java.version", "");
            String command = properties.getProperty("sun.java.command", "");
            String classPath = properties.getProperty("java.class.path", "");
            Attacher.Compatibility compatibility = Attacher.evaluate(javaVersion, command, classPath,
                    target.displayName, properties);
            if (!compatibility.compatible) {
                throw new Attacher.AttachmentException(Attacher.ErrorCode.VERSION_MISMATCH,
                        Attacher.describeMismatch(compatibility, javaVersion, command));
            }
            currentPct = 22;
            setPercent(percent, currentPct);
            logStep(currentStep, currentStepName, stepStart, currentPct, compatibility.summary);

            // 3 - extract the base64 agent into a random temp dir
            stepStart = System.nanoTime();
            currentStep = 3;
            currentStepName = "extract payload";
            setPercent(percent, 26);
            payload = TempPayload.extract();
            currentPct = 34;
            setPercent(percent, currentPct);
            logStep(currentStep, currentStepName, stepStart, currentPct, payload.toString());

            // 4 - vm.loadAgent(path)
            stepStart = System.nanoTime();
            currentStep = 4;
            currentStepName = "load agent";
            setPercent(percent, 40);
            Path marker = payload.getParent().resolve("agent.marker");
            String options = "marker=" + URLEncoder.encode(marker.toAbsolutePath().toString(), "UTF-8");
            session.loadAgent(payload.toString(), options);
            currentPct = 48;
            setPercent(percent, currentPct);
            logStep(currentStep, currentStepName, stepStart, currentPct,
                    session.loadReportedProtocolWarning()
                            ? "load accepted (cross-version attach reply ignored; waiting for marker)"
                            : "agentmain returned");

            // 5 - poll the marker file every 50ms for 15s
            stepStart = System.nanoTime();
            currentStep = 5;
            currentStepName = "wait for marker";
            currentPct = 50;
            setPercent(percent, currentPct);
            final int[] lastSent = {-1};
            final int[] localPercent = percent;
            Attacher.AgentReport report = Attacher.waitForMarker(marker, MARKER_TIMEOUT_MS, MARKER_INTERVAL_MS,
                    value -> {
                        int v = Math.max(50, Math.min(90, value));
                        localPercent[0] = v;
                        if (v != lastSent[0]) {
                            lastSent[0] = v;
                            listener.onButtonState(ButtonState.WORKING, v);
                        }
                    });
            currentPct = 90;
            setPercent(percent, currentPct);
            logStep(currentStep, currentStepName, stepStart, currentPct, "marker status=" + report.status());

            // 6 - report
            stepStart = System.nanoTime();
            currentStep = 6;
            currentStepName = "report";
            setPercent(percent, 92);
            if (!report.isOk()) {
                throw new Attacher.AttachmentException(Attacher.ErrorCode.AGENT_ERROR, report.error());
            }
            final int reportClasses = report.getInt("classes", 0);
            final int reportSkipped = report.getInt("skipped", 0);
            final int reportPatches = report.getInt("patches", 0);
            final boolean already = "true".equalsIgnoreCase(report.get("already", "false"));
            currentPct = 94;
            setPercent(percent, currentPct);
            logStep(currentStep, currentStepName, stepStart, currentPct,
                    "classes=" + reportClasses + ", skipped=" + reportSkipped + ", patches=" + reportPatches
                            + (already ? ", already installed" : ""));
            success = true;
        } catch (Attacher.AttachmentException e) {
            failure = e;
            logStepFailure(currentStep, currentStepName, stepStart, Math.max(currentPct, percent[0]), e);
        } catch (UnsupportedEncodingException e) {
            failure = new Attacher.AttachmentException(Attacher.ErrorCode.AGENT_ERROR, e.toString());
            logStepFailure(currentStep, currentStepName, stepStart, Math.max(currentPct, percent[0]), failure);
        } catch (Throwable t) {
            failure = new Attacher.AttachmentException(Attacher.ErrorCode.AGENT_ERROR, t.toString());
            logStepFailure(currentStep, currentStepName, stepStart, Math.max(currentPct, percent[0]), failure);
        } finally {
            // 7 - detach in finally
            long detachStart = System.nanoTime();
            setPercent(percent, 96);
            if (session != null) {
                try {
                    session.detach();
                    logStep(7, "detach", detachStart, 98, "session closed");
                } catch (Throwable t) {
                    Attacher.AttachmentException detachFailure = Attacher.classify("detach", t);
                    console.log("!", "[7/8] detach - " + elapsedMs(detachStart) + " ms (98%) warning "
                            + detachFailure.rawText());
                }
            } else {
                console.log("*", "[7/8] detach - 0 ms (98%) no session");
            }
            if (payload != null) {
                TempPayload.deleteQuietly(payload);
            }
        }

        // 8 - finalise
        long totalMs = (System.nanoTime() - startNanos) / 1_000_000L;
        setPercent(percent, 100);
        if (success) {
            injected = true;
            injectedTarget = target;
            failed = false;
            console.log("+", "[8/8] finalise - " + totalMs + " ms (100%) injected into pid " + target.pid
                    + " in " + totalMs + " ms total");
            listener.onButtonState(ButtonState.INJECTED, 100);
            notifyStatus(Status.ATTACHED);
        } else {
            failed = true;
            injected = false;
            String code = failure == null ? "AGENT_ERROR" : failure.getCode().name();
            String raw = failure == null ? "unknown failure" : failure.rawText();
            console.log("x", "[8/8] finalise - " + totalMs + " ms (100%) injection failed " + code + ": " + raw
                    + " (total " + totalMs + " ms)");
            listener.onButtonState(ButtonState.RETRY, 0);
            notifyStatus(Status.FAILED);
        }
        busy.set(false);
    }

    /**
     * Lunar Client starts with -XX:+DisableAttachMechanism, so live attach cannot work.
     * This path stops Lunar, adds Injections to Lunar's JVM arguments and lets the agent
     * load with the next Lunar start (premain).
     */
    private void runLunarInjection(ProcessScanner.Target target) {
        final long startNanos = System.nanoTime();
        boolean success = false;
        String failureText = null;
        failed = false;
        injected = false;
        setButton(ButtonState.WORKING, 0);
        console.log(">", "inject requested for pid " + target.pid + " (Lunar Client)");
        console.log("i", "Lunar blocks live attach - Injections will load from Lunar's JVM arguments");
        try {
            final int[] percent = {10};
            String pid = target.pid == null ? "" : target.pid.trim();
            if (!pid.matches("\\d+")) {
                throw new IllegalArgumentException("invalid PID: " + target.pid);
            }
            setPercent(percent, 30);
            Path agentJar = Attacher.ensureStableAgent();
            console.log("+", "[2/4] agent ready - " + agentJar);
            setPercent(percent, 55);
            List<String> stopped = Attacher.stopLunarProcesses(pid);
            console.log("+", "[3/4] closed Lunar - stopped " + stopped.size() + " process(es)");
            setPercent(percent, 80);
            Path settings = Attacher.lunarSettingsFile();
            if (!Files.isRegularFile(settings)) {
                throw new IllegalStateException("Lunar settings not found: " + settings);
            }
            boolean changed = Attacher.armLunarSettings(settings, agentJar);
            console.log("+", "[4/4] " + (changed ? "updated " : "already set in ") + settings);
            console.log("+", "Lunar Client is ready - open Lunar and start 1.8.9");
            console.log("i", "Injections loads with the game; press RIGHT SHIFT in game to open the menu");
            setPercent(percent, 100);
            success = true;
        } catch (Throwable t) {
            failureText = t.getMessage() == null ? t.toString() : t.getMessage();
        }
        long totalMs = (System.nanoTime() - startNanos) / 1_000_000L;
        if (success) {
            injected = true;
            injectedTarget = target;
            failed = false;
            console.log("+", "Lunar Client armed in " + totalMs + " ms");
            listener.onButtonState(ButtonState.INJECTED, 100);
            notifyStatus(Status.ATTACHED);
        } else {
            failed = true;
            injected = false;
            console.log("x", "Lunar injection failed AGENT_ERROR: " + failureText + " (total " + totalMs + " ms)");
            listener.onButtonState(ButtonState.RETRY, 0);
            notifyStatus(Status.FAILED);
        }
        busy.set(false);
    }

    private void logRuntime() {
        console.log("i", "injector java " + System.getProperty("java.version", "?")
                + " (" + System.getProperty("sun.arch.data.model", "?") + "-bit) "
                + System.getProperty("java.home", "?"));
        String archNote = Attacher.runtimeArchNote();
        if (archNote != null) {
            console.log("i", archNote);
        }
    }

    private void logScanDiagnostics(ProcessScanner.ScanReport report) {
        logRuntime();
        int totalSkipped = 0;
        for (ProcessScanner.Probe probe : report.probes) {
            if (!probe.compatible) {
                totalSkipped++;
            }
        }
        int shown = 0;
        for (ProcessScanner.Probe probe : report.probes) {
            if (probe.compatible) {
                continue;
            }
            if (shown >= 10) {
                break;
            }
            console.log("i", probe.diagnostic());
            shown++;
        }
        if (totalSkipped > shown) {
            console.log("i", "... and " + (totalSkipped - shown) + " more Java process(es)");
        }
        if (report.usedWindowsFallback) {
            console.log("i", "also checked Windows java.exe/javaw.exe processes");
        }
        if (shown == 0 && !report.usedWindowsFallback) {
            console.log("i", "attach API listed no other Java processes (listed=" + report.listedJvms + ")");
        }
        if (report.hasAttachFailures()) {
            console.log("i", "tip: run Injections as the same Windows user as Minecraft and check the attach errors above");
        }
    }

    private void setPercent(int[] holder, int pct) {
        holder[0] = pct;
        setButton(ButtonState.WORKING, pct);
    }

    private void setButton(ButtonState state, int pct) {
        listener.onButtonState(state, pct);
    }

    private void notifyStatus(Status status) {
        listener.onStatus(status);
    }

    private Status stableStatus() {
        if (injected) {
            return Status.ATTACHED;
        }
        if (failed) {
            return Status.FAILED;
        }
        return Status.IDLE;
    }

    private void logStep(int step, String name, long stepStart, int pct, String detail) {
        console.log("+", "[" + step + "/8] " + name + " - " + elapsedMs(stepStart) + " ms (" + pct + "%) " + detail);
    }

    private void logStepFailure(int step, String name, long stepStart, int pct, Attacher.AttachmentException e) {
        console.log("x", "[" + step + "/8] " + name + " - " + elapsedMs(stepStart) + " ms (" + pct + "%) "
                + e.getCode().name() + ": " + e.rawText());
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private static int signature(List<ProcessScanner.Target> targets) {
        int h = 1;
        for (ProcessScanner.Target t : targets) {
            h = 31 * h + t.pid.hashCode();
        }
        return h * 31 + targets.size();
    }

    private static boolean containsPid(List<ProcessScanner.Target> targets, String pid) {
        for (ProcessScanner.Target t : targets) {
            if (t.pid.equals(pid)) {
                return true;
            }
        }
        return false;
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}
