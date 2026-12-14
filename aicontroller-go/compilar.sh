#!/usr/bin/env sh
# Compila el AIController. Solo la biblioteca estándar de Go: no descarga nada (GOPROXY=off).
# Uso: ./compilar.sh            compila build/aicontroller
#      ./compilar.sh pruebas    además corre go vet y las pruebas
set -e
cd "$(dirname "$0")"
export GOPROXY=off GOFLAGS=-mod=mod GOTOOLCHAIN=local
EXT=$(go env GOEXE)
mkdir -p build
go build -o "build/aicontroller$EXT" .
echo "compilado: build/aicontroller$EXT"
if [ "$1" = "pruebas" ]; then
  go vet ./...
  go test ./...
fi
