#!/usr/bin/env bash
# Arranca un proceso del sistema en esta PC. Se corre desde cualquier carpeta; en Windows, con Git Bash.
#
#   despliegue/arrancar.sh mainserver <vr|tendermint|narwhal|hotstuff> <corrida> [--config f] [--id n] [-- args]
#   despliegue/arrancar.sh pasarela   [--config f] [--puerto 8080] [--bind 0.0.0.0] [-- args]
#   despliegue/arrancar.sh aicontroller <A|B> [--config f] [--par host:puerto] [--datos carpeta] [-- args]
#   despliegue/arrancar.sh aiworker   [--config f] [--controlador host:puerto]... [--id nombre] [-- args]
#   despliegue/arrancar.sh camara     [-- args de camara-web]
#
# - Orden de arranque del enunciado: MainServer -> AIController -> AIWorker -> cámaras -> clientes (pasarela).
# - --config vale config/lan/cluster.properties; también hay config/wifi/ y config/una-pc.properties.
# - mainserver: la corrida es la misma en las 4 PCs (despliegue/corrida.sh imprime un nombre nuevo). El id se deduce:
#   es el node.<id> cuya IP es de esta máquina; si no hay uno solo, se pide --id. La salida de error queda también en
#   data/<corrida>/nodo-<id>.log. Para relanzar un nodo caído, repetir el mismo comando: reabre su mismo WAL.
# - aicontroller: B se conecta al par por --par; si no se da, se toma el primer ai.controller.<n> del archivo (A) con el
#   puerto de pares (puerto de MainServer + 2, arquitectura.md §10: 7601, 7602 workers, 7603 par).
# - aiworker: sin --controlador, uno por cada ai.controller.<n> del archivo, con el puerto de workers (+1). Sin --id,
#   usa <nombre de la PC>-w1; debe ser único en todo el sistema.
# - Lo que va después de «--» se pasa tal cual al programa (p. ej. -- --sin-ventana, o -- --hilos 4 --credito 2).
# - Ctrl+C detiene el proceso.
set -euo pipefail
cd "$(dirname "$0")/.."
# shellcheck source=despliegue/lib.sh
source despliegue/lib.sh

uso() { sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2; }
falla() { echo "arrancar.sh: $*" >&2; exit 1; }

[ $# -ge 1 ] || uso
ROL="$1"; shift
case "$ROL" in mainserver|pasarela|aicontroller|aiworker|camara) ;; -h|--help) uso ;; *) falla "proceso desconocido: $ROL" ;; esac

# --- argumentos ----------------------------------------------------------------------------------------------
CONFIG="config/lan/cluster.properties"; ID=""; PAR=""; DATOS=""; PUERTO="8080"; BIND="0.0.0.0"
CONTROLADORES=(); POS=(); EXTRA=()
while [ $# -gt 0 ]; do
  case "$1" in
    --) shift; EXTRA=("$@"); break ;;
    --config)      [ $# -ge 2 ] || uso; CONFIG="$2"; shift 2 ;;
    --id)          [ $# -ge 2 ] || uso; ID="$2"; shift 2 ;;
    --par)         [ $# -ge 2 ] || uso; PAR="$2"; shift 2 ;;
    --datos)       [ $# -ge 2 ] || uso; DATOS="$2"; shift 2 ;;
    --puerto)      [ $# -ge 2 ] || uso; PUERTO="$2"; shift 2 ;;
    --bind)        [ $# -ge 2 ] || uso; BIND="$2"; shift 2 ;;
    --controlador) [ $# -ge 2 ] || uso; CONTROLADORES+=("$2"); shift 2 ;;
    -h|--help) uso ;;
    --*) echo "opción desconocida: $1" >&2; uso ;;
    *) POS+=("$1"); shift ;;
  esac
done

# --- el ejecutable existe ------------------------------------------------------------------------------------
ARCHIVO="$(archivo_de "$ROL")"
[ -e "$ARCHIVO" ] || falla "falta $ARCHIVO. Compilarlo con: $(compilar_con "$ROL")"

# La configuración solo hace falta si el proceso la lee.
NECESITA_CONFIG=1
case "$ROL" in
  camara) NECESITA_CONFIG=0 ;;
  aicontroller) [ "${POS[0]:-}" = B ] && [ -z "$PAR" ] || NECESITA_CONFIG=0 ;;
  aiworker) [ "${#CONTROLADORES[@]}" -gt 0 ] && NECESITA_CONFIG=0 ;;
esac
if [ "$NECESITA_CONFIG" = 1 ] && [ ! -f "$CONFIG" ]; then
  falla "no existe el archivo de configuración $CONFIG"
fi

case "$ROL" in
  # ===================================================================================================================
  mainserver)
    [ "${#POS[@]}" -eq 2 ] || uso
    ALG="${POS[0]}"; CORRIDA="${POS[1]}"
    case "$ALG" in vr|tendermint|narwhal|hotstuff) ;; *) falla "algoritmo desconocido: $ALG (vr, tendermint, narwhal o hotstuff)" ;; esac
    case "$CORRIDA" in *[!A-Za-z0-9._-]*|"") falla "la corrida solo puede llevar letras, números, punto, guion y guion bajo: «$CORRIDA»" ;; esac

    NODOS="$(nodos_de_config "$CONFIG")"
    [ -n "$NODOS" ] || falla "no hay líneas node.<id>=host:clientes:consenso:archivos en $CONFIG"
    if [ -z "$ID" ]; then
      LOCALES="$(ips_locales)"
      CANDIDATOS=""
      while read -r id host _; do
        if echo "$LOCALES" | grep -qx "$host"; then CANDIDATOS="$CANDIDATOS $id"; fi
      done <<< "$NODOS"
      N=$(echo "$CANDIDATOS" | wc -w)
      if [ "$N" -eq 0 ]; then
        falla "ningún node.<id> de $CONFIG tiene una IP de esta máquina ($(echo "$LOCALES" | tr '\n' ' ')): usar --id n o corregir las IPs (la tabla de IPs está pendiente)"
      elif [ "$N" -gt 1 ]; then
        falla "varios nodos ($CANDIDATOS ) tienen una IP de esta máquina (como en una-pc.properties): usar --id n"
      fi
      ID="$(echo $CANDIDATOS)"
    fi
    LINEA="$(echo "$NODOS" | awk -v id="$ID" '$1 == id')"
    [ -n "$LINEA" ] || falla "el id $ID no está en $CONFIG"
    read -r _ HOST P_CLI P_CON P_ARC <<< "$LINEA"
    if es_marcador "$HOST"; then falla "el host del nodo $ID en $CONFIG es un marcador ($HOST): la tabla de IPs está pendiente"; fi

    for p in "$P_CLI" "$P_CON" "$P_ARC"; do
      if puerto_ocupado "$p"; then
        falla "el puerto $p ya está ocupado (¿otro nodo corriendo?). Cerrar lo que lo use y repetir"
      fi
    done

    DATA="data"
    mkdir -p "$DATA/$CORRIDA"
    LOG="$DATA/$CORRIDA/nodo-$ID.log"
    echo "mainserver $ID ($ALG, corrida $CORRIDA) en $HOST: clientes $P_CLI, consenso $P_CON, archivos $P_ARC" >&2
    echo "salida de error también en $LOG; Ctrl+C para detenerlo" >&2
    # El detector (biblioteca de Rust) se carga de detector-rust/target/release si detector.lib está vacío.
    java --enable-native-access=ALL-UNNAMED -Djava.library.path="$(ruta_abs detector-rust/target/release)" \
      -cp "$CLASES_MS" mainserver.node.Main --config "$(ruta_abs "$CONFIG")" --id "$ID" --algorithm "$ALG" \
      --run "$CORRIDA" --data "$(ruta_abs "$DATA")" ${EXTRA[@]+"${EXTRA[@]}"} 2> >(tee -a "$LOG" >&2)
    ;;
  # ===================================================================================================================
  pasarela)
    [ "${#POS[@]}" -eq 0 ] || uso
    echo "pasarela web en $BIND:$PUERTO (estático: cliente-web); Ctrl+C para detenerla" >&2
    exec java -cp "$CLASES_MS" mainserver.pasarela.Main --config "$(ruta_abs "$CONFIG")" --port "$PUERTO" \
      --static cliente-web --bind "$BIND" ${EXTRA[@]+"${EXTRA[@]}"}
    ;;
  # ===================================================================================================================
  aicontroller)
    [ "${#POS[@]}" -eq 1 ] || uso
    CID="${POS[0]}"
    case "$CID" in A|B) ;; *) falla "el id del controller es A o B: «$CID»" ;; esac
    if [ "$CID" = B ] && [ -z "$PAR" ]; then
      read -r PH PP <<< "$(controllers_de_config "$CONFIG" | head -1)"
      [ -n "${PH:-}" ] || falla "B necesita --par host:puerto, o un ai.controller.<n> (el de A) en $CONFIG"
      if es_marcador "$PH"; then falla "el host del controller A en $CONFIG es un marcador ($PH): la tabla de IPs está pendiente"; fi
      PAR="$PH:$((PP + 2))"
    fi
    [ -n "$DATOS" ] || DATOS="data/aicontroller-$CID"
    echo "aicontroller $CID, almacén en $DATOS${PAR:+, par $PAR}; Ctrl+C para detenerlo" >&2
    exec "$ARCHIVO" servir --id "$CID" --datos "$(ruta_abs "$DATOS")" ${PAR:+--par "$PAR"} ${EXTRA[@]+"${EXTRA[@]}"}
    ;;
  # ===================================================================================================================
  aiworker)
    [ "${#POS[@]}" -eq 0 ] || uso
    if [ "${#CONTROLADORES[@]}" -eq 0 ]; then
      while read -r h p; do
        [ -n "$h" ] || continue
        if es_marcador "$h"; then falla "un ai.controller.<n> de $CONFIG tiene un marcador ($h): la tabla de IPs está pendiente"; fi
        CONTROLADORES+=("$h:$((p + 1))")
      done <<< "$(controllers_de_config "$CONFIG")"
    fi
    [ "${#CONTROLADORES[@]}" -gt 0 ] || falla "no hay ai.controller.<n> en $CONFIG: usar --controlador host:puerto"
    ARGS=()
    for c in "${CONTROLADORES[@]}"; do ARGS+=(--controlador "$c"); done
    [ -z "$ID" ] || ARGS+=(--id "$ID")
    echo "aiworker conectado a ${CONTROLADORES[*]}; Ctrl+C para detenerlo" >&2
    exec "$ARCHIVO" "${ARGS[@]}" ${EXTRA[@]+"${EXTRA[@]}"}
    ;;
  # ===================================================================================================================
  camara)
    [ "${#POS[@]}" -eq 0 ] || uso
    echo "camara-web (sirve la cámara de esta laptop; por omisión, puerto 8081); Ctrl+C para detenerla" >&2
    exec "$ARCHIVO" ${EXTRA[@]+"${EXTRA[@]}"}
    ;;
esac
