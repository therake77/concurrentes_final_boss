#!/usr/bin/env sh
# Compila la medición de exactitud contra n (solo JDK 17+). Salida en build/.
# Uso: ./compilar.sh                     compila
#      ./compilar.sh pruebas             compila y corre las pruebas
#      ./compilar.sh medir <opciones>    compila y mide: corre exactitudn.Principal con --graficas, de los embeddings
#                                        al CSV y al SVG en una sola orden (opciones: java -cp build exactitudn.Principal --ayuda)
#      ./compilar.sh graficar <carpeta>... [opciones]
#                                        compila y dibuja las figuras de una medición ya hecha (exactitudn.Graficas --ayuda)
# "medir" y "graficar" corren en la carpeta desde la que se llamó al script: las rutas relativas que se les pasen
# (--entrada, --salida, ...) se leen desde ahí, no desde bench/exactitud-n.
set -e
origen="$PWD"
modulo="$(cd "$(dirname "$0")" && pwd)"
cd "$modulo"
accion="${1:-}"
[ $# -gt 0 ] && shift
case "$accion" in
  ""|pruebas|medir|graficar) ;;
  *) echo "acción desconocida: $accion (compilar.sh [pruebas | medir <opciones> | graficar <carpeta>...])" >&2; exit 2 ;;
esac
rm -rf build
mkdir -p build
javac --release 17 -Xlint:all -Werror -encoding UTF-8 -d build src/exactitudn/*.java pruebas/exactitudn/*.java
echo "compilado en build/"
case "$accion" in
  pruebas) java -cp build exactitudn.Pruebas ;;
  medir) cd "$origen" && java -cp "$modulo/build" exactitudn.Principal --graficas "$@" ;;
  graficar) cd "$origen" && java -cp "$modulo/build" exactitudn.Graficas "$@" ;;
esac
