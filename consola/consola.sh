#!/usr/bin/env sh
# Consola de despliegue: una sola aplicación; en su ventana se elige Líder o Suplente.
#   consola/consola.sh [archivo-de-red]     (por omisión config/cluster.properties)
cd "$(dirname "$0")" || exit 1
[ -d build/classes ] || ./compilar.sh || exit 1
cd .. || exit 1
exec java -cp consola/build/classes consola.app.App "$@"
