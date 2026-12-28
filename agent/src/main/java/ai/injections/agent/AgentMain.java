package ai.injections.agent;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/** Agent entry point: retransforms loaded targets, writes the marker, and supports uninstall. */
public final class AgentMain {
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final Object LOCK = new Object();
    private static volatile TransformerRegistry registry;
    private static volatile JarFile appendedJar;

    private AgentMain() {
    }

    public static void agentmain(String args, Instrumentation inst) {
        AgentConfig cfg = AgentConfig.parse(args);
        if (cfg.isUninstall()) {
            uninstall(cfg, inst);
            return;
        }
        synchronized (LOCK) {
            if (INSTALLED.get()) {
                try {
                    Runtime.reloadModules();
                } catch (Throwable t) {
                    AgentLog.error("reload on repeated inject failed", t);
                }
                TransformerRegistry reg = registry;
                writeMarker(cfg, "OK", report(false, true,
                        reg == null ? 0 : reg.transformedCount(),
                        reg == null ? 0 : reg.skippedCount(),
                        reg == null ? 0 : reg.patchCount(), 0L));
                return;
            }
            try {
                installLocked(inst, cfg, null);
            } catch (Throwable t) {
                AgentLog.error("agentmain failed", t);
                Map<String, String> error = new LinkedHashMap<String, String>();
                error.put("error", String.valueOf(t));
                writeMarker(cfg, "ERROR", error);
                throw new RuntimeException("Injections agent failed: " + t, t);
            }
        }
    }

    /**
     * Entry point for -javaagent (Lunar Client launches with attach disabled). The game
     * classes are not loaded yet, so a daemon thread waits for Minecraft's class loader,
     * then installs the hooks and transforms every target that is already loaded.
     */
    public static void premain(String args, Instrumentation inst) {
        final AgentConfig cfg = AgentConfig.parse(args);
        final Instrumentation instrumentation = inst;
        Thread starter = new Thread(new Runnable() {
            @Override
            public void run() {
                startupInstall(instrumentation, cfg);
            }
        }, "injections-startup");
        starter.setDaemon(true);
        starter.start();
    }

    private static void startupInstall(Instrumentation inst, AgentConfig cfg) {
        try {
            ClassLoader gameLoader = waitForGameLoader(inst);
            if (gameLoader == null) {
                AgentLog.warn("startup: net.minecraft.client.Minecraft did not load; agent stays idle");
                return;
            }
            // Let the early game classes finish loading before the first retransform.
            Thread.sleep(750L);
            synchronized (LOCK) {
                if (INSTALLED.get()) {
                    return;
                }
                installLocked(inst, cfg, gameLoader);
                AgentLog.info("startup install finished (agent loaded by -javaagent)");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            AgentLog.error("startup install failed", t);
        }
    }

    private static ClassLoader waitForGameLoader(Instrumentation inst) throws InterruptedException {
        // Up to 12 minutes at 200 ms steps: covers slow launches and launcher updates.
        for (int attempt = 0; attempt < 3600; attempt++) {
            for (Class<?> loaded : inst.getAllLoadedClasses()) {
                if (isMinecraftClass(loaded.getName()) && loaded.getClassLoader() != null) {
                    return loaded.getClassLoader();
                }
            }
            Thread.sleep(200L);
        }
        return null;
    }

    private static void installLocked(Instrumentation inst, AgentConfig cfg, ClassLoader knownLoader) throws Throwable {
        long start = System.nanoTime();
        TransformerRegistry reg = null;
        boolean added = false;
        try {
            File sourceJar = locateAgentJar();
            if (sourceJar == null) {
                throw new IllegalStateException("cannot locate the agent jar");
            }
            // Keep a stable copy: the injector deletes the temporary payload after attach,
            // and lazy classes (ClickGui and its helpers) load after that cleanup.
            File jar = persistentJar(sourceJar);
            try {
                appendedJar = new JarFile(jar);
                inst.appendToSystemClassLoaderSearch(appendedJar);
            } catch (Throwable t) {
                AgentLog.warn("appendToSystemClassLoaderSearch: " + t);
            }
            ClassLoader platform = ClassLoader.getSystemClassLoader();
            ClassLoader gameLoader = knownLoader != null ? knownLoader : findGameLoader(inst);
            if (gameLoader == null) {
                throw new IllegalStateException("Minecraft class loader chain not found in loaded classes");
            }
            AgentClassLoader loader = new AgentClassLoader(new URL[]{jar.toURI().toURL()}, platform, gameLoader);
            Runtime.initialize(inst, cfg, loader, gameLoader);
            reg = new TransformerRegistry(cfg, loader, inst);
            // The retransformable transformer must be registered before any retransform call.
            inst.addTransformer(reg, true);
            added = true;
            registry = reg;

            int ok = 0;
            for (Class<?> target : collectTargets(inst, reg, gameLoader)) {
                if (!inst.isModifiableClass(target)) {
                    reg.countSkippedClass();
                    AgentLog.warn("target not modifiable: " + target.getName());
                    continue;
                }
                try {
                    inst.retransformClasses(target);
                    ok++;
                } catch (UnsupportedOperationException e) {
                    reg.countSkippedClass();
                    AgentLog.error("retransform unsupported for " + target.getName(), e);
                } catch (ClassCircularityError e) {
                    reg.countSkippedClass();
                    AgentLog.error("class circularity for " + target.getName(), e);
                } catch (VerifyError e) {
                    reg.countSkippedClass();
                    AgentLog.error("verify error for " + target.getName(), e);
                } catch (NoClassDefFoundError e) {
                    reg.countSkippedClass();
                    AgentLog.error("missing class while retransforming " + target.getName(), e);
                } catch (Throwable t) {
                    reg.countSkippedClass();
                    AgentLog.error("retransform failed for " + target.getName(), t);
                }
            }
            INSTALLED.set(true);
            long timeMs = (System.nanoTime() - start) / 1_000_000L;
            writeMarker(cfg, "OK", report(false, false, reg.transformedCount(), reg.skippedCount(),
                    reg.patchCount(), timeMs));
            AgentLog.info("injection complete: transformed=" + reg.transformedCount() + " skipped="
                    + reg.skippedCount() + " retransformed=" + ok + " timeMs=" + timeMs);
        } catch (Throwable t) {
            if (added && reg != null) {
                try {
                    inst.removeTransformer(reg);
                } catch (Throwable ignored) {
                    // Roll back best effort.
                }
                if (registry == reg) {
                    registry = null;
                }
            }
            throw t;
        }
    }

    private static void uninstall(AgentConfig cfg, Instrumentation inst) {
        synchronized (LOCK) {
            Map<String, String> data = new LinkedHashMap<String, String>();
            if (!INSTALLED.compareAndSet(true, false)) {
                data.put("uninstalled", "false");
                data.put("note", "agent is not installed");
                writeMarker(cfg, "OK", data);
                return;
            }
            TransformerRegistry reg = registry;
            registry = null;
            if (reg != null) {
                try {
                    inst.removeTransformer(reg);
                } catch (Throwable t) {
                    AgentLog.warn("removeTransformer: " + t);
                }
            }
            Runtime.shutdown();
            int restored = 0;
            if (reg != null) {
                for (Class<?> target : reg.patchedClasses()) {
                    try {
                        if (inst.isModifiableClass(target)) {
                            inst.retransformClasses(target);
                            restored++;
                        }
                    } catch (UnsupportedOperationException e) {
                        AgentLog.error("restore unsupported for " + target.getName(), e);
                    } catch (ClassCircularityError e) {
                        AgentLog.error("restore circularity for " + target.getName(), e);
                    } catch (VerifyError e) {
                        AgentLog.error("restore verify error for " + target.getName(), e);
                    } catch (NoClassDefFoundError e) {
                        AgentLog.error("restore missing class for " + target.getName(), e);
                    } catch (Throwable t) {
                        AgentLog.error("restore failed for " + target.getName(), t);
                    }
                }
            }
            data.put("uninstalled", "true");
            data.put("classes", String.valueOf(restored));
            writeMarker(cfg, "OK", data);
            AgentLog.info("uninstalled: restored " + restored + " class(es)");
        }
    }

    private static List<Class<?>> collectTargets(Instrumentation inst, TransformerRegistry reg, ClassLoader gameLoader) {
        Set<Class<?>> targets = new LinkedHashSet<Class<?>>();
        for (String internal : reg.targetClassNames()) {
            String dotted = internal.replace('/', '.');
            Class<?> loaded = null;
            try {
                loaded = Class.forName(dotted, false, gameLoader);
            } catch (Throwable ignored) {
                // Target not loaded yet; the transformer will patch it when it loads.
            }
            if (loaded != null) {
                targets.add(loaded);
            }
        }
        // Also collect through the game's loader chain in case a target sits in a parent/child loader.
        Class<?>[] all = inst.getAllLoadedClasses();
        Set<String> wanted = new HashSet<String>(reg.targetClassNames());
        for (Class<?> c : all) {
            if (wanted.contains(c.getName().replace('.', '/'))) {
                ClassLoader cl = c.getClassLoader();
                ClassLoader cursor = gameLoader;
                boolean chain = false;
                int guard = 0;
                while (cursor != null && guard++ < 8) {
                    if (cursor == cl) {
                        chain = true;
                        break;
                    }
                    cursor = cursor.getParent();
                }
                if (chain || c.getName().replace('.', '/').equals("org/lwjgl/opengl/GL11")) {
                    targets.add(c);
                }
            }
        }
        return new ArrayList<Class<?>>(targets);
    }

    private static ClassLoader findGameLoader(Instrumentation inst) {
        Class<?>[] all = inst.getAllLoadedClasses();
        for (Class<?> c : all) {
            if (isMinecraftClass(c.getName()) || "net.minecraft.client.main.Main".equals(c.getName())) {
                if (c.getClassLoader() != null) {
                    return c.getClassLoader();
                }
            }
        }
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        if (context != null) {
            try {
                Class.forName("net.minecraft.client.Minecraft", false, context);
                return context;
            } catch (Throwable ignored) {
                // Fall through to the obfuscated vanilla name.
            }
            try {
                Class.forName(TransformerRegistry.Names.toRuntimeDotted("net.minecraft.client.Minecraft"),
                        false, context);
                return context;
            } catch (Throwable ignored) {
                // Fall through.
            }
        }
        return null;
    }

    private static boolean isMinecraftClass(String name) {
        return "net.minecraft.client.Minecraft".equals(name)
                || TransformerRegistry.Names.toRuntimeDotted("net.minecraft.client.Minecraft").equals(name);
    }

    private static File locateAgentJar() {
        try {
            URL url = AgentMain.class.getProtectionDomain().getCodeSource().getLocation();
            if (url != null && "file".equalsIgnoreCase(url.getProtocol())) {
                return new File(url.toURI());
            }
        } catch (Throwable ignored) {
            // Fall through to java.class.path scan.
        }
        String cp = System.getProperty("java.class.path", "");
        for (String entry : cp.split(File.pathSeparator)) {
            if (entry.toLowerCase().endsWith("agent.jar") || entry.toLowerCase().endsWith("injections.jar")) {
                File f = new File(entry);
                if (f.isFile()) {
                    return f;
                }
            }
        }
        return null;
    }

    private static File persistentJar(File source) {
        try {
            Path dir = AgentConfig.dataDirectory();
            Files.createDirectories(dir);
            Path target = dir.resolve("agent-runtime-" + Runtime.VERSION + "-" + source.length() + ".jar");
            if (Files.isRegularFile(target) && Files.size(target) == source.length()) {
                return target.toFile();
            }
            Path temp = dir.resolve(target.getFileName().toString() + "." + System.nanoTime() + ".tmp");
            Files.copy(source.toPath(), temp, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable atomicFailed) {
                try {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                } catch (Throwable moveFailed) {
                    Files.deleteIfExists(temp);
                    if (!(Files.isRegularFile(target) && Files.size(target) == source.length())) {
                        throw moveFailed;
                    }
                }
            }
            return target.toFile();
        } catch (Throwable t) {
            AgentLog.warn("could not persist agent jar (" + t + "); using temporary payload path");
            return source;
        }
    }

    private static Map<String, String> report(boolean already, boolean repeated, int classes, int skipped,
                                              int patches, long timeMs) {
        Map<String, String> data = new LinkedHashMap<String, String>();
        data.put("version", Runtime.VERSION);
        data.put("already", String.valueOf(already || repeated));
        data.put("classes", String.valueOf(classes));
        data.put("skipped", String.valueOf(skipped));
        data.put("patches", String.valueOf(patches));
        data.put("timeMs", String.valueOf(timeMs));
        return data;
    }

    private static void writeMarker(AgentConfig cfg, String status, Map<String, String> values) {
        Path marker = cfg.markerFile();
        if (marker == null) {
            return;
        }
        try {
            StringBuilder out = new StringBuilder();
            out.append("status=").append(status).append('\n');
            for (Map.Entry<String, String> entry : values.entrySet()) {
                out.append(entry.getKey()).append('=')
                        .append(String.valueOf(entry.getValue()).replace('\r', ' ').replace('\n', ' ')).append('\n');
            }
            Path parent = marker.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = marker.resolveSibling(marker.getFileName().toString() + ".tmp");
            Files.write(tmp, out.toString().getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, marker, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                Files.move(tmp, marker, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable t) {
            AgentLog.error("could not write marker " + marker, t);
        }
    }

    // ------------------------------------------------------------------
    // Build helpers: ASM relocation + base64 embedding, runnable with JDK 8 only.
    // ------------------------------------------------------------------

    public static void main(String[] args) throws Exception {
        if (args != null && args.length >= 3 && "--relocate".equals(args[0])) {
            Relocator.run(args);
            return;
        }
        if (args != null && args.length >= 3 && "--base64".equals(args[0])) {
            byte[] data = Files.readAllBytes(Paths.get(args[1]));
            String encoded = Base64.getMimeEncoder(76, new byte[]{'\n'}).encodeToString(data);
            Path out = Paths.get(args[2]);
            if (out.toAbsolutePath().getParent() != null) {
                Files.createDirectories(out.toAbsolutePath().getParent());
            }
            Files.write(out, (encoded + "\n").getBytes(StandardCharsets.US_ASCII));
            return;
        }
        System.out.println("Injections agent " + Runtime.VERSION + " (attach with loadAgent)");
    }

    private static final class Relocator {
        private static final String FROM_SLASH = "org/objectweb/asm";
        private static final String TO_SLASH = "ai/injections/agent/shade/asm";
        private static final String FROM_DOT = "org.objectweb.asm";
        private static final String TO_DOT = "ai.injections.agent.shade.asm";

        static void run(String[] args) throws IOException {
            Path out = Paths.get(args[1]);
            Files.createDirectories(out);
            for (int i = 2; i < args.length; i++) {
                Path input = Paths.get(args[i]);
                if (Files.isDirectory(input)) {
                    processDirectory(input, out);
                } else if (Files.isRegularFile(input)) {
                    processJar(input, out);
                }
            }
        }

        private static void processDirectory(Path root, Path out) throws IOException {
            java.util.stream.Stream<Path> walk = Files.walk(root);
            try {
                for (Path p : (Iterable<Path>) walk::iterator) {
                    if (!Files.isRegularFile(p)) {
                        continue;
                    }
                    String relative = root.relativize(p).toString().replace(File.separatorChar, '/');
                    writeEntry(relative, Files.readAllBytes(p), out);
                }
            } finally {
                walk.close();
            }
        }

        private static void processJar(Path jar, Path out) throws IOException {
            JarFile file = new JarFile(jar.toFile());
            try {
                Enumeration<JarEntry> entries = file.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    if (entry.isDirectory()) {
                        continue;
                    }
                    String name = entry.getName();
                    InputStream in = file.getInputStream(entry);
                    try {
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        byte[] buffer = new byte[8192];
                        int n;
                        while ((n = in.read(buffer)) != -1) {
                            bytes.write(buffer, 0, n);
                        }
                        writeEntry(name, bytes.toByteArray(), out);
                    } finally {
                        in.close();
                    }
                }
            } finally {
                file.close();
            }
        }

        private static void writeEntry(String name, byte[] data, Path out) throws IOException {
            if (name.startsWith("META-INF/") || name.equals("module-info.class") || name.endsWith("/module-info.class")) {
                return;
            }
            if (!name.endsWith(".class")) {
                return;
            }
            byte[] relocated = RelocatePool.rewrite(data);
            String targetName = name;
            if (name.startsWith(FROM_SLASH + "/")) {
                targetName = TO_SLASH + "/" + name.substring(FROM_SLASH.length() + 1);
            }
            Path target = out.resolve(targetName);
            if (target.toAbsolutePath().getParent() != null) {
                Files.createDirectories(target.toAbsolutePath().getParent());
            }
            Files.write(target, relocated);
        }
    }

    /** Rewrites UTF-8 constants and therefore all org/objectweb/asm and org.objectweb.asm references. */
    private static final class RelocatePool {
        static byte[] rewrite(byte[] b) throws IOException {
            if (b.length < 10) {
                return b;
            }
            int cpCount = u2(b, 8);
            ByteArrayOutputStream out = new ByteArrayOutputStream(b.length + 1024);
            out.write(b, 0, 10);
            int pos = 10;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[pos] & 0xFF;
                pos++;
                switch (tag) {
                    case 1: {
                        int len = u2(b, pos);
                        pos += 2;
                        String text = new String(b, pos, len, StandardCharsets.ISO_8859_1);
                        pos += len;
                        String replaced = text.replace("org/objectweb/asm", "ai/injections/agent/shade/asm")
                                .replace("org.objectweb.asm", "ai.injections.agent.shade.asm");
                        byte[] bytes = replaced.getBytes(StandardCharsets.ISO_8859_1);
                        out.write(tag);
                        writeU2(out, bytes.length);
                        out.write(bytes);
                        break;
                    }
                    case 3:
                    case 4:
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18:
                        out.write(tag);
                        out.write(b, pos, 4);
                        pos += 4;
                        break;
                    case 5:
                    case 6:
                        out.write(tag);
                        out.write(b, pos, 8);
                        pos += 8;
                        i++;
                        break;
                    case 7:
                    case 8:
                    case 16:
                    case 19:
                    case 20:
                        out.write(tag);
                        out.write(b, pos, 2);
                        pos += 2;
                        break;
                    case 15:
                        out.write(tag);
                        out.write(b, pos, 3);
                        pos += 3;
                        break;
                    default:
                        throw new IOException("unknown constant pool tag " + tag);
                }
            }
            out.write(b, pos, b.length - pos);
            return out.toByteArray();
        }

        private static int u2(byte[] b, int p) {
            return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
        }

        private static void writeU2(ByteArrayOutputStream out, int v) {
            out.write((v >>> 8) & 0xFF);
            out.write(v & 0xFF);
        }
    }
}
