@echo off
rem Compila la medicion de exactitud contra n en Windows (JDK 17+). Salida en build\.
rem Uso: compilar.bat                     compila
rem      compilar.bat pruebas             compila y corre las pruebas
rem      compilar.bat medir [opciones]    compila y mide: corre exactitudn.Principal con --graficas, de los embeddings
rem                                       al CSV y al SVG en una sola orden (java -cp build exactitudn.Principal --ayuda)
rem      compilar.bat graficar [carpeta] [opciones]
rem                                       compila y dibuja las figuras de una medicion ya hecha (exactitudn.Graficas --ayuda)
rem "medir" y "graficar" corren en la carpeta desde la que se llamo al script: las rutas relativas se leen desde ahi.
rem Los valores con comas van entre comillas, porque cmd las toma como separador: --n "2,5,10".
set "ORIGEN=%CD%"
set "ACCION=%~1"
if not "%ACCION%"=="" if not "%ACCION%"=="pruebas" if not "%ACCION%"=="medir" if not "%ACCION%"=="graficar" (
  echo accion desconocida: %ACCION% ^(compilar.bat [pruebas ^| medir ^<opciones^> ^| graficar ^<carpeta^>]^) 1>&2
  exit /b 2
)
cd /d "%~dp0"
set "MODULO=%CD%"
if exist build rmdir /s /q build
mkdir build
javac --release 17 -Xlint:all -Werror -encoding UTF-8 -d build src\exactitudn\*.java pruebas\exactitudn\*.java || exit /b 1
echo compilado en build\
if "%ACCION%"=="pruebas" java -cp build exactitudn.Pruebas
if "%ACCION%"=="" exit /b 0
if "%ACCION%"=="pruebas" exit /b %ERRORLEVEL%
rem Argumentos despues de la accion, tal como llegaron (con sus comillas).
set "RESTO="
shift
:argumentos
if "%~1"=="" goto correr
set RESTO=%RESTO% %1
shift
goto argumentos
:correr
cd /d "%ORIGEN%"
if "%ACCION%"=="medir" java -cp "%MODULO%\build" exactitudn.Principal --graficas %RESTO%
if "%ACCION%"=="graficar" java -cp "%MODULO%\build" exactitudn.Graficas %RESTO%
exit /b %ERRORLEVEL%
