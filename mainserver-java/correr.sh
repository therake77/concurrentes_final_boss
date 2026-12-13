#!/usr/bin/env bash
# Arranca una instancia de MainServer (mainserver.node.Main) con los argumentos recibidos. Las rutas relativas de
# --config y --data se resuelven desde la carpeta en la que se llama al script.
#   ./correr.sh --config <archivo> --id <n> --algorithm vr|tendermint|narwhal|hotstuff --run <corrida> --data <carpeta>
#
# Hilos del detector: la biblioteca en Rust lee DETECTOR_HILOS al crear cada handle y Java no puede cambiarla una
# vez arrancado, por eso se fija aquí. Cada cámara ya tiene su propio hilo de proceso (y su propio handle), así que
# el paralelismo viene de las cámaras; con 1 hilo por llamada no se reparten los núcleos entre cámaras e hilos
# internos. Se respeta un valor ya definido (p. ej. DETECTOR_HILOS=4 en una instancia con una sola cámara).
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"

export DETECTOR_HILOS="${DETECTOR_HILOS:-1}"

OUT="$DIR/build/classes"
# Compila si no hay clases o si alguna fuente es más nueva que la última compilación.
if [ ! -f "$OUT/mainserver/node/Main.class" ] \
    || [ -n "$(find "$DIR/src/main/java" -name '*.java' -newer "$OUT/mainserver/node/Main.class" | head -1)" ]; then
  "$DIR/build.sh" build >/dev/null
fi
exec java --enable-native-access=ALL-UNNAMED -cp "$OUT" mainserver.node.Main "$@"
