@echo off
setlocal
cd /d "%~dp0" || exit /b 1
call build.bat
if errorlevel 1 exit /b 1
javac --release 17 -encoding UTF-8 -cp NeuroFlow.jar -d out\cli-test tests\CliTest.java
if errorlevel 1 exit /b 1
java -cp "out\cli-test;NeuroFlow.jar" CliTest
exit /b %errorlevel%
