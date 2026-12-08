@echo off
rem Compila la red del AIWorker y sus pruebas en Windows con MinGW-w64 (g++ en el PATH).
rem Uso: compilar.bat            compila build\pruebas_red.exe y build\pruebas_red_doble.exe
rem      compilar.bat pruebas    ademas corre las pruebas de ambas
setlocal
cd /d "%~dp0"
if not exist build mkdir build
set FLAGS=-std=c++17 -O2 -pthread -Wall -Wextra
set FUENTES=red\ops.cpp red\capas.cpp red\modelo.cpp red\pesos.cpp pruebas\pruebas.cpp
g++ %FLAGS% %FUENTES% -o build\pruebas_red.exe -lws2_32 || exit /b 1
g++ %FLAGS% -DAIW_DOBLE %FUENTES% -o build\pruebas_red_doble.exe -lws2_32 || exit /b 1
echo compilado: build\pruebas_red.exe build\pruebas_red_doble.exe
if "%1"=="pruebas" (
  build\pruebas_red.exe %2 %3 || exit /b 1
  build\pruebas_red_doble.exe %2 %3 || exit /b 1
)
endlocal
