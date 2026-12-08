#!/usr/bin/env bash
# Referencia en Java del detector (solo JDK).
#   ./compilar.sh              compila a build/clases
#   ./compilar.sh pruebas      compila y corre las pruebas (incluye comprobar los golden)
#   ./compilar.sh golden       vuelve a generar ../pruebas/golden (determinista)
set -euo pipefail
cd "$(dirname "$0")"

OUT=build/clases
rm -rf "$OUT"
mkdir -p "$OUT"
javac --release 17 -Xlint:all,-serial -encoding UTF-8 -d "$OUT" \
  $(find clase src pruebas -name '*.java')

case "${1:-compilar}" in
  compilar) echo "compilado en $OUT" ;;
  pruebas) exec java -cp "$OUT" detector.pruebas.PruebasReferencia ../pruebas/golden ;;
  golden) exec java -cp "$OUT" detector.golden.GenerarGolden ../pruebas/golden ;;
  *) echo "uso: $0 [compilar|pruebas|golden]"; exit 2 ;;
esac
