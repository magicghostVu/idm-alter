@echo off
rem Builds downloader.exe with GraalVM CE 25: Gradle and native-image both come from GRAALVM25.
rem Output: app\build\native\nativeCompile\downloader.exe
rem The paths are for this machine; set any of these variables before calling to override them:
rem   GRAALVM25    GraalVM 25 (runs Gradle, provides native-image)
rem   VCVARS       vcvars64.bat of Visual Studio
rem   WINSDK_DIR + WINSDK_VER  only if vcvars64 does not find the Windows SDK
rem                (e.g. WINSDK_DIR=D:\Windows Kits\10, WINSDK_VER=10.0.18362.0)
rem A GRAALVM_HOME set in the environment is ignored on purpose (it is often a global setting for another GraalVM).
setlocal
if not defined GRAALVM25 set "GRAALVM25=D:\tool_dev\graalvm-community-openjdk-25.0.2+10.1"
if not defined VCVARS set "VCVARS=D:\app_dev\vs2026\VC\Auxiliary\Build\vcvars64.bat"
set "JAVA_HOME=%GRAALVM25%"
set "GRAALVM_HOME=%GRAALVM25%"
set "PATH=%JAVA_HOME%\bin;%PATH%"

rem MSVC: provides cl.exe and link.exe
call "%VCVARS%"
if errorlevel 1 exit /b 1

if defined WINSDK_DIR if defined WINSDK_VER call :sdk

rem Exe icon: app.rc -> app.res, linked into the exe by native-image (-H:NativeLinkerOption in app\build.gradle.kts, only if app.res exists).
rem rc.exe comes from the Windows SDK that vcvars64 put on PATH; it resolves the icon path from the current folder.
if not exist "%~dp0app\build" mkdir "%~dp0app\build"
pushd "%~dp0app\script"
rc /nologo /fo "%~dp0app\build\app.res" app.rc
if errorlevel 1 ( popd & exit /b 1 )
popd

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
