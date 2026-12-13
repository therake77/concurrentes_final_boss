@echo off
rem Agente de despliegue de esta PC (Windows).
rem   agente.bat [config\agente-pcN.properties]      por omision: config\agente-local.properties
cd /d "%~dp0"
if not exist build\classes call compilar.bat
if errorlevel 1 exit /b 1
set CONFIG=%1
if "%CONFIG%"=="" set CONFIG=config/agente-local.properties
java -cp build\classes consola.agente.AgenteMain --config %CONFIG%
