#!/usr/bin/env sh
# Agente de despliegue de esta PC (Linux, macOS o Git Bash en Windows).
#   ./agente.sh [config/agente-pcN.properties]      por omision: config/agente-local.properties
cd "$(dirname "$0")" || exit 1
[ -d build/classes ] || ./compilar.sh || exit 1
CONFIG=${1:-config/agente-local.properties}
exec java -cp build/classes consola.agente.AgenteMain --config "$CONFIG"
