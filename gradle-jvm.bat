@echo off
rem Runs the Gradle wrapper on a GraalVM/JDK 17. Gradle 8.13 cannot run on JDK 25 (its Kotlin DSL compiler fails with
rem "What went wrong: 25.0.2"); Gradle 9.1+ can, but it breaks the pinned Kotlin Gradle plugin 1.8.10.
rem native-image from GraalVM 25 is used only by build-native.bat.
rem The paths are for this machine; set GRADLE_JDK before calling to use another JDK 17.
setlocal
if not defined GRADLE_JDK set "GRADLE_JDK=D:\tool_dev\graalvm_nik_22.3.5"
set "JAVA_HOME=%GRADLE_JDK%"
rem the agent run (-Pagent :app:run) looks for the agent in GRAALVM_HOME: keep it on the JDK 17 the app runs on
set "GRAALVM_HOME=%GRADLE_JDK%"
set "PATH=%JAVA_HOME%\bin;%PATH%"
cd /d "%~dp0"
call "%~dp0gradlew.bat" %*
exit /b %ERRORLEVEL%
