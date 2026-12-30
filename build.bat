@echo off
setlocal
cd /d "%~dp0" || exit /b 1

rem Compile Main and its dependencies, excluding demos and tests.
javac --release 17 -encoding UTF-8 -cp "gson-2.13.2.jar" -sourcepath "src;." -d build\cli src\neuroflow\Main.java
if errorlevel 1 exit /b 1

rem Include Gson classes and metadata, but keep our own manifest and entry point.
if not exist build\gson mkdir build\gson
pushd build\gson || exit /b 1
jar --extract --file "..\..\gson-2.13.2.jar" com/google/gson META-INF/maven
set "extractCode=%errorlevel%"
popd
if not "%extractCode%"=="0" exit /b 1
jar --create --file NeuroFlow.jar --main-class neuroflow.Main -C build\cli . -C build\gson com/google/gson -C build\gson META-INF/maven
if errorlevel 1 exit /b 1
echo Built NeuroFlow.jar
