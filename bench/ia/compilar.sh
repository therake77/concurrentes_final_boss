#!/usr/bin/env sh
# Compila bancoia (mediciones del subsistema de IA). Usa los paquetes de ../../aicontroller-go; no descarga nada.
# Uso: ./compilar.sh            compila build/bancoia
#      ./compilar.sh pruebas    además corre las pruebas
set -e
cd "$(dirname "$0")"
export GOPROXY=off GOFLAGS=-mod=mod GOTOOLCHAIN=local
EXT=$(go env GOEXE)
mkdir -p build
go build -o "build/bancoia$EXT" .
echo "compilado: build/bancoia$EXT"
if [ "$1" = "pruebas" ]; then go vet . && go test .; fi
