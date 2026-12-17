#!/usr/bin/env sh
# Consola central (Linux, macOS o Git Bash en Windows).
#   ./consola.sh gui [--despliegue config/despliegue-local.properties]
#   ./consola.sh cli arrancar config/despliegue-local.properties
#   ./consola.sh cli estado | matar-lider | detener-todo | ...   (ver LEEME.md)
cd "$(dirname "$0")" || exit 1
[ -d build/classes ] || ./compilar.sh || exit 1
exec java -cp build/classes consola.central.ConsolaMain "$@"
