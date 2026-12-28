# Injections

Injections is a small external overlay client for Minecraft 1.8.9 on Java 8 or newer. It supports vanilla, Forge, Prism Launcher (vanilla and Forge), Legacy Launcher, and Lunar Client. It is open source under the MIT License.

## Download

- **[Injections.jar v1.2.0](https://github.com/ashgreydeck1130-glitch/injections/releases/download/v1.2.0/Injections.jar)**
- How to inject: [`HOW-TO-INJECT.txt`](HOW-TO-INJECT.txt)
- Source archive: [`Injections-1.2.0-source.tar.gz`](https://github.com/ashgreydeck1130-glitch/injections/releases/download/v1.2.0/Injections-1.2.0-source.tar.gz)
- File: `Injections.jar`
- Size: 660,490 bytes (645 KB)
- SHA-256: `09a1d51d461ad4619882b92abfbc5ac921b1bc560fd09e22f05619e1903cec1f`

## Run

1. Start Minecraft 1.8.9 (vanilla, Forge, Prism Launcher, Legacy Launcher, or Lunar Client).
2. Open a terminal in the folder that holds `Injections.jar`.
3. Run `java -jar Injections.jar`.
4. The loader scans for Minecraft 1.8.9 and injects it. Without a terminal, pick the target in the window and press **INJECT**.
5. Press **RIGHT SHIFT** in game to open or close the ClickGUI.

Legacy Launcher 1.8.9 attaches live and shows as `Legacy Launcher 1.8.9 | PID n` on Java 8 and Java 9+; a wrapped or renamed launch can show as `Minecraft 1.8.9 | PID n`, and live attach still works. The Legacy Launcher window itself is skipped and not listed.

For Lunar Client, the injector adds the agent to Lunar's launch settings. Start Lunar again after INJECT.

Read [`HOW-TO-INJECT.txt`](HOW-TO-INJECT.txt) for the full steps.

## Build from source

You need JDK 8 (`JAVA_HOME` set) and internet access for the first ASM download.

Windows:

```bat
build.bat
```

Linux, macOS, or Git Bash:

```bash
JAVA_HOME=/path/to/jdk8 ./build.sh
```

The build writes `build/Injections.jar` and `build/agent.jar`. Read [docs/README.md](docs/README.md) for the full technical guide.

## Project layout

- `injector/` — console-first loader, injector window, and launch support
- `agent/` — in-game agent, ClickGUI, HUD modules, render helpers, and patches
- `build.sh`, `build.bat` — build scripts
- `docs/README.md` — full technical documentation

## What it includes

- Console-first loader and frameless injector window
- ClickGUI with MODULES and HUD tabs
- HUD modules: keystrokes, FPS, CPS, watermark
- Auto sprint
- 1.7 animations
- Performance patches: GL state cache, chunk rebuild, entity cull, framerate limit

## Verify the file

Linux:

```bash
sha256sum Injections.jar
```

Windows:

```bat
certutil -hashfile Injections.jar SHA256
```

The hash must be `09a1d51d461ad4619882b92abfbc5ac921b1bc560fd09e22f05619e1903cec1f`.

## License

MIT License. See [LICENSE](LICENSE).
