@echo off
rem Entrenador del detector (solo JDK). Usa la referencia y el framework de clase de ..\referencia.
rem   compilar.bat              compila a build\clases
rem   compilar.bat pruebas      compila y corre las pruebas
rem   compilar.bat preparar ... ^| entrenar ... ^| minar ... ^| evaluar ...   (ver cada clase para sus opciones)
rem Las listas separadas por comas (arquitectura, umbrales) van entre comillas.
setlocal
cd /d "%~dp0"
set OUT=build\clases
if exist %OUT% rmdir /s /q %OUT%
mkdir %OUT%
set LISTA=build\fuentes.lst
if exist %LISTA% del %LISTA%
setlocal enabledelayedexpansion
for %%D in (..\referencia\clase ..\referencia\src src pruebas) do (
  for /f "delims=" %%F in ('dir /s /b "%%~fD\*.java"') do (
    set "F=%%F"
    echo "!F:\=/!">> %LISTA%
  )
)
set "F=%CD%\..\referencia\pruebas\detector\pruebas\Comprobar.java"
echo "!F:\=/!">> %LISTA%
endlocal
javac --release 17 -Xlint:all,-serial -encoding UTF-8 -d %OUT% @%LISTA% || exit /b 1

set JAVA=java -Xmx4g -XX:+UseParallelGC -Djava.awt.headless=true -cp %OUT%
if "%1"=="" goto compilado
if "%1"=="compilar" goto compilado
if "%1"=="pruebas" (
  %JAVA% detector.entrenamiento.PruebasEntrenamiento
  exit /b
)
if "%1"=="preparar" set CLASE=Preparar& goto correr
if "%1"=="entrenar" set CLASE=Entrenar& goto correr
if "%1"=="minar" set CLASE=Minar& goto correr
if "%1"=="evaluar" set CLASE=Evaluar& goto correr
echo uso: %0 [compilar^|pruebas^|preparar^|entrenar^|minar^|evaluar]
exit /b 2

:correr
rem %* incluye el subcomando; se pasan los argumentos desde el segundo.
set "ARGS="
:siguiente
shift
if "%~1"=="" goto lanzar
set ARGS=%ARGS% %1
goto siguiente
:lanzar
%JAVA% detector.entrenamiento.%CLASE% %ARGS%
exit /b

:compilado
echo compilado en %OUT%
