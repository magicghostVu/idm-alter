@echo off
rem Runs the Gradle wrapper on the GraalVM JDK 17 (the only JDK this project builds with).
set "GRAALVM_HOME=D:\tool_dev\graalvm_nik_22.3.5\bellsoft-liberica-vm-core-openjdk17-22.3.5"
set "JAVA_HOME=%GRAALVM_HOME%"
set "PATH=%GRAALVM_HOME%\bin;%PATH%"
cd /d "%~dp0"
call "%~dp0gradlew.bat" %*
exit /b %ERRORLEVEL%
