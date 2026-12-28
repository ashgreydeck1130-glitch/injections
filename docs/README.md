# Injections

Injections is a small external overlay client for Minecraft 1.8.9, built for Java 8. It has three parts:

1. **Console-first loader** — running `Injections.jar` from a terminal scans every Java process, picks Minecraft 1.8.9 on its own (vanilla, Forge/LaunchWrapper, Prism Launcher, Legacy Launcher, Lunar Client, or third-party wrappers), and injects it while streaming every step to the terminal. A window launch opens the injector menu for manual INJECT.
2. **Injector menu** — the frameless 268x196 window in `Injections.jar`. It lists running Minecraft 1.8.9 targets (including Prism Launcher, Legacy Launcher, and Lunar Client 1.8.9), attaches with the bundled JDK 8 Attach API, loads the embedded agent, and streams every pipeline step into its console.
3. **ClickGUI** — an in-game screen that exists only after injection. Press **RIGHT SHIFT** in game to open or close it. Chat, inventory and other screens are never covered.

No Forge, Mixin, OptiFine, Gradle, JSON library or audio library is used. ASM 9.6 is downloaded by the build, relocated and shaded into `agent.jar`.

## Build

Requirements: JDK 8 (`JAVA_HOME` set) and internet access for the first ASM download. Both build scripts download Windows JDK 8 x64 and x86 once (cached under `build/work/deps`) so the Windows Attach API classes, `attach.dll` and `vcruntime140.dll` for both architectures can be bundled.

Windows:

```bat
build.bat
```

Linux / macOS / Git Bash:

```bash
JAVA_HOME=/path/to/jdk8 ./build.sh
```

The scripts:

- compile with `javac -source 8 -target 8` and `tools.jar` for the injector;
- compile the agent against ASM 9.6 and a compile-only `GuiScreen` stub (the stub is not packaged);
- relocate `org.objectweb.asm` to `ai.injections.agent.shade.asm` and bundle it into `build/agent.jar`;
- base64 the agent and embed it in the injector as `/ai/injections/agent.b64`;
- bundle the JDK 8 Attach API classes (`com.sun.tools.attach`, `sun.tools.attach` for Windows and Linux, `sun.jvmstat`), the native `attach.dll` (x64/x86) with `vcruntime140.dll` and `libattach.so`, and the `AttachProvider` service file into `Injections.jar`;
- write the manifests (`Main-Class`, `Premain-Class`, `Agent-Class`, `Can-Redefine-Classes: true`, `Can-Retransform-Classes: true`) and print both output paths and sizes.

Outputs:

- `build/Injections.jar` — run with `java -jar build/Injections.jar`
- `build/agent.jar` — embedded payload, also usable directly

## Console-first loader

`java -jar Injections.jar` from a terminal (or `--console` / `-c`) runs the automatic loader before and alongside the injector menu. A window/double-click launch without a terminal opens the plain menu unless `--console` is passed. `--gui` forces menu-only and `--help` prints usage. A terminal is detected with `System.console()`, `TERM`, or `WT_SESSION`; the console then also gets a plain stdout mirror.

- **Attach API bootstrap.** `Injections.jar` carries the JDK 8 Attach API classes and native library, so a plain Java 8 JRE is enough; `tools.jar` is not needed. If the native `attach` library is missing (Java 8 JRE), it is extracted to `%APPDATA%/Injections/native` (or a stable temp folder when that is not writable) with `vcruntime140.dll`, and the injector restarts once with that directory on `java.library.path`. On 32-bit Java under 64-bit Windows it restarts with a 64-bit Java 8 runtime when one is installed. The search covers `Program Files (x86)\Minecraft Launcher\runtime` and `Program Files\Minecraft Launcher\runtime` (new official launcher), `%APPDATA%\.minecraft\runtime`, the Microsoft Store launcher package, Prism's managed runtimes under `%APPDATA%\PrismLauncher\java` (and `%PRISMLAUNCHER_DATA_DIR%\java`, the Scoop persist folder), Prism `JavaPath`/`JavaDir` entries in `prismlauncher.cfg` and `instances\*\instance.cfg`, Legacy Launcher runtimes under `%APPDATA%\.tlauncher\<branch>\Minecraft\jre` and `%APPDATA%\.tlauncher\mojang_jre` (plus `minecraft.jre.dir` and `minecraft.jre.custom.path` in `tl.properties` / `legacy.properties`), `%USERPROFILE%\.lunarclient\jre`, `%JAVA_HOME%`, `%USERPROFILE%\.jdks` and common Oracle, Adoptium, AdoptOpenJDK, Zulu, Corretto, Microsoft and BellSoft install folders. The PE machine field is checked, so only a runtime with the requested architecture is used. If the 64-bit run cannot attach to a 32-bit Minecraft JVM, it switches back to the original 32-bit runtime once. If no 64-bit Java 8 runtime exists, the console prints a clear 32-bit warning. Java 9+ uses the built-in `jdk.attach` module; if a trimmed JRE lacks that module, the injector restarts on Java 8 when available, otherwise it uses the bundled API. Windows listing combines the jvmstat list with the `attach.dll` process scan and attaches directly through `attach.dll`, so it also works when `sun.misc.Perf` is absent. In console mode the restarting process waits for the child and exits with its status; a window-mode restart starts the child and closes the old process.
- Every visible JVM except the injector itself is inspected with the Attach API. `VirtualMachineDescriptor.displayName()` is only a hint; detection reads `java.version`, `sun.java.command`, `java.class.path` and the JVM system properties.
- Minecraft is recognized by vanilla `net.minecraft.client.main.Main`, Forge / `net.minecraft.launchwrapper.Launch`, Lunar, Badlion, LabyMod, Prism, or Legacy Launcher markers, or by launcher arguments (`--gameDir`, `--assetIndex`, `--assetsDir`, `--tweakClass`, or `--username` + `--version`). `minecraft.*`, `lunar*`, `badlion*`, `fml*`, `org.prismlauncher.*` and `ll.emu` system properties are a fallback for wrapped processes.
- **Legacy Launcher 1.8.9** (llaun.ch, formerly TL Legacy) also runs the game in a normal JVM, so Injections attaches live with the standard eight-step pipeline on Java 8 or Java 17; no Legacy Launcher setting is changed. On Java 9+ Legacy Launcher marks its game JVM with `ll.emu`; on Java 8 detection also reads its `.tlauncher` game folder and Java home, and its old-Mojang compatibility brand. The picker shows `Legacy Launcher 1.8.9 | PID n`. The Legacy Launcher window JVM is ignored, even when the launcher is started with its own `--version` / `--username` options. Legacy Launcher's managed and configured Java 8 runtimes are in the runtime search above, so a 32-bit injector can restart on Legacy Launcher's 64-bit runtime.
- **Prism Launcher 1.8.9** starts the game JVM through `org.prismlauncher.EntryPoint` and keeps the real main class and game arguments in `org.prismlauncher.launch.mainclass` and `org.prismlauncher.launch.gameargs` (unit-separator delimited). Detection reads those properties plus `minecraft.launcher.brand` and `org.prismlauncher.instance.name`, so vanilla and Forge 1.8.9 instances match even when the class path has no 1.8.9 jar name. The game runs in a normal JVM, so Injections attaches live with the standard eight-step pipeline on Java 8 or Java 17; no Prism setting is changed. The picker shows `Prism Launcher 1.8.9 | PID n` and the console logs the instance name. Prism-managed Java 8 runtimes are part of the runtime search above, so a 32-bit injector can restart on Prism's 64-bit runtime.
- 1.8.9 must appear as a version token in the command, class path, display name, or a version/Minecraft property; `1.8.90` does not match. Java 8 or newer is accepted for the game. The injector runs on Java 8+; a 32-bit launch on 64-bit Windows restarts on a 64-bit runtime for 64-bit Minecraft.
- Targets are ranked by launch signature (vanilla main, LaunchWrapper, `--gameDir`, `--assetIndex`, third-party wrappers) so the real game outranks a launcher helper. The picker label comes from `Target.toString()` (`Minecraft 1.8.9 | PID n`, `Prism Launcher 1.8.9 | PID n`, `Legacy Launcher 1.8.9 | PID n`, or `Lunar Client 1.8.9 | PID n`). On Windows, **only the first scan and a manual refresh** run the OS process probe when the Attach API lists no matching JVM. The periodic 3-second scan and pipeline verification never start PowerShell. Previously verified OS-probe targets are re-checked through the Attach API by PID, so they stay in the list while the game is alive.
- **Lunar Client 1.8.9** starts its JVM with `-XX:+DisableAttachMechanism` (and runs on Java 17), so `VirtualMachine.attach` cannot work. When the OS process probe sees a `javaw.exe` command line with `--version 1.8.9` and a Lunar marker (`moonsworth`, `ichor`, or `lunar` + `genesis`/`--version`), the injector lists it as `Lunar Client 1.8.9 | PID n` without attaching. Periodic scans keep the Lunar target while its PID is still listed by the Attach API or still has a `hsperfdata_<user>\<pid>` file.
- The OS probe cannot show or flash a console window. Java starts `wscript.exe` (a GUI-subsystem Windows Script Host, so no console is created), and a short VBScript launches `powershell.exe` hidden with window style 0 and waits. PowerShell runs the `Win32_Process` query for `java.exe` / `javaw.exe`, writes the lines to a temp file, and the injector tries attaching to relevant PIDs (up to 8 attempts, 7s timeout). Temp files are deleted afterward.
- The first ranked target is auto-selected and injected once. If the game is not open yet, scanning continues every 3 seconds (Attach API only) and auto-inject fires when a target first appears. A failed auto attempt switches the button to `RETRY` and prints a recovery hint.
- When no target is found, the console lists each visible Java process with PID, Java version, reason (`not Minecraft`, `Minecraft, but not 1.8.9`, `needs Java 8+`, or the attach error) and a shortened, redacted command line. Values after `--accessToken`, `--clientToken`, `--session`, `--token` and `--password` become `<redacted>` in every log and error. Matched targets log only the Java version and launcher type.

## Injector menu

- 268x196 undecorated, always-on-top frame, 0.95 opacity, rounded 10px shape, dark glass with scanlines and neon-green accent.
- Title strip: glitching `INJECTIONS` wordmark, pulsing status dot (amber scanning, grey idle, green attached, red failure), close glyph.
- Drag from any empty pixel. The frame is clamped to the monitor and snaps to screen edges within 24px. Bounds persist to `%APPDATA%/Injections/config.json` (fallback: `<user.home>/Injections/config.json`).
- Body: target combo + refresh button, a full-width 44px INJECT button (`INJECT` / `WORKING nn%` / `INJECTED` / `RETRY`), then the console. There are no module controls here.
- On show: a synthesised jingle plays on a daemon thread, the banner types in at 30ms per character, then the version line, the right-shift hint and a dim config path are logged. In console-first mode the loader notice follows and the same console is mirrored to stdout.
- The target picker lists ranked 1.8.9 targets as `Minecraft 1.8.9 | PID n` (with `Prism Launcher 1.8.9 | PID n` for Prism, `Legacy Launcher 1.8.9 | PID n` for Legacy Launcher, and `Lunar Client 1.8.9 | PID n` for Lunar); the console logs Java version and launcher type (vanilla main, Forge / LaunchWrapper, Prism Launcher with its instance name, Legacy Launcher, Lunar Client, or wrapper main). If a look-and-feel or font error breaks the picker refresh, it is logged as a warning and scanning, auto-inject, and manual INJECT still work from the target list.
- Discovery, cache and rescan use one single-threaded executor. Swing updates run on the EDT. Targets are cached for 2 seconds and rescanned every 3 seconds while the frame is visible. When no 1.8.9 target exists, the button is disabled with the tooltip `launch 1.8.9 first`, and the console explains every skipped Java process.

### Pipeline

Success logs eight steps, each with elapsed ms and button percentage:

1. resolve PID
2. re-verify the target (system properties read once: Minecraft 1.8.9 on Java 8+, including Forge and third-party wrapper launch signatures; mismatch text redacts session tokens)
3. extract the embedded base64 agent into a random temp directory
4. `vm.loadAgent(path)`
5. poll the marker every 50ms for up to 15s
6. report
7. detach in `finally`
8. finalise

Typed failures: `VERSION_MISMATCH`, `NO_TOOLS_JAR`, `ATTACH_DISABLED`, `TIMEOUT`, `AGENT_ERROR`. Raw exception text is kept in the console. When the injector and the game use different Java major versions, the attach reply format can differ (Java 8 client to a Java 9+ target reports `Non-numeric value found`, a Java 17 client to a Java 8 target reports `AgentLoadException: 0`). The target still accepts the load command, so step 4 logs the cross-version reply and step 5 waits for the marker file, which reports the real result.

### Prism Launcher injection

Prism Launcher 1.8.9 uses a normal JVM, so INJECT runs the regular eight-step attach pipeline for vanilla and Forge instances, on Java 8 or Java 17. No Prism setting is changed. The injector reads `org.prismlauncher.*` system properties to identify the instance and its real 1.8.9 main class and game arguments, and finds Prism-managed Java 8 runtimes for the 32-bit restart.

### Legacy Launcher injection

Legacy Launcher 1.8.9 uses a normal JVM, so INJECT runs the regular eight-step attach pipeline for vanilla and Forge, on Java 8 or Java 17. No Legacy Launcher setting is changed. Legacy Launcher adds `-Dll.emu= net.minecraft.client.main.Main ` and an `@argfile` on Java 9+; the JVM exposes the expanded `sun.java.command`, so detection reads the normal 1.8.9 arguments. On Java 8 the injector also recognizes Legacy Launcher's `.tlauncher` game folder, its JRE path, and the compatibility brand `java-minecraft-launcher` / `1.6.84-j`. The picker shows `Legacy Launcher 1.8.9 | PID n`. The runtime search reads `%APPDATA%\.tlauncher\<branch>\Minecraft\jre`, `%APPDATA%\.tlauncher\mojang_jre`, and the `minecraft.jre.dir` / `minecraft.jre.custom.path` values in `tl.properties` and `legacy.properties`. The Legacy Launcher label stays on Java 9+ (`ll.emu`) and on standard Java 8 launches (compatibility brand), including custom game folders and Java paths. A wrapped or renamed launch without those markers can show the generic `Minecraft 1.8.9` label; live attach still works. The Legacy Launcher window JVM is skipped, even when the launcher is started with `--version 1.8.9` / `--username`.

### Lunar Client injection

Lunar disables the Attach API, so the INJECT click on a Lunar target uses a launch-argument path instead (4 steps):

1. Resolve the Lunar PID.
2. Extract the embedded agent to a stable path without spaces: `%APPDATA%\Injections\injections-agent.jar` (fallback `%PUBLIC%\Injections`, then the temp folder).
3. Stop the Lunar game and the Lunar launcher with a hidden `wscript.exe` helper (`tasklist` / `taskkill`, window style 0, so no console window can appear) and wait until they exit, so Lunar cannot overwrite its settings on exit.
4. Add `-javaagent:<agent jar>` as the first entry of `"jvmArgs"` in `%USERPROFILE%\.lunarclient\settings\launcher.json`, keep every other argument and any other agent, set `"advancedMode": true`, and keep the original file once as `launcher.json.injections.bak`. The edit is a no-op when the file already has the same agent argument.

After INJECT, start Lunar again. The agent loads through `premain`, waits for `net.minecraft.client.Minecraft` to load, installs the transformer, retransforms the target classes that are already loaded, and logs to `agent.log`. Press RIGHT SHIFT in game to open the ClickGUI. On non-Windows systems the stop step is skipped and only the settings file is updated.

## Jingle

Runtime-generated 16-bit mono 44.1kHz PCM: a four-note rising minor arpeggio on a detuned square, a sine sub an octave down, a white-noise transient on the first note, a 40ms exponential tail, under 700ms, amplitude 0.5, soft-clipped. A rising blip plays on success and a low thud on failure. Audio is played with `Clip` on a daemon thread; the line closes in `finally`, and `LineUnavailableException` is logged as a warning and swallowed.

## Console

Format: `[HH:mm:ss.SSS] [TAG] msg`. Tags: `[+]` and `[>]` green, `[i]` grey, `[!]` amber, `[x]` red, `[*]` dim. It is a `JTextPane` with a `StyledDocument`, monospace 11pt, a 5000-line ring buffer, and auto-scroll only while the caret is at the bottom. Background threads enqueue lines and the EDT flushes them line by line. In console-first mode, `Console(PrintStream)` mirrors every line plain to stdout before queuing it.

## Agent and class loading

`AgentMain.agentmain` parses options into `AgentConfig` (with module defaults), builds `AgentClassLoader` with the platform loader as parent, registers `TransformerRegistry` with `addTransformer(..., true)` **before** any retransform call, collects loaded targets through the game's loader chain, retransforms them, and writes the marker file.

`AgentMain.premain` is the `-javaagent` entry used by Lunar Client. It starts a daemon thread that waits for `net.minecraft.client.Minecraft` to appear in the loaded classes (up to 12 minutes), sleeps 750ms so early game classes finish loading, then runs the same install path and transforms all loaded targets. `TransformerRegistry.transform` first runs an allocation-free `mayPatch(className)` name gate, so the transformer never loads classes or iterators while it is registered; this avoids `ClassCircularityError` on Java 9+ (Lunar uses Java 17).

- `AgentClassLoader` delegates `net.minecraft.*`, `net.minecraftforge.*` and `com.mojang.*` to the game's loader chain. `ClickGui` therefore extends the exact `net.minecraft.client.gui.GuiScreen` class the game holds. It never defines a shadow game class.
- `ai.injections.agent.gui.*` classes are defined by `AgentClassLoader`; the jar is also appended to the system loader search so game classes resolve `Runtime` consistently.
- GUI overrides are resolved by descriptor (`drawScreen (IIF)V`, `initGui ()V`, `keyTyped (CI)V`, `mouseClicked (III)V`, `updateScreen ()V`, `doesGuiPauseGame ()Z`, `handleMouseInput ()V`), first by MCP name, then `func_` fallback, then descriptor scan. If names differ, `AgentClassLoader` adds public bridge overrides to `ClickGui`. Missing descriptors log once and degrade.
- Patches change method bodies only. `TransformerRegistry` rejects any transform that changes field or method counts. Hook calls are wrapped in `try/catch Throwable`, and every `Runtime` hook also catches `Throwable`.
- Per-class retransform failures catch `UnsupportedOperationException`, `ClassCircularityError`, `VerifyError`, `NoClassDefFoundError` (and other throwables), log, and continue.
- Re-injecting is idempotent via a static flag; modules reload from disk. Passing `uninstall=true` in the agent options removes the transformer, shuts down the runtime, and retransforms patched classes back to their original bytes.

### Module defaults

| Module | Default |
| --- | --- |
| keystrokes | on |
| fps | on |
| cps | on |
| watermark | on |
| 1.7 animations | on |
| auto sprint | off |
| perf patches | on |

Live toggle state, HUD anchors, and the ClickGUI window position persist to `%APPDATA%/Injections/modules.json` (fallback `<user.home>/Injections/modules.json`) and reload on inject.

## ClickGUI

`ClickGui extends GuiScreen` and `doesGuiPauseGame()` returns `false`, so the world keeps rendering and ticking behind it. `drawScreen` paints a dim full-screen backdrop, the 260x300 dark glass window, and then the HUD tab contents when active.

- **Header**: green `injections` wordmark, dim version, close glyph. Dragging the header moves the window, clamped to the screen; release persists it.
- **Tabs**: `MODULES` and `HUD`.
- **MODULES**: scrollable rows, name on the left, 28x12 pill toggle on the right (green on, grey off). Clicking a row toggles the module and the next frame draws the new state.
- **HUD**: lists enabled HUD modules with six-dot drag handles and coordinates. Dragging a handle moves that module's anchor live on the HUD layer inside a dashed selection box; release persists the anchor.
- **Keys**: `RIGHT SHIFT` edge-detected in `Minecraft.runTick` through `Keyboard.isKeyDown` toggles the GUI. It opens only when no other screen is up, closes when open, and never opens over chat, inventory, or a menu. `ESC` or `RIGHT SHIFT` in `keyTyped` closes back to `null`.

## Modules

- **keystrokes**: LMB/RMB above a WASD cross with SPACE below, 18px rounded cells, 1px outline, 2px gaps, labels centered in the game font. Bright fill while down (`KeyBinding.isKeyDown` / `Mouse.isButtonDown`), dim otherwise.
- **fps**: `Minecraft.getDebugFPS`, 500ms smoothing, label `fps`.
- **cps**: rolling 1000ms deque fed by `ClickHookPatch`, label `cps`.
- **watermark**: `injections` plus a dim version in the game font.
- **auto sprint**: forward > 0, food > 6, not sneaking, not already sprinting; sets sprinting true. Never overrides a held sprint or sneak binding, and does not run while a screen is open.
- **1.7 animations**: patch `ItemRenderer` for lower and slower equip, old bow draw with an arrow pulled toward the hand, old eating bob, old potion tilt, old rod cast, and the 1.7 block-hit swing while using an item. Matrix transforms are applied inside the existing per-frame push/pop; the extra arrow render has its own `try/finally` pop.
- **perf patches**: gates the GL, chunk, entity-cull, and framerate patches. Turning it off restores the original framerate limit.

## Patch map

| Patch | Target | Effect |
| --- | --- | --- |
| `HudHookPatch` | `GuiIngame.renderGameOverlay` | `Runtime.onHudRender()` at the final return, above chat |
| `KeyHookPatch` | `Minecraft.runTick` | RSHIFT edge detection + ClickGUI toggle |
| `ClickHookPatch` | `Minecraft.clickMouse` | left clicks into CPS |
| `SprintPatch` | `Minecraft.runTick` | drives the enabled-module tick (auto sprint) |
| `FrameratePatch` | `Minecraft.runGameLoop` | at returns after the frame counter block: `limitFramerate = 260`, invalidate GL cache once per frame |
| `GlStatePatch` | `org.lwjgl.opengl.GL11` | per-thread int cache in front of `glBindTexture`, `glEnable`, `glDisable`, `glBlendFunc`; early return on redundant values |
| `ChunkPatch` | `RenderChunk.rebuildChunk` | cached `EnumWorldBlockLayer.values()` array (hoisted loop bound), reusable `Tessellator` instance. `postRenderBlocks` stays untouched so it always calls `WorldRenderer.e()` and clears the building flag. |
| `EntityCullPatch` | `RenderGlobal.renderEntities` | frustum skip before `renderEntitySimple` reaches `doRender` |
| `ItemRendererPatch` | `ItemRenderer` | 1.7 animations, dispatched by name + descriptor with shape fallbacks |

## Notes

- The ClickGUI GL drawing is reflection-only (LWJGL `GL11` and the game font), because the agent compiles against JDK 8 and ASM only.
- The build uses a tiny compile-time `GuiScreen` stub generated into `build/work/stubs`; it is not part of the source tree and is never put in either jar.
- Logs from the agent go to stderr and `%APPDATA%/Injections/agent.log` (user.home fallback).
- Uninstall from an injector UI is not exposed, because the injector menu holds only the required controls. The agent accepts `uninstall=true` through its options string.
