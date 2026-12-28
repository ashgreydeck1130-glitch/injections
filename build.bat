@echo off
setlocal EnableExtensions EnableDelayedExpansion

set "ROOT=%~dp0"
cd /d "%ROOT%"
set "BUILD=%ROOT%build"
set "WORK=%BUILD%\work"
set "DEPS=%WORK%\deps"
set "ASM_VERSION=9.6"
set "ASM_JAR=%DEPS%\asm-%ASM_VERSION%.jar"
set "ASM_TREE_JAR=%DEPS%\asm-tree-%ASM_VERSION%.jar"

if not defined JAVA_HOME (
  echo build failed: JAVA_HOME is not set. Point it at a JDK 8.
  exit /b 1
)
set "JAVAC=%JAVA_HOME%\bin\javac.exe"
set "JAVA=%JAVA_HOME%\bin\java.exe"
set "JAR=%JAVA_HOME%\bin\jar.exe"
set "TOOLS_JAR=%JAVA_HOME%\lib\tools.jar"
if not exist "%JAVAC%" (
  echo build failed: javac not found under %JAVA_HOME%
  exit /b 1
)
if not exist "%TOOLS_JAR%" (
  echo build failed: JDK 8 tools.jar not found at %TOOLS_JAR%
  exit /b 1
)
"%JAVA%" -version 2>&1 | findstr /C:"1.8." >nul
if errorlevel 1 (
  echo build failed: JDK 8 required
  exit /b 1
)

if exist "%WORK%\classes" rmdir /s /q "%WORK%\classes"
if exist "%WORK%\stage" rmdir /s /q "%WORK%\stage"
if exist "%WORK%\stubs" rmdir /s /q "%WORK%\stubs"
if exist "%WORK%\manifests" rmdir /s /q "%WORK%\manifests"
if exist "%WORK%\sources" rmdir /s /q "%WORK%\sources"
mkdir "%DEPS%" 2>nul
mkdir "%WORK%\classes\agent" 2>nul
mkdir "%WORK%\classes\injector" 2>nul
mkdir "%WORK%\classes\stubs" 2>nul
mkdir "%WORK%\stage" 2>nul
mkdir "%WORK%\stubs\net\minecraft\client\gui" 2>nul
mkdir "%WORK%\manifests" 2>nul
mkdir "%WORK%\sources" 2>nul
mkdir "%BUILD%" 2>nul

if not exist "%ASM_JAR%" (
  echo downloading asm-%ASM_VERSION%.jar ...
  powershell -NoProfile -ExecutionPolicy Bypass -Command "try { Invoke-WebRequest -UseBasicParsing -Uri 'https://repo1.maven.org/maven2/org/ow2/asm/asm/%ASM_VERSION%/asm-%ASM_VERSION%.jar' -OutFile '%ASM_JAR%' } catch { exit 1 }"
  if errorlevel 1 goto :failed
)
if not exist "%ASM_TREE_JAR%" (
  echo downloading asm-tree-%ASM_VERSION%.jar ...
  powershell -NoProfile -ExecutionPolicy Bypass -Command "try { Invoke-WebRequest -UseBasicParsing -Uri 'https://repo1.maven.org/maven2/org/ow2/asm/asm-tree/%ASM_VERSION%/asm-tree-%ASM_VERSION%.jar' -OutFile '%ASM_TREE_JAR%' } catch { exit 1 }"
  if errorlevel 1 goto :failed
)

> "%WORK%\stubs\net\minecraft\client\gui\GuiScreen.java" (
  echo package net.minecraft.client.gui;
  echo.
  echo public class GuiScreen {
  echo     public void initGui^(^) { }
  echo     public void drawScreen^(int mouseX, int mouseY, float partialTicks^) { }
  echo     public void keyTyped^(char typedChar, int keyCode^) { }
  echo     public void mouseClicked^(int mouseX, int mouseY, int mouseButton^) { }
  echo     public void updateScreen^(^) { }
  echo     public void handleMouseInput^(^) { }
  echo     public boolean doesGuiPauseGame^(^) { return true; }
  echo }
)
"%JAVAC%" -source 8 -target 8 -encoding UTF-8 -Xlint:none -d "%WORK%\classes\stubs" "%WORK%\stubs\net\minecraft\client\gui\GuiScreen.java"
if errorlevel 1 goto :failed

dir /s /b "%ROOT%agent\src\main\java\*.java" > "%WORK%\sources\agent.txt"
"%JAVAC%" -source 8 -target 8 -encoding UTF-8 -Xlint:none -cp "%WORK%\classes\stubs;%ASM_JAR%;%ASM_TREE_JAR%" -d "%WORK%\classes\agent" @"%WORK%\sources\agent.txt"
if errorlevel 1 goto :failed

"%JAVA%" -cp "%WORK%\classes\agent;%ASM_JAR%;%ASM_TREE_JAR%" ai.injections.agent.AgentMain --relocate "%WORK%\stage" "%WORK%\classes\agent" "%ASM_JAR%" "%ASM_TREE_JAR%"
if errorlevel 1 goto :failed

(
  echo Manifest-Version: 1.0
  echo Main-Class: ai.injections.agent.AgentMain
  echo Agent-Class: ai.injections.agent.AgentMain
  echo Premain-Class: ai.injections.agent.AgentMain
  echo Can-Redefine-Classes: true
  echo Can-Retransform-Classes: true
) > "%WORK%\manifests\agent.mf"
"%JAR%" cfm "%BUILD%\agent.jar" "%WORK%\manifests\agent.mf" -C "%WORK%\stage" .
if errorlevel 1 goto :failed

"%JAVA%" -cp "%WORK%\classes\agent;%ASM_JAR%;%ASM_TREE_JAR%" ai.injections.agent.AgentMain --base64 "%BUILD%\agent.jar" "%WORK%\agent.b64"
if errorlevel 1 goto :failed
mkdir "%WORK%\classes\injector\ai\injections" 2>nul
copy /y "%WORK%\agent.b64" "%WORK%\classes\injector\ai\injections\agent.b64" >nul

dir /s /b "%ROOT%injector\src\main\java\*.java" > "%WORK%\sources\injector.txt"
"%JAVAC%" -source 8 -target 8 -encoding UTF-8 -Xlint:none -cp "%TOOLS_JAR%" -d "%WORK%\classes\injector" @"%WORK%\sources\injector.txt"
if errorlevel 1 goto :failed
copy /y "%WORK%\agent.b64" "%WORK%\classes\injector\ai\injections\agent.b64" >nul

rem Bundle the JDK 8 Attach API (classes + native library) so detection also works
rem when Injections.jar is started with a plain JRE that has no tools.jar.
set "ATTACH=%WORK%\attach"
if exist "%ATTACH%" rmdir /s /q "%ATTACH%"
mkdir "%ATTACH%\base" 2>nul
pushd "%ATTACH%\base"
"%JAR%" xf "%TOOLS_JAR%" com/sun/tools/attach sun/tools/attach sun/jvmstat
if errorlevel 1 (
  popd
  goto :failed
)
popd
xcopy /E /I /Y "%ATTACH%\base\com" "%WORK%\classes\injector\com" >nul
xcopy /E /I /Y "%ATTACH%\base\sun" "%WORK%\classes\injector\sun" >nul
set "WINX64_ZIP=%DEPS%\win-jdk8-x64.zip"
set "WINX86_ZIP=%DEPS%\win-jdk8-x86.zip"
if not exist "%WINX64_ZIP%" (
  echo downloading win-jdk8-x64.zip ...
  powershell -NoProfile -ExecutionPolicy Bypass -Command "try { Invoke-WebRequest -UseBasicParsing -Uri 'https://api.adoptium.net/v3/binary/latest/8/ga/windows/x64/jdk/hotspot/normal/eclipse' -OutFile '%WINX64_ZIP%' } catch { exit 1 }"
  if errorlevel 1 goto :failed
)
if not exist "%WINX86_ZIP%" (
  echo downloading win-jdk8-x86.zip ...
  powershell -NoProfile -ExecutionPolicy Bypass -Command "try { Invoke-WebRequest -UseBasicParsing -Uri 'https://api.adoptium.net/v3/binary/latest/8/ga/windows/x86/jdk/hotspot/normal/eclipse' -OutFile '%WINX86_ZIP%' } catch { exit 1 }"
  if errorlevel 1 goto :failed
)
mkdir "%ATTACH%\winx64" 2>nul
mkdir "%ATTACH%\winx86" 2>nul
set "WIN_EXTRACT=Add-Type -AssemblyName System.IO.Compression.FileSystem; $z=[System.IO.Compression.ZipFile]::OpenRead($env:INJ_ZIP); foreach($e in $z.Entries){ if($e.FullName -match '/jre/bin/(attach|vcruntime140)\.dll$'){ [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, (Join-Path $env:INJ_OUT $e.Name), $true) } }; $z.Dispose()"
set "INJ_ZIP=%WINX64_ZIP%"
set "INJ_OUT=%ATTACH%\winx64"
powershell -NoProfile -ExecutionPolicy Bypass -Command "%WIN_EXTRACT%"
if errorlevel 1 goto :failed
set "INJ_ZIP=%WINX86_ZIP%"
set "INJ_OUT=%ATTACH%\winx86"
powershell -NoProfile -ExecutionPolicy Bypass -Command "%WIN_EXTRACT%"
if errorlevel 1 goto :failed
mkdir "%WORK%\classes\injector\ai\injections\native\win-x64" 2>nul
mkdir "%WORK%\classes\injector\ai\injections\native\win-x86" 2>nul
if not exist "%ATTACH%\winx64\attach.dll" (
  echo build failed: attach.dll missing from win-jdk8-x64.zip
  goto :failed
)
if not exist "%ATTACH%\winx86\attach.dll" (
  echo build failed: attach.dll missing from win-jdk8-x86.zip
  goto :failed
)
copy /y "%ATTACH%\winx64\attach.dll" "%WORK%\classes\injector\ai\injections\native\win-x64\attach.dll" >nul
if exist "%ATTACH%\winx64\vcruntime140.dll" copy /y "%ATTACH%\winx64\vcruntime140.dll" "%WORK%\classes\injector\ai\injections\native\win-x64\vcruntime140.dll" >nul
copy /y "%ATTACH%\winx86\attach.dll" "%WORK%\classes\injector\ai\injections\native\win-x86\attach.dll" >nul
if exist "%ATTACH%\winx86\vcruntime140.dll" copy /y "%ATTACH%\winx86\vcruntime140.dll" "%WORK%\classes\injector\ai\injections\native\win-x86\vcruntime140.dll" >nul
mkdir "%WORK%\classes\injector\META-INF\services" 2>nul
> "%WORK%\classes\injector\META-INF\services\com.sun.tools.attach.spi.AttachProvider" echo ai.injections.core.Attacher$PlatformProvider

(
  echo Manifest-Version: 1.0
  echo Main-Class: ai.injections.Main
) > "%WORK%\manifests\injector.mf"
"%JAR%" cfm "%BUILD%\Injections.jar" "%WORK%\manifests\injector.mf" -C "%WORK%\classes\injector" .
if errorlevel 1 goto :failed

for %%F in ("%BUILD%\agent.jar") do set "AGENT_SIZE=%%~zF"
for %%F in ("%BUILD%\Injections.jar") do set "INJ_SIZE=%%~zF"
echo.
echo agent:    %BUILD%\agent.jar  (%AGENT_SIZE% bytes)
echo injector: %BUILD%\Injections.jar  (%INJ_SIZE% bytes)
exit /b 0

:failed
echo build failed
exit /b 1
