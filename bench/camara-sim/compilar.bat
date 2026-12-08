@echo off
rem Compila el simulador de camaras IP en Windows (JDK 17+). Salida en build\.
cd /d "%~dp0"
if not exist build mkdir build
javac --release 17 -Xlint:all -encoding UTF-8 -d build src\camarasim\CamaraSim.java src\camarasim\ServidorMjpeg.java || exit /b 1
echo compilado en build\
