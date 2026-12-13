@echo off
rem Compila el AIController en Windows. Solo la biblioteca estandar de Go: no descarga nada.
rem Uso: compilar.bat            compila build\aicontroller.exe
rem      compilar.bat pruebas    ademas corre go vet y las pruebas
setlocal
cd /d "%~dp0"
set GOPROXY=off
set GOFLAGS=-mod=mod
set GOTOOLCHAIN=local
if not exist build mkdir build
go build -o build\aicontroller.exe . || exit /b 1
echo compilado: build\aicontroller.exe
if "%1"=="pruebas" (
  go vet ./... || exit /b 1
  go test ./... || exit /b 1
)
endlocal
