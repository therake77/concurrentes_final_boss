@echo off
rem Compila el AIWorker y sus pruebas en Windows con MinGW-w64 (g++ en el PATH).
rem Uso: compilar.bat            compila build\aiworker.exe, build\tensor.exe (benchmark, D-8) y las pruebas
rem      compilar.bat pruebas    ademas corre las pruebas
setlocal
cd /d "%~dp0"
if not exist build mkdir build
set FLAGS=-std=c++17 -O3 -pthread -Wall -Wextra -static
set RED=red\ops.cpp red\capas.cpp red\modelo.cpp red\pesos.cpp
set NODO=nodo\sha256.cpp nodo\trama.cpp nodo\enchufe.cpp nodo\computo.cpp nodo\trabajador.cpp
g++ %FLAGS% %RED% %NODO% nodo\main.cpp -o build\aiworker.exe -lws2_32 || exit /b 1
g++ %FLAGS% %RED% %NODO% herramientas\tensor.cpp -o build\tensor.exe -lws2_32 || exit /b 1
g++ %FLAGS% %RED% %NODO% pruebas\pruebas_nodo.cpp -o build\pruebas_nodo.exe -lws2_32 || exit /b 1
g++ %FLAGS% %RED% pruebas\pruebas.cpp -o build\pruebas_red.exe || exit /b 1
g++ %FLAGS% -DAIW_DOBLE %RED% pruebas\pruebas.cpp -o build\pruebas_red_doble.exe || exit /b 1
echo compilado: build\aiworker.exe build\tensor.exe build\pruebas_nodo.exe build\pruebas_red.exe build\pruebas_red_doble.exe
if "%1"=="pruebas" (
  build\pruebas_red.exe %2 %3 || exit /b 1
  build\pruebas_red_doble.exe %2 %3 || exit /b 1
  build\pruebas_nodo.exe || exit /b 1
)
endlocal
