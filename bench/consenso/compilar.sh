#!/usr/bin/env sh
# Compila el banco de pruebas de consenso (solo JDK 17+). Salida en build/.
# Uso: ./compilar.sh            compila
#      ./compilar.sh pruebas    compila y corre las pruebas
set -e
cd "$(dirname "$0")"
rm -rf build
mkdir -p build
javac --release 17 -Xlint:all -Werror -encoding UTF-8 -d build src/consenso/*.java pruebas/consenso/*.java
echo "compilado en build/"
if [ "$1" = "pruebas" ]; then
  java -cp build consenso.Pruebas
fi
