#!/usr/bin/env bash
# Muestra las direcciones IPv4 de esta máquina, para escribir config/<red>/cluster.properties.
set -euo pipefail
# shellcheck source=despliegue/lib.sh
source "$(dirname "$0")/lib.sh"
echo "IPs de esta máquina:"
ips_locales | grep -v '^127\.' | sed 's/^/  /'
