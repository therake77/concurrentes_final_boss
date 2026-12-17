#!/usr/bin/env bash
# Despliegue con un solo archivo de red: el cluster.properties de MainServer, con dos claves más.
#
#   consola/red.sh lider    <cluster.properties>      abre la consola (ventana) y su propio agente
#   consola/red.sh suplente <cluster.properties>
#
# El archivo de red es el mismo que leen MainServer, la pasarela y arrancar.sh. Además lleva:
#   consola.lider=<id>        la PC del node.<id> es la líder (corre la consola y su propio agente)
#   consola.token=<texto>     token compartido entre líder y suplentes
#   consola.ventanas=false    (opcional) MainServer sin ventana; por omisión abre su monitor (D-36)
#   consola.camaras=1,2,3     (opcional) PCs (ids de node) que sirven su cámara web; por omisión, todas
#   consola.workers=1,2,3     (opcional) PCs con AIWorker; por omisión, todas
#
# Cada PC se reconoce por su IP (la de su node.<id>), así que el mismo comando sirve en todas. Reparto:
#   PC <id>: MainServer <id>, AIWorker, cámara web; la PC de ai.controller.1 corre el AIController A y la de
#   ai.controller.2 el B; la líder además la pasarela web (8080). Orden del enunciado: MainServer -> AIController
#   -> AIWorker -> cámaras -> pasarela.
#
# Genera en data/consola/red/ la configuración de su agente (y, en la líder, la del despliegue) y la arranca.
# El suplente se queda esperando órdenes de la líder (reconecta solo si la líder todavía no está). Windows: Git Bash.
set -euo pipefail
RAIZ="$(cd "$(dirname "$0")/.." && pwd)"
cd "$RAIZ"
# shellcheck source=despliegue/lib.sh
source despliegue/lib.sh

uso() { sed -n '2,21p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2; }
falla() { echo "red.sh: $*" >&2; exit 1; }
[ $# -eq 2 ] || uso
MODO="$1"; RED="$2"
case "$MODO" in lider|suplente) ;; *) uso ;; esac
[ -f "$RED" ] || falla "no existe $RED"
RED_ABS="$(ruta_abs "$RED")"

clave() { { grep -E "^[[:space:]]*$1[[:space:]]*=" "$RED" || true; } | tail -1 | cut -d= -f2- | tr -d '\r' | sed 's/^[[:space:]]*//; s/[[:space:]]*$//'; }
LIDER="$(clave consola.lider)"; TOKEN="$(clave consola.token)"
[ -n "$LIDER" ] || falla "falta consola.lider=<id> en $RED"
[ -n "$TOKEN" ] || falla "falta consola.token=<texto> en $RED"
VENTANAS="$(clave consola.ventanas)"; CAMARAS="$(clave consola.camaras)"; WORKERS="$(clave consola.workers)"

declare -A IP
while read -r id host _; do IP[$id]="$host"; done <<< "$(nodos_de_config "$RED")"
[ "${#IP[@]}" -gt 0 ] || falla "no hay node.<id> en $RED"
for id in "${!IP[@]}"; do es_marcador "${IP[$id]}" && falla "node.$id es un marcador (${IP[$id]})"; done
[ -n "${IP[$LIDER]:-}" ] || falla "consola.lider=$LIDER no es un node.<id> de $RED"
IDS="$(printf '%s\n' "${!IP[@]}" | sort -n | tr '\n' ' ')"
[ -n "$CAMARAS" ] || CAMARAS="$(echo $IDS | tr ' ' ',')"
[ -n "$WORKERS" ] || WORKERS="$(echo $IDS | tr ' ' ',')"
en_lista() { echo ",$2," | grep -q ",$1,"; }

# Controllers: ai.controller.1 = A, ai.controller.2 = B (puertos: MainServer, +1 workers, +2 par).
read -r CA_H CA_P <<< "$(controllers_de_config "$RED" | sed -n 1p)"
read -r CB_H CB_P <<< "$(controllers_de_config "$RED" | sed -n 2p)"
pc_de_ip() { for id in $IDS; do [ "${IP[$id]}" = "$1" ] && { echo "$id"; return; }; done; }
PC_A="$( [ -n "${CA_H:-}" ] && pc_de_ip "$CA_H" || true)"; PC_B="$( [ -n "${CB_H:-}" ] && pc_de_ip "$CB_H" || true)"

# ¿Qué PC soy?
YO=""; LOCALES="$(ips_locales)"
for id in $IDS; do echo "$LOCALES" | grep -qx "${IP[$id]}" && YO="$id"; done
[ -n "$YO" ] || falla "ninguna IP de $RED es de esta máquina ($(echo "$LOCALES" | tr '\n' ' '))"
if [ "$MODO" = lider ] && [ "$YO" != "$LIDER" ]; then falla "esta PC es la $YO y la líder es la $LIDER (consola.lider)"; fi
if [ "$MODO" = suplente ] && [ "$YO" = "$LIDER" ]; then falla "esta PC es la líder: usar «red.sh lider»"; fi

EXT=""; [ "${OS:-}" = Windows_NT ] && EXT=".exe"
GEN="$RAIZ/data/consola/red"; mkdir -p "$GEN"
AG="$GEN/agente-pc$YO.properties"
{
  echo "# Generado por consola/red.sh desde $RED_ABS. No editar: se regenera en cada arranque."
  echo "agente.id=pc$YO"
  echo "agente.token=$TOKEN"
  echo "consola.host=${IP[$LIDER]}"
  echo "consola.puerto=7900"
  echo "agente.datos=$(ruta_abs data/consola)"
  echo "agente.dir=$(ruta_abs .)"
  echo "agente.matar_al_salir=true"
  echo "var.cluster=$RED_ABS"
  echo "var.ms_clases=mainserver-java/build/classes"
  echo "var.biblioteca=detector-rust/target/release"
  echo "rol.mainserver-$YO.cmd={java} --enable-native-access=ALL-UNNAMED -Djava.library.path={biblioteca} -cp {ms_clases} mainserver.node.Main --config {cluster} --id $YO --algorithm {algoritmo} --run {corrida} --data {datos} {args}"
  if [ "$YO" = "${PC_A:-}" ]; then
    echo "rol.aicontroller-a.cmd=aicontroller-go/build/aicontroller$EXT servir --id A --datos data/aicontroller-A {args}"
  fi
  if [ "$YO" = "${PC_B:-}" ]; then
    echo "rol.aicontroller-b.cmd=aicontroller-go/build/aicontroller$EXT servir --id B --datos data/aicontroller-B --par $CA_H:$((CA_P + 2)) {args}"
  fi
  if en_lista "$YO" "$WORKERS" && [ -n "${CA_H:-}" ]; then
    W="--controlador $CA_H:$((CA_P + 1))"; [ -n "${CB_H:-}" ] && W="$W --controlador $CB_H:$((CB_P + 1))"
    echo "rol.aiworker.cmd=aiworker-cpp/build/aiworker$EXT --id pc$YO-w1 $W {args}"
  fi
  if en_lista "$YO" "$CAMARAS"; then
    echo "rol.camara.cmd=camara-web-cpp/build/camara-web$EXT --ancho 640 --alto 480 {args}"
  fi
  if [ "$YO" = "$LIDER" ]; then
    echo "rol.pasarela.cmd={java} -cp {ms_clases} mainserver.pasarela.Main --config {cluster} --port 8080 --static cliente-web --bind 0.0.0.0"
  fi
} > "$AG"

[ -d consola/build/classes ] || (cd consola && ./compilar.sh >/dev/null)

if [ "$MODO" = suplente ]; then
  echo "suplente pc$YO (${IP[$YO]}): esperando órdenes de la líder ${IP[$LIDER]}:7900. Ctrl+C para salir." >&2
  exec java -cp consola/build/classes consola.agente.AgenteMain --config "$AG"
fi

# ---------------------------------------------------------------- líder: despliegue y su propio agente
DESP="$GEN/despliegue.properties"
roles_de() { local r="" id; for id in $IDS; do en_lista "$id" "$2" && r="$r,pc$id:$1"; done; echo "${r#,}"; }
{
  echo "# Generado por consola/red.sh desde $RED_ABS. No editar: se regenera en cada arranque."
  echo "nombre=red"
  echo "algoritmo=vr"
  echo "corrida=auto"
  echo "token=$TOKEN"
  echo "puerto=7900"
  echo "cluster=$RED_ABS"
  echo "mainserver.rol=mainserver-{id}"
  for id in $IDS; do
    echo "pc.pc$id.host=${IP[$id]}"
    [ "$VENTANAS" = false ] && echo "args.mainserver-$id=--sin-ventana"
  done
  MS=""; for id in $IDS; do MS="$MS,pc$id:mainserver-$id"; done
  echo "etapa.1.nombre=mainservers"; echo "etapa.1.roles=${MS#,}"
  echo "etapa.1.espera=mainservers-activos"; echo "etapa.1.timeout=90"
  N=2
  if [ -n "${PC_A:-}" ]; then
    R="pc$PC_A:aicontroller-a"; E="puerto:pc$PC_A:$CA_P"
    [ -n "${PC_B:-}" ] && { R="$R,pc$PC_B:aicontroller-b"; E="$E;puerto:pc$PC_B:$CB_P"; }
    echo "etapa.$N.nombre=aicontrollers"; echo "etapa.$N.roles=$R"; echo "etapa.$N.espera=$E"; echo "etapa.$N.timeout=30"
    N=$((N + 1))
    echo "etapa.$N.nombre=aiworkers"; echo "etapa.$N.roles=$(roles_de aiworker "$WORKERS")"
    echo "etapa.$N.espera=pausa:2"; echo "etapa.$N.timeout=30"; N=$((N + 1))
  fi
  echo "etapa.$N.nombre=camaras"; echo "etapa.$N.roles=$(roles_de camara "$CAMARAS")"
  echo "etapa.$N.espera=pausa:2"; echo "etapa.$N.timeout=20"; N=$((N + 1))
  echo "etapa.$N.nombre=pasarela"; echo "etapa.$N.roles=pc$LIDER:pasarela"
  echo "etapa.$N.espera=puerto:pc$LIDER:8080"; echo "etapa.$N.timeout=20"
} > "$DESP"

echo "líder pc$YO (${IP[$YO]}): consola en 7900 y su propio agente. Despliegue: $DESP" >&2
java -cp consola/build/classes consola.agente.AgenteMain --config "$AG" > "$GEN/agente-lider.log" 2>&1 &
AGENTE=$!
trap 'kill $AGENTE 2>/dev/null || true' EXIT INT TERM
java -cp consola/build/classes consola.central.ConsolaMain gui --despliegue "$DESP"
