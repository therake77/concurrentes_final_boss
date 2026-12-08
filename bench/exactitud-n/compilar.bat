@echo off
rem Compila la medicion de exactitud contra n en Windows (JDK 17+). Salida en build\.
rem Uso: compilar.bat            compila
rem      compilar.bat pruebas    compila y corre las pruebas
cd /d "%~dp0"
if exist build rmdir /s /q build
mkdir build
javac --release 17 -Xlint:all -Werror -encoding UTF-8 -d build src\exactitudn\*.java pruebas\exactitudn\*.java || exit /b 1
echo compilado en build\
if "%1"=="pruebas" java -cp build exactitudn.Pruebas
