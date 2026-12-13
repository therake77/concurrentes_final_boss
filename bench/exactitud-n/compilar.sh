#!/usr/bin/env sh
# Compila la medición de exactitud contra n (solo JDK 17+). Salida en build/.
# Uso: ./compilar.sh            compila
#      ./compilar.sh pruebas    compila y corre las pruebas
set -e
cd "$(dirname "$0")"
rm -rf build
mkdir -p build
javac --release 17 -Xlint:all -Werror -encoding UTF-8 -d build src/exactitudn/*.java pruebas/exactitudn/*.java
echo "compilado en build/"
if [ "$1" = "pruebas" ]; then
  java -cp build exactitudn.Pruebas
fi
