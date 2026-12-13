@echo off
rem Consola central (Windows).
rem   consola.bat gui [--despliegue config\despliegue-local.properties]
rem   consola.bat cli arrancar config\despliegue-local.properties
rem   consola.bat cli estado ^| matar-lider ^| detener-todo ...   (ver LEEME.md)
cd /d "%~dp0"
if not exist build\classes call compilar.bat
if errorlevel 1 exit /b 1
java -cp build\classes consola.central.ConsolaMain %*
