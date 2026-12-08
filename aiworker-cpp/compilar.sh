#!/usr/bin/env sh
# Compila la red del AIWorker y sus pruebas (Linux, macOS o MSYS2/MinGW en Windows).
# Uso: ./compilar.sh            compila build/pruebas_red (float) y build/pruebas_red_doble (double)
#      ./compilar.sh pruebas    además corre las pruebas de ambas
set -e
cd "$(dirname "$0")"
CXX=${CXX:-g++}
FLAGS="-std=c++17 -O2 -pthread -Wall -Wextra"
EXTRA=""
case "$(uname -s 2>/dev/null)" in MINGW*|MSYS*|CYGWIN*) EXTRA="-lws2_32" ;; esac
mkdir -p build
FUENTES="red/ops.cpp red/capas.cpp red/modelo.cpp red/pesos.cpp pruebas/pruebas.cpp"
$CXX $FLAGS $FUENTES -o build/pruebas_red $EXTRA
$CXX $FLAGS -DAIW_DOBLE $FUENTES -o build/pruebas_red_doble $EXTRA
echo "compilado: build/pruebas_red build/pruebas_red_doble"
if [ "$1" = "pruebas" ]; then
  ./build/pruebas_red "$2" "$3"
  ./build/pruebas_red_doble "$2" "$3"
fi
