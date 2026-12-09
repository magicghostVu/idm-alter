@echo off
rem Runs the Gradle wrapper (Gradle 9.1) on GraalVM CE 25, the JDK that tests, :app:run and the agent run on.
rem Gradle 8.13 cannot run on JDK 25; Gradle 9.1+ can but needs Kotlin 2.x (see CLAUDE.md).
rem The path is for this machine; set GRAALVM25 before calling to use another GraalVM 25.
setlocal
if not defined GRAALVM25 set "GRAALVM25=D:\tool_dev\graalvm-community-openjdk-25.0.2+10.1"
set "JAVA_HOME=%GRAALVM25%"
rem the agent run (-Pagent :app:run) and native-image look for GraalVM in GRAALVM_HOME; a global one is ignored on purpose
set "GRAALVM_HOME=%GRAALVM25%"
set "PATH=%JAVA_HOME%\bin;%PATH%"
cd /d "%~dp0"
call "%~dp0gradlew.bat" %*
exit /b %ERRORLEVEL%
