@echo off
setlocal
rem Usage: render-dot.bat [report directory]. The default is results beside this script.
set "reports=%~1"
if not defined reports set "reports=%~dp0results"
if not exist "%reports%\*.dot" (
    echo ERROR: No DOT files in "%reports%" 1>&2
    exit /b 1
)
where.exe dot.exe >nul 2>&1
if errorlevel 1 (
    echo ERROR: Graphviz dot.exe is missing from PATH. The DOT files are ready to render. 1>&2
    exit /b 1
)
for %%F in ("%reports%\*.dot") do (
    dot.exe -Tsvg "%%~fF" -o "%%~dpnF.svg"
    if errorlevel 1 exit /b 1
    echo SVG: "%%~dpnF.svg"
)
exit /b 0
