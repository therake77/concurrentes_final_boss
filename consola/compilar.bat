@echo off
rem Compila la consola y los agentes (solo JDK 17+). Salida en build\.
rem   compilar.bat          compila a build\classes
rem   compilar.bat test     compila y corre las pruebas unitarias
setlocal
cd /d "%~dp0"
if not exist build\classes mkdir build\classes
if not exist build\test-classes mkdir build\test-classes
dir /s /b src\main\java\*.java > build\fuentes-main.txt
javac --release 17 -Xlint:all -encoding UTF-8 -d build\classes @build\fuentes-main.txt
if errorlevel 1 exit /b 1
echo compilado en build\classes
if "%1"=="test" (
  dir /s /b src\test\java\*.java > build\fuentes-test.txt
  javac --release 17 -Xlint:all -encoding UTF-8 -cp build\classes -d build\test-classes @build\fuentes-test.txt
  if errorlevel 1 exit /b 1
  java -cp build\classes;build\test-classes consola.PruebasTodas
  if errorlevel 1 exit /b 1
)
endlocal
