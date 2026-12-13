#!/usr/bin/env sh
# Compila el barrido de c cámaras (D-31), solo JDK 17+. Usa las clases de protocolo de mainserver-java por
# -sourcepath. Salida en build/.
# Uso: ./compilar.sh            compila
#      ./compilar.sh pruebas    compila y corre las pruebas (no necesitan un clúster)
#      java -cp build barrido.Barrido correr --config cluster.properties --url-base http://IP:8081 \
#           [--puntos 3,6,12,24,48] [--calentamiento 20] [--medicion 60] [--etiqueta filtro-4w] [--salida data/barrido]
#      java -cp build barrido.Barrido resumir --puntos data/barrido/puntos.csv --metricas DIR [--fps 3] [--caida horaMs]
set -e
cd "$(dirname "$0")"
rm -rf build
mkdir -p build
javac --release 17 -Xlint:all,-serial -Werror -encoding UTF-8 -sourcepath ../../mainserver-java/src/main/java \
  -d build $(find src pruebas -name '*.java')
echo "compilado en build/"
if [ "${1:-}" = pruebas ]; then java -cp build barrido.PruebasBarrido; fi
