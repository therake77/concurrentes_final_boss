#!/usr/bin/env bash
# Compila y prueba mainserver-java solo con el JDK (sin Gradle ni Maven ni librerías externas).
# Basado en LP1-java/build.sh de Dog Messenger.
#   ./build.sh            compila a build/classes
#   ./build.sh test       compila y corre todas las pruebas (DetectorTests necesita DETECTOR_LIB=<ruta de la biblioteca>)
#   ./build.sh run <Clase> [args]   corre una clase
set -euo pipefail
cd "$(dirname "$0")"

# El classpath se separa con «;» en Windows y con «:» en el resto.
if [ "${OS:-}" = Windows_NT ]; then SEP=';'; else SEP=':'; fi

OUT=build/classes
TOUT=build/test-classes
mkdir -p "$OUT" "$TOUT"

main_sources() { find src/main/java -name '*.java'; }
test_sources() { find src/test/java -name '*.java'; }

javac --release 17 -Xlint:all,-serial -encoding UTF-8 -d "$OUT" $(main_sources)

case "${1:-build}" in
  build) echo "compilado en $OUT" ;;
  test)
    javac --release 17 -encoding UTF-8 -cp "$OUT" -d "$TOUT" $(test_sources)
    status=0
    for suite in mainserver.AllTests mainserver.nodo.NodoTests mainserver.pasarela.PasarelaTests mainserver.camaras.CamarasTests mainserver.detector.DetectorTests mainserver.ia.IaTests mainserver.reconocimiento.ReconocimientoTests; do
      echo "== $suite"
      java --enable-native-access=ALL-UNNAMED -cp "$OUT$SEP$TOUT" "$suite" || status=1
    done
    exit $status
    ;;
  run)
    shift
    javac --release 17 -encoding UTF-8 -cp "$OUT" -d "$TOUT" $(test_sources)
    exec java -cp "$OUT$SEP$TOUT" "$@"
    ;;
  *) echo "uso: $0 [build|test|run <Clase>]"; exit 2 ;;
esac
