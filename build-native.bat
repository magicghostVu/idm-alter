@echo off
rem Builds downloader.exe: Gradle runs on JDK 17, native-image comes from GraalVM CE 25 (NATIVE_GRAALVM).
rem Output: app\build\native\nativeCompile\downloader.exe
rem The paths are for this machine; set any of these variables before calling to override them:
rem   GRADLE_JDK   JDK 17 that runs Gradle          NATIVE_GRAALVM  GraalVM 25 that provides native-image
rem   VCVARS       vcvars64.bat of Visual Studio    WINSDK_DIR + WINSDK_VER  only if vcvars64 does not find the Windows SDK
rem                                                 (e.g. WINSDK_DIR=D:\Windows Kits\10, WINSDK_VER=10.0.18362.0)
rem A GRAALVM_HOME set in the environment is ignored on purpose (it is often a global setting for another GraalVM).
setlocal
if not defined GRADLE_JDK set "GRADLE_JDK=D:\tool_dev\graalvm_nik_22.3.5"
if not defined NATIVE_GRAALVM set "NATIVE_GRAALVM=D:\tool_dev\graalvm-community-openjdk-25.0.2+10.1"
set "GRAALVM_HOME=%NATIVE_GRAALVM%"
if not defined VCVARS set "VCVARS=D:\app_dev\vs2026\VC\Auxiliary\Build\vcvars64.bat"
set "JAVA_HOME=%GRADLE_JDK%"
set "PATH=%JAVA_HOME%\bin;%PATH%"

rem MSVC: provides cl.exe and link.exe
call "%VCVARS%"
if errorlevel 1 exit /b 1

if defined WINSDK_DIR if defined WINSDK_VER call :sdk

cd /d "%~dp0"
call "%~dp0gradlew.bat" --no-daemon :app:nativeCompile %*
exit /b %ERRORLEVEL%

:sdk
set "WindowsSdkDir=%WINSDK_DIR%\"
set "WindowsSDKVersion=%WINSDK_VER%\"
set "INCLUDE=%INCLUDE%%WINSDK_DIR%\Include\%WINSDK_VER%\ucrt;%WINSDK_DIR%\Include\%WINSDK_VER%\um;%WINSDK_DIR%\Include\%WINSDK_VER%\shared;"
set "LIB=%LIB%%WINSDK_DIR%\Lib\%WINSDK_VER%\ucrt\x64;%WINSDK_DIR%\Lib\%WINSDK_VER%\um\x64;"
set "PATH=%WINSDK_DIR%\bin\%WINSDK_VER%\x64;%PATH%"
exit /b 0
