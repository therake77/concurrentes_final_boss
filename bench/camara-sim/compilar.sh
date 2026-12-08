#!/usr/bin/env sh
# Compila el simulador de cámaras IP (solo JDK 17+). Salida en build/.
# Uso: ./compilar.sh
#      java -cp build camarasim.CamaraSim --generar data/frames --n 100
#      java -cp build camarasim.CamaraSim --carpeta data/frames --camaras 3 --fps 10
set -e
cd "$(dirname "$0")"
mkdir -p build
javac --release 17 -Xlint:all -encoding UTF-8 -d build $(find src -name '*.java')
echo "compilado en build/"
