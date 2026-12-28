# Injections

Injections is a small external overlay client for Minecraft 1.8.9 on Java 8 or newer. It supports vanilla, Forge, Prism Launcher (vanilla and Forge), and Lunar Client.

## Download

- **[Injections.jar v1.2.0](https://github.com/ashgreydeck1130-glitch/injections/releases/download/v1.2.0/Injections.jar)**
- File: `Injections.jar`
- Size: 659,688 bytes (644 KB)
- SHA-256: `78edc9910ce8a58c940b37985639082564ac49151e2c92f1eb60e9a8acdda4a0`
- Website: [injections-download-bs0rmo.freebuff.site](https://injections-download-bs0rmo.freebuff.site)

## Run

1. Start Minecraft 1.8.9 (vanilla, Forge, Prism Launcher, or Lunar Client).
2. Open a terminal in the folder that holds `Injections.jar`.
3. Run `java -jar Injections.jar`.
4. The loader scans for Minecraft 1.8.9 and injects it. Without a terminal, pick the target in the window and press **INJECT**.
5. Press **RIGHT SHIFT** in game to open or close the ClickGUI.

For Lunar Client, the injector adds the agent to Lunar's launch settings. Start Lunar again after INJECT.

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

The hash must be `78edc9910ce8a58c940b37985639082564ac49151e2c92f1eb60e9a8acdda4a0`.

## Build from source

The source and build scripts are in the Freebuff workspace. To build:

```bash
JAVA_HOME=/path/to/jdk8 ./build.sh
```

`build.bat` does the same on Windows. The build needs JDK 8 and internet access for the first ASM download.
