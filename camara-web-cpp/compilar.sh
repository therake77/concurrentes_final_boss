#!/usr/bin/env sh
# Compila camara-web (D-28) solo con la biblioteca estándar y las APIs del sistema.
# Linux: V4L2. Windows con MSYS2/MinGW: Media Foundation + WIC (con Visual Studio, usar compilar.bat).
# Uso: ./compilar.sh            compila build/camara-web y build/pruebas
#      ./compilar.sh pruebas    además corre las pruebas (no necesitan cámara)
set -e
cd "$(dirname "$0")"
CXX=${CXX:-g++}
FLAGS="-std=c++17 -O2 -pthread -Wall -Wextra"
LIBS=""
case "$(uname -s 2>/dev/null)" in
  MINGW*|MSYS*|CYGWIN*)
    LIBS="-lws2_32 -liphlpapi -lmfplat -lmf -lmfreadwrite -lmfuuid -lole32 -loleaut32 -lwindowscodecs" ;;
esac
mkdir -p build
FUENTES="src/jpeg.cpp src/servidor.cpp src/fuente_carpeta.cpp src/fuente_v4l2.cpp src/fuente_mf.cpp"
$CXX $FLAGS $FUENTES src/main.cpp -o build/camara-web $LIBS
$CXX $FLAGS $FUENTES pruebas/pruebas.cpp -o build/pruebas $LIBS
echo "compilado: build/camara-web build/pruebas"
if [ "$1" = "pruebas" ]; then
  ./build/pruebas
fi
