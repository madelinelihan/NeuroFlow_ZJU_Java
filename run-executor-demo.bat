@echo off
setlocal
cd /d "%~dp0"
javac --release 17 -encoding UTF-8 -cp "gson-2.13.2.jar" -sourcepath "src;." -d out src\neuroflow\demo\GraphExecutorDemo.java
if errorlevel 1 exit /b 1
java -cp "out;gson-2.13.2.jar" neuroflow.demo.GraphExecutorDemo %*
exit /b %errorlevel%
