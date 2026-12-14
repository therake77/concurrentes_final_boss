@echo off
rem Compila bancoia (mediciones del subsistema de IA) en Windows.
rem Uso: compilar.bat            compila build\bancoia.exe
rem      compilar.bat pruebas    ademas corre las pruebas
setlocal
cd /d "%~dp0"
set GOPROXY=off
set GOFLAGS=-mod=mod
set GOTOOLCHAIN=local
if not exist build mkdir build
go build -o build\bancoia.exe . || exit /b 1
echo compilado: build\bancoia.exe
if "%1"=="pruebas" (
  go vet . || exit /b 1
  go test . || exit /b 1
)
endlocal
