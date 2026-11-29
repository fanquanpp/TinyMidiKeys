@echo off
set "JAVA_HOME=C:\Atian\JavaJDK\JDK17"
cd /d "%~dp0.."
call "C:\Users\fanqu\Desktop\MIDI\.toolchain\gradle\gradle-8.9\bin\gradle.bat" %*
