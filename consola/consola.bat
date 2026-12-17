@echo off
rem Consola de despliegue (Windows): una sola aplicacion; en su ventana se elige Lider o Suplente.
rem   consola\consola.bat [archivo-de-red]     (por omision config\cluster.properties)
cd /d "%~dp0"
if not exist build\classes call compilar.bat
if errorlevel 1 exit /b 1
cd ..
java -cp consola\build\classes consola.app.App %*
