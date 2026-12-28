#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

BUILD="$ROOT/build"
WORK="$BUILD/work"
DEPS="$WORK/deps"
ASM_VERSION="9.6"
ASM_JAR="$DEPS/asm-$ASM_VERSION.jar"
ASM_TREE_JAR="$DEPS/asm-tree-$ASM_VERSION.jar"

fail() { echo "build failed: $*" >&2; exit 1; }

# Locate a JDK 8 (javac, java, jar and lib/tools.jar).
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
  JDK="$JAVA_HOME"
else
  JAVAC_BIN="$(command -v javac || true)"
  [ -n "$JAVAC_BIN" ] || fail "javac not found; set JAVA_HOME to a JDK 8"
  JAVAC_REAL="$(readlink -f "$JAVAC_BIN" 2>/dev/null || echo "$JAVAC_BIN")"
  JDK="$(cd "$(dirname "$JAVAC_REAL")/.." && pwd)"
fi
JAVAC="$JDK/bin/javac"
JAVA="$JDK/bin/java"
JAR="$JDK/bin/jar"
TOOLS_JAR="$JDK/lib/tools.jar"
if [ ! -f "$TOOLS_JAR" ]; then
  fail "JDK 8 tools.jar not found at $TOOLS_JAR (Attach API requires JDK 8)"
fi
"$JAVA" -version 2>&1 | grep -q '1\.8\.' || fail "JDK 8 required (found $("$JAVA" -version 2>&1 | head -1))"

rm -rf "$WORK/classes" "$WORK/stage" "$WORK/stubs" "$WORK/manifests" "$WORK/sources"
mkdir -p "$DEPS" "$WORK/classes/agent" "$WORK/classes/injector" "$WORK/classes/stubs" "$WORK/stage" \
         "$WORK/stubs/net/minecraft/client/gui" "$WORK/manifests" "$WORK/sources" "$BUILD"

download() {
  url="$1"; dest="$2"
  if [ -f "$dest" ]; then return 0; fi
  echo "downloading $(basename "$dest") ..."
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL -o "$dest.tmp" "$url" || fail "download failed: $url"
  elif command -v wget >/dev/null 2>&1; then
    wget -q -O "$dest.tmp" "$url" || fail "download failed: $url"
  else
    fail "curl or wget required to fetch ASM $ASM_VERSION"
  fi
  mv "$dest.tmp" "$dest"
}
download "https://repo1.maven.org/maven2/org/ow2/asm/asm/$ASM_VERSION/asm-$ASM_VERSION.jar" "$ASM_JAR"
download "https://repo1.maven.org/maven2/org/ow2/asm/asm-tree/$ASM_VERSION/asm-tree-$ASM_VERSION.jar" "$ASM_TREE_JAR"
unzip_to() {
  zipfile="$1"; dest="$2"; shift 2
  mkdir -p "$dest"
  if ! command -v unzip >/dev/null 2>&1; then
    fail "unzip is required to read $(basename "$zipfile")"
  fi
  unzip -q -o -j "$zipfile" "$@" -d "$dest" || fail "could not extract $(basename "$zipfile")"
}

# Compile-time GuiScreen stub. It is never packaged; ClickGui is linked to the game's real class at runtime.
cat > "$WORK/stubs/net/minecraft/client/gui/GuiScreen.java" <<'STUB'
package net.minecraft.client.gui;

public class GuiScreen {
    public void initGui() { }
    public void drawScreen(int mouseX, int mouseY, float partialTicks) { }
    public void keyTyped(char typedChar, int keyCode) { }
    public void mouseClicked(int mouseX, int mouseY, int mouseButton) { }
    public void updateScreen() { }
    public void handleMouseInput() { }
    public boolean doesGuiPauseGame() { return true; }
}
STUB
"$JAVAC" -source 8 -target 8 -encoding UTF-8 -Xlint:none -d "$WORK/classes/stubs" \
  "$WORK/stubs/net/minecraft/client/gui/GuiScreen.java"

# Compile the agent against ASM 9.6 and the compile-only GuiScreen stub.
find "$ROOT/agent/src/main/java" -name '*.java' | sort > "$WORK/sources/agent.txt"
"$JAVAC" -source 8 -target 8 -encoding UTF-8 -Xlint:none \
  -cp "$WORK/classes/stubs:$ASM_JAR:$ASM_TREE_JAR" \
  -d "$WORK/classes/agent" @"$WORK/sources/agent.txt"

# Shade ASM 9.6: relocate org.objectweb.asm to ai.injections.agent.shade.asm and bundle both ASM jars.
"$JAVA" -cp "$WORK/classes/agent:$ASM_JAR:$ASM_TREE_JAR" ai.injections.agent.AgentMain \
  --relocate "$WORK/stage" "$WORK/classes/agent" "$ASM_JAR" "$ASM_TREE_JAR"

cat > "$WORK/manifests/agent.mf" <<'MF'
Manifest-Version: 1.0
Main-Class: ai.injections.agent.AgentMain
Agent-Class: ai.injections.agent.AgentMain
Premain-Class: ai.injections.agent.AgentMain
Can-Redefine-Classes: true
Can-Retransform-Classes: true
MF
"$JAR" cfm "$BUILD/agent.jar" "$WORK/manifests/agent.mf" -C "$WORK/stage" .

# Base64 the shaded agent and embed it as an injector resource.
"$JAVA" -cp "$WORK/classes/agent:$ASM_JAR:$ASM_TREE_JAR" ai.injections.agent.AgentMain \
  --base64 "$BUILD/agent.jar" "$WORK/agent.b64"
mkdir -p "$WORK/classes/injector/ai/injections"
cp "$WORK/agent.b64" "$WORK/classes/injector/ai/injections/agent.b64"

# Compile the injector with tools.jar on the classpath.
find "$ROOT/injector/src/main/java" -name '*.java' | sort > "$WORK/sources/injector.txt"
"$JAVAC" -source 8 -target 8 -encoding UTF-8 -Xlint:none \
  -cp "$TOOLS_JAR" -d "$WORK/classes/injector" @"$WORK/sources/injector.txt"
cp "$WORK/agent.b64" "$WORK/classes/injector/ai/injections/agent.b64"

# Bundle the JDK 8 Attach API (classes + native library) so detection also works when
# Injections.jar is started with a plain JRE that has no tools.jar.
ATTACH="$WORK/attach"
rm -rf "$ATTACH"
mkdir -p "$ATTACH/base" "$ATTACH/winclasses"
(cd "$ATTACH/base" && "$JAR" xf "$TOOLS_JAR" com/sun/tools/attach sun/tools/attach sun/jvmstat) \
  || fail "could not extract Attach API classes from tools.jar"
# Take the Windows provider classes, attach.dll and vcruntime140.dll from Windows JDK 8 zips
# (cached under build/work/deps). Both architectures are bundled so the JAR works with
# 32-bit and 64-bit Java 8, no matter which architecture built it.
download "https://api.adoptium.net/v3/binary/latest/8/ga/windows/x64/jdk/hotspot/normal/eclipse" "$DEPS/win-jdk8-x64.zip"
unzip_to "$DEPS/win-jdk8-x64.zip" "$ATTACH/winx64" "*/lib/tools.jar" "*/jre/bin/attach.dll" "*/jre/bin/vcruntime140.dll"
WIN_TOOLS="$ATTACH/winx64/tools.jar"
WIN_DLL_X64="$ATTACH/winx64/attach.dll"
WIN_VCR_X64="$ATTACH/winx64/vcruntime140.dll"
download "https://api.adoptium.net/v3/binary/latest/8/ga/windows/x86/jdk/hotspot/normal/eclipse" "$DEPS/win-jdk8-x86.zip"
unzip_to "$DEPS/win-jdk8-x86.zip" "$ATTACH/winx86" "*/jre/bin/attach.dll" "*/jre/bin/vcruntime140.dll"
WIN_DLL_X86="$ATTACH/winx86/attach.dll"
WIN_VCR_X86="$ATTACH/winx86/vcruntime140.dll"
(cd "$ATTACH/winclasses" && "$JAR" xf "$WIN_TOOLS" sun/tools/attach) \
  || fail "could not extract Windows Attach API classes"
cp -R "$ATTACH/base/." "$WORK/classes/injector/"
mkdir -p "$WORK/classes/injector/sun/tools/attach"
cp "$ATTACH/winclasses/sun/tools/attach/"Windows*.class "$WORK/classes/injector/sun/tools/attach/" \
  || fail "Windows Attach API classes missing"
mkdir -p "$WORK/classes/injector/ai/injections/native/win-x64" \
         "$WORK/classes/injector/ai/injections/native/win-x86" \
         "$WORK/classes/injector/ai/injections/native/linux-x64" \
         "$WORK/classes/injector/META-INF/services"
if [ -f "$WIN_DLL_X64" ]; then
  cp "$WIN_DLL_X64" "$WORK/classes/injector/ai/injections/native/win-x64/attach.dll"
fi
if [ -f "$WIN_VCR_X64" ]; then
  cp "$WIN_VCR_X64" "$WORK/classes/injector/ai/injections/native/win-x64/vcruntime140.dll"
fi
if [ -f "$WIN_DLL_X86" ]; then
  cp "$WIN_DLL_X86" "$WORK/classes/injector/ai/injections/native/win-x86/attach.dll"
fi
if [ -f "$WIN_VCR_X86" ]; then
  cp "$WIN_VCR_X86" "$WORK/classes/injector/ai/injections/native/win-x86/vcruntime140.dll"
fi
if [ -f "$JDK/jre/lib/amd64/libattach.so" ]; then
  cp "$JDK/jre/lib/amd64/libattach.so" "$WORK/classes/injector/ai/injections/native/linux-x64/libattach.so"
fi
printf 'ai.injections.core.Attacher$PlatformProvider\n' \
  > "$WORK/classes/injector/META-INF/services/com.sun.tools.attach.spi.AttachProvider"

cat > "$WORK/manifests/injector.mf" <<'MF'
Manifest-Version: 1.0
Main-Class: ai.injections.Main
MF
"$JAR" cfm "$BUILD/Injections.jar" "$WORK/manifests/injector.mf" -C "$WORK/classes/injector" .

echo ""
echo "agent:    $BUILD/agent.jar  ($(wc -c < "$BUILD/agent.jar" | tr -d ' ') bytes)"
echo "injector: $BUILD/Injections.jar  ($(wc -c < "$BUILD/Injections.jar" | tr -d ' ') bytes)"
