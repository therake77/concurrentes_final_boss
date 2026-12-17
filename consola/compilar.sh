#!/usr/bin/env sh
# Compila la consola y los agentes (solo JDK 17+, sin dependencias). Salida en build/.
#   ./compilar.sh          compila a build/classes
#   ./compilar.sh test     compila y corre las pruebas unitarias (build/test-classes)
# En Windows se corre con Git Bash o con compilar.bat.
set -e
cd "$(dirname "$0")"
case "$(uname -s 2>/dev/null)" in MINGW*|MSYS*|CYGWIN*) SEP=';' ;; *) SEP=':' ;; esac
OUT=build/classes
TOUT=build/test-classes
mkdir -p "$OUT" "$TOUT"
javac --release 17 -Xlint:all -encoding UTF-8 -d "$OUT" $(find src/main/java -name '*.java')
echo "compilado en $OUT"
if [ "$1" = "test" ]; then
  javac --release 17 -Xlint:all -encoding UTF-8 -cp "$OUT" -d "$TOUT" $(find src/test/java -name '*.java')
  java -cp "$OUT$SEP$TOUT" consola.PruebasTodas
fi
