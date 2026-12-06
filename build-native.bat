@echo off
rem Builds downloader.exe with GraalVM native-image on this machine.
rem Output: app\build\native\nativeCompile\downloader.exe
rem Paths below are specific to this machine; adjust them if tools move.

set "GRAALVM_HOME=D:\tool_dev\graalvm_nik_22.3.5\bellsoft-liberica-vm-core-openjdk17-22.3.5"
set "JAVA_HOME=%GRAALVM_HOME%"
set "PATH=%GRAALVM_HOME%\bin;%PATH%"

rem MSVC (VS2019): provides cl.exe and link.exe
call "D:\tool_dev\vs_19\VC\Auxiliary\Build\vcvars64.bat"
if errorlevel 1 exit /b 1

rem vcvars64 does not find the Windows SDK on D:, so set it by hand
set "SDK=D:\Windows Kits\10"
set "SDKVER=10.0.18362.0"
set "WindowsSdkDir=%SDK%\"
set "WindowsSDKVersion=%SDKVER%\"
set "INCLUDE=%INCLUDE%%SDK%\Include\%SDKVER%\ucrt;%SDK%\Include\%SDKVER%\um;%SDK%\Include\%SDKVER%\shared;"
set "LIB=%LIB%%SDK%\Lib\%SDKVER%\ucrt\x64;%SDK%\Lib\%SDKVER%\um\x64;"
set "PATH=%SDK%\bin\%SDKVER%\x64;%PATH%"

cd /d "%~dp0"
call "%~dp0gradlew.bat" --no-daemon :app:nativeCompile %*
exit /b %ERRORLEVEL%
