#!/usr/bin/env bash
# Compila y prueba el detector. Solo cargo y la biblioteca estándar: sin dependencias ni internet.
#   ./compilar.sh          genera target/release/libdetector.so
#   ./compilar.sh test     además corre las pruebas de Rust (con golden), la de la API C y la de JNI
#   ./compilar.sh medir [ancho alto repeticiones]   milisegundos por frame (DETECTOR_HILOS cambia los hilos)
set -euo pipefail
cd "$(dirname "$0")"

CARGO="${CARGO:-$(command -v cargo || echo "$HOME/.cargo/bin/cargo")}"

case "${OS:-$(uname -s)}" in
  Windows_NT) BIBLIOTECA=detector.dll ;;
  Darwin) BIBLIOTECA=libdetector.dylib ;;
  *) BIBLIOTECA=libdetector.so ;;
esac

"$CARGO" build --release --offline
SALIDA="$PWD/target/release/$BIBLIOTECA"

case "${1:-build}" in
  build) echo "biblioteca en $SALIDA" ;;
  test)
    "$CARGO" test --release --offline
    mkdir -p target/pruebas/java

    # API C. En Windows se enlaza distinto y no se corre aquí; la cubren las pruebas de Rust.
    if [ "$BIBLIOTECA" != detector.dll ]; then
      "${CC:-cc}" -std=c11 -Wall -Wextra -Werror -I include pruebas/c/prueba_api.c "$SALIDA" -lm \
        -Wl,-rpath,"$PWD/target/release" -o target/pruebas/prueba_api
      target/pruebas/prueba_api
    fi

    javac --release 17 -encoding UTF-8 -Xlint:all -d target/pruebas/java pruebas/java/mainserver/detector/*.java
    java -Xcheck:jni --enable-native-access=ALL-UNNAMED -cp target/pruebas/java \
      mainserver.detector.PruebaJni "$SALIDA" pruebas/golden
    ;;
  medir)
    shift
    "$CARGO" run --release --offline --example medir -- "$@"
    ;;
  *) echo "uso: $0 [build|test|medir]"; exit 2 ;;
esac
