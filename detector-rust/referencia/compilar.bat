@echo off
rem Referencia en Java del detector (solo JDK).
rem   compilar.bat              compila a build\clases
rem   compilar.bat pruebas      compila y corre las pruebas (incluye comprobar los golden)
rem   compilar.bat golden       vuelve a generar ..\pruebas\golden
setlocal
cd /d "%~dp0"
set OUT=build\clases
if exist %OUT% rmdir /s /q %OUT%
mkdir %OUT%
rem javac lee la lista de fuentes de un archivo (entre comillas y con / por las rutas con espacios).
set LISTA=build\fuentes.lst
if exist %LISTA% del %LISTA%
setlocal enabledelayedexpansion
for %%D in (clase src pruebas) do (
  for /f "delims=" %%F in ('dir /s /b "%%~fD\*.java"') do (
    set "F=%%F"
    echo "!F:\=/!">> %LISTA%
  )
)
endlocal
javac --release 17 -Xlint:all,-serial -encoding UTF-8 -d %OUT% @%LISTA% || exit /b 1

if "%1"=="" goto compilado
if "%1"=="compilar" goto compilado
if "%1"=="pruebas" (
  java -cp %OUT% detector.pruebas.PruebasReferencia ..\pruebas\golden
  exit /b
)
if "%1"=="golden" (
  java -cp %OUT% detector.golden.GenerarGolden ..\pruebas\golden
  exit /b
)
echo uso: %0 [compilar^|pruebas^|golden]
exit /b 2

:compilado
echo compilado en %OUT%
