@echo off
rem Compila y prueba el detector en Windows. Solo cargo y la biblioteca estandar.
rem   compilar.bat          genera target\release\detector.dll
rem   compilar.bat test     ademas corre las pruebas de Rust (con golden) y la de JNI
rem   compilar.bat medir    milisegundos por frame (DETECTOR_HILOS cambia los hilos)
setlocal
cd /d "%~dp0"

set "CARGO=cargo"
where cargo >nul 2>nul
if errorlevel 1 set "CARGO=%USERPROFILE%\.cargo\bin\cargo.exe"

"%CARGO%" build --release --offline
if errorlevel 1 exit /b 1

if "%~1"=="test" goto pruebas
if "%~1"=="medir" goto medir
echo biblioteca en %CD%\target\release\detector.dll
exit /b 0

:pruebas
"%CARGO%" test --release --offline
if errorlevel 1 exit /b 1
if not exist target\pruebas\java mkdir target\pruebas\java
javac --release 17 -encoding UTF-8 -d target\pruebas\java pruebas\java\mainserver\detector\*.java
if errorlevel 1 exit /b 1
java -Xcheck:jni --enable-native-access=ALL-UNNAMED -cp target\pruebas\java mainserver.detector.PruebaJni "%CD%\target\release\detector.dll" pruebas\golden
exit /b %errorlevel%

:medir
"%CARGO%" run --release --offline --example medir
exit /b %errorlevel%
