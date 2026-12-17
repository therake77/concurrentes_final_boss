@echo off
rem Compila camara-web (D-28) en Windows: Media Foundation para capturar y WIC para comprimir a JPEG (APIs del
rem sistema, sin bibliotecas externas). Usa g++ de MinGW-w64 si esta en el PATH; si no, cl de Visual Studio
rem (abrir "Developer Command Prompt for VS").
rem Uso: compilar.bat            compila build\camara-web.exe y build\pruebas.exe
rem      compilar.bat pruebas    ademas corre las pruebas (no necesitan camara)
setlocal
cd /d "%~dp0"
if not exist build mkdir build
set FUENTES=src\jpeg.cpp src\servidor.cpp src\fuente_carpeta.cpp src\fuente_v4l2.cpp src\fuente_mf.cpp
set LIBS=-lws2_32 -liphlpapi -lmfplat -lmf -lmfreadwrite -lmfuuid -lole32 -loleaut32 -lwindowscodecs
where g++ >nul 2>nul
if %errorlevel%==0 (
  g++ -std=c++17 -O2 -pthread -Wall -Wextra %FUENTES% src\main.cpp -o build\camara-web.exe %LIBS% || exit /b 1
  g++ -std=c++17 -O2 -pthread -Wall -Wextra %FUENTES% pruebas\pruebas.cpp -o build\pruebas.exe %LIBS% || exit /b 1
) else (
  where cl >nul 2>nul || (echo falta g++ ^(MinGW-w64^) o cl ^(Visual Studio^) en el PATH & exit /b 1)
  cl /nologo /std:c++17 /EHsc /O2 /W3 /utf-8 /Fobuild\ %FUENTES% src\main.cpp /Fe:build\camara-web.exe ws2_32.lib iphlpapi.lib || exit /b 1
  cl /nologo /std:c++17 /EHsc /O2 /W3 /utf-8 /Fobuild\ %FUENTES% pruebas\pruebas.cpp /Fe:build\pruebas.exe ws2_32.lib iphlpapi.lib || exit /b 1
)
echo compilado: build\camara-web.exe build\pruebas.exe
if "%1"=="pruebas" (
  build\pruebas.exe || exit /b 1
)
endlocal
