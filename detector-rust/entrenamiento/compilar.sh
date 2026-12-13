#!/usr/bin/env bash
# Entrenador del detector (solo JDK). Usa la referencia y el framework de clase de ../referencia.
#   ./compilar.sh              compila a build/clases
#   ./compilar.sh pruebas      compila y corre las pruebas
#   ./compilar.sh preparar ... | entrenar ... | minar ... | evaluar ...   (ver cada clase para sus opciones)
set -euo pipefail
cd "$(dirname "$0")"

OUT=build/clases
rm -rf "$OUT"
mkdir -p "$OUT"
javac --release 17 -Xlint:all,-serial -encoding UTF-8 -d "$OUT" \
  $(find ../referencia/clase ../referencia/src ../referencia/pruebas/detector/pruebas/Comprobar.java src pruebas \
      -name '*.java')

JAVA=(java -Xmx4g -Djava.awt.headless=true -cp "$OUT")
case "${1:-compilar}" in
  compilar) echo "compilado en $OUT" ;;
  pruebas) exec "${JAVA[@]}" detector.entrenamiento.PruebasEntrenamiento ;;
  preparar) shift; exec "${JAVA[@]}" detector.entrenamiento.Preparar "$@" ;;
  entrenar) shift; exec "${JAVA[@]}" detector.entrenamiento.Entrenar "$@" ;;
  minar) shift; exec "${JAVA[@]}" detector.entrenamiento.Minar "$@" ;;
  evaluar) shift; exec "${JAVA[@]}" detector.entrenamiento.Evaluar "$@" ;;
  *) echo "uso: $0 [compilar|pruebas|preparar|entrenar|minar|evaluar]"; exit 2 ;;
esac
