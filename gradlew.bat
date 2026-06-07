@echo off
setlocal
set GRADLE_VERSION=9.2.0
set GRADLE_DIR=%USERPROFILE%\.gradle\maikura-gradle-%GRADLE_VERSION%
set GRADLE_BIN=%GRADLE_DIR%\gradle-%GRADLE_VERSION%\bin\gradle.bat
if not exist "%GRADLE_BIN%" (
  echo Downloading Gradle %GRADLE_VERSION% directly...
  powershell -NoProfile -ExecutionPolicy Bypass -Command "$ErrorActionPreference='Stop'; $url='https://services.gradle.org/distributions/gradle-%GRADLE_VERSION%-bin.zip'; $dir='%GRADLE_DIR%'; $zip=Join-Path $dir 'gradle.zip'; New-Item -ItemType Directory -Force -Path $dir | Out-Null; Invoke-WebRequest -Uri $url -OutFile $zip; Expand-Archive -Force $zip $dir; Remove-Item $zip"
)
"%GRADLE_BIN%" %*
