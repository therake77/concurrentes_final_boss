#!/usr/bin/env sh
# Compila el AIWorker y sus pruebas (Linux, macOS o MSYS2/MinGW en Windows). Solo la biblioteca estándar de C++ y
# los sockets del sistema.
# Uso: ./compilar.sh            compila build/aiworker, build/tensor (benchmark, D-8) y las pruebas
#      ./compilar.sh pruebas [carpetaModelo] [gradGolden]    además corre las pruebas
# La red se prueba dos veces: pruebas_red (float, la precisión del sistema) y pruebas_red_doble (double, contra Java).
set -e
cd "$(dirname "$0")"
CXX=${CXX:-g++}
FLAGS="-std=c++17 -O3 -pthread -Wall -Wextra"
EXTRA=""
case "$(uname -s 2>/dev/null)" in MINGW*|MSYS*|CYGWIN*) EXTRA="-lws2_32 -static" ;; esac
mkdir -p build
RED="red/ops.cpp red/capas.cpp red/modelo.cpp red/pesos.cpp"
NODO="nodo/sha256.cpp nodo/trama.cpp nodo/enchufe.cpp nodo/computo.cpp nodo/trabajador.cpp"
$CXX $FLAGS $RED $NODO nodo/main.cpp -o build/aiworker $EXTRA
$CXX $FLAGS $RED $NODO herramientas/tensor.cpp -o build/tensor $EXTRA
$CXX $FLAGS $RED $NODO pruebas/pruebas_nodo.cpp -o build/pruebas_nodo $EXTRA
$CXX $FLAGS $RED pruebas/pruebas.cpp -o build/pruebas_red $EXTRA
$CXX $FLAGS -DAIW_DOBLE $RED pruebas/pruebas.cpp -o build/pruebas_red_doble $EXTRA
echo "compilado: build/aiworker build/tensor build/pruebas_nodo build/pruebas_red build/pruebas_red_doble"
if [ "$1" = "pruebas" ]; then
  ./build/pruebas_red "$2" "$3"
  ./build/pruebas_red_doble "$2" "$3"
  ./build/pruebas_nodo
fi
