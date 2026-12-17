# Despliegue reproducible: un solo comando por paso, sobre los scripts que ya existen.
#
# No reemplaza nada: cada receta llama a despliegue/arrancar.sh, despliegue/Admin.java, despliegue/PruebaRed.java y a
# los scripts de compilación de cada módulo (build.sh, compilar.sh). Si algo falla, el comando equivalente está en
# config/demo/LEEME.md. Necesita GNU make >= 4 y bash (en Windows, Git Bash con make instalado; sin probar).
#
#   make                       ayuda, con la PC y los procesos que corresponden a esta máquina
#   make compilar firewall     una vez por PC
#   make red-escuchar          prueba de red: las 4 PCs a la vez, y en otra terminal  make red-probar
#   make arriba                arranca en segundo plano los procesos de esta PC, en el orden del enunciado
#   make estado / make parar   qué corre (solo lo que arrancó este Makefile) / detenerlo
#   make arriba-<rol> / parar-<rol> / log-<rol>   lo mismo pero de UN solo rol (arriba y parar los componen)
#   make deploy                esta PC de cero: compilar, firewall, arriba, [camara-propia], estado
#   make amire-deploy          lo mismo para la PC3 de Amir (con su cámara web); incluye los demás objetivos
#
# Todo se controla con variables de la línea de comandos: make arriba ALG=hotstuff CORRIDA=demo2

SHELL       := bash
.SHELLFLAGS := -euo pipefail -c
.ONESHELL:
.SILENT:
.DEFAULT_GOAL := ayuda

RAIZ := $(patsubst %/,%,$(dir $(abspath $(firstword $(MAKEFILE_LIST)))))

# ---------------------------------------------------------------------------------------------------------------------
# Variables
# ---------------------------------------------------------------------------------------------------------------------
# Archivo de red ÚNICO del sistema (el mismo en las 4 PCs; lo leen MainServer, pasarela, despliegue/ y la consola).
CONFIG  ?= config/cluster.properties

ALG     ?= vr
CORRIDA ?= demo1
RUN     ?= data/run

# Modelos de la demo del 17 dic (config/demo/LEEME.md §2). Cuál es el oficial lo decide el equipo: se cambia aquí o con
# EMB_SHA=... DET_SHA=...
EMB_SHA ?= 0e020603229bcd636e39174f3ffb5255a1ef2e15716727502e70ea811fe05f37
DET_SHA ?= 44c80e6af1f08ad9481707dda601fd891e7115a64dda5083e7a2366070799cca

CAMARA_PUERTO   ?= 8081
PASARELA_PUERTO ?= 8080

# Argumentos propios de cada programa (lo que arrancar.sh recibe después de «--»), por ejemplo:
#   make arriba ARGS_aiworker="--hilos 4 --credito 2"
#   make arriba ARGS_aicontroller="--puerto-ms 7611 --puerto-workers 7612 --puerto-par 7613"
ARGS_MS_BG = $(if $(VENTANA),,--sin-ventana) $(ARGS_mainserver)
ARGS_MS_FG = $(if $(SIN_VENTANA),--sin-ventana) $(ARGS_mainserver)
pasa = $(if $(strip $(1)),-- $(1))

# Qué PC es esta: el node.<id> de CONFIG cuya IP es de esta máquina (lo mismo que hace arrancar.sh). Con PC=n se fuerza.
# (PC ya existe en make como variable incorporada, PC = pc: por eso se mira el origen y no «ifndef».)
ifneq ($(origin PC),command line)
PC := $(shell cd "$(RAIZ)" && [ -f "$(CONFIG)" ] && { . despliegue/lib.sh; l="$$(ips_locales)"; while read -r id host _; do echo "$$l" | grep -qx "$$host" && printf '%s ' "$$id"; done < <(nodos_de_config "$(CONFIG)"); } || true)
endif
PC := $(strip $(PC))

# Qué corre cada PC en la demo del 17 dic (tabla de config/demo/LEEME.md). Con otra red o reparto: ROLES="..." y CID=A|B.
ORDEN   := mainserver aicontroller aiworker camara pasarela
ROLES_1 := mainserver camara pasarela
ROLES_2 := mainserver aicontroller aiworker
ROLES_3 := mainserver aicontroller aiworker
ROLES_4 := mainserver aiworker
CID_2   := A
CID_3   := B
ROLES   ?= $(ROLES_$(PC))
CID     ?= $(CID_$(PC))

# Qué compilar para cada rol.
COMPILA_mainserver   := compilar-mainserver compilar-detector
COMPILA_pasarela     := compilar-mainserver
COMPILA_aicontroller := compilar-aicontroller
COMPILA_aiworker     := compilar-aiworker
COMPILA_camara       := compilar-camara

# Funciones de bash que comparten las recetas (con .ONESHELL todas las líneas de una receta son un solo script).
define FUNCS
cd "$(RAIZ)"
. despliegue/lib.sh
RUN="$(RUN)"; CONFIG="$(CONFIG)"; PC="$(PC)"; CID="$(CID)"
pid_vivo() { [ -f "$$RUN/$$1.pid" ] && kill -0 "$$(cat "$$RUN/$$1.pid")" 2>/dev/null; }
# esperar_puerto <host> <puerto> <rol> [segundos]: hasta que alguien escuche, o el proceso muera antes.
esperar_puerto() {
  local i
  for i in $$(seq 1 $$(( $${4:-30} * 5 ))); do
    if ! pid_vivo "$$3"; then
      echo "  $$3: terminó antes de abrir $$1:$$2. Últimas líneas de $$RUN/$$3.log:" >&2; tail -n 8 "$$RUN/$$3.log" >&2; return 1
    fi
    if (exec 3<>"/dev/tcp/$$1/$$2") 2>/dev/null; then
      # El puerto puede ser de otro proceso (uno que ya corría): se exige que el nuestro siga vivo tras una breve espera.
      sleep 0.6
      pid_vivo "$$3" && return 0
      continue
    fi
    sleep 0.2
  done
  echo "  $$3: no abrió $$1:$$2 en $${4:-30} s (ver $$RUN/$$3.log)" >&2; return 1
}
# lanzar <rol> <comando...>: segundo plano, en su propio grupo de procesos, con pid y log en $$RUN.
lanzar() {
  local rol="$$1"; shift
  mkdir -p "$$RUN"
  if pid_vivo "$$rol"; then echo "  $$rol: ya corre (pid $$(cat "$$RUN/$$rol.pid"))"; return 0; fi
  rm -f "$$RUN/$$rol.pid"
  if command -v setsid >/dev/null 2>&1; then
    nohup setsid bash -c 'echo $$$$ > "$$1"; shift; exec "$$@"' _ "$$RUN/$$rol.pid" "$$@" > "$$RUN/$$rol.log" 2>&1 < /dev/null &
  else
    nohup bash -c 'echo $$$$ > "$$1"; shift; exec "$$@"' _ "$$RUN/$$rol.pid" "$$@" > "$$RUN/$$rol.log" 2>&1 < /dev/null &
  fi
  for _ in $$(seq 1 25); do [ -s "$$RUN/$$rol.pid" ] && break; sleep 0.1; done
  echo "  $$rol: pid $$(cat "$$RUN/$$rol.pid"), log $$RUN/$$rol.log"
}
# Dirección y puerto de clientes del MainServer de esta PC, y del AIController de este CID (A = 1.º, B = 2.º).
host_nodo()   { nodos_de_config "$$CONFIG" | awk -v id="$$PC" '$$1 == id {print $$2, $$3}'; }
host_ctrl()   { controllers_de_config "$$CONFIG" | sed -n "$$([ "$$CID" = A ] && echo 1 || echo 2)p"; }
importar_modelos() {
  local ac="aicontroller-go/build/aicontroller$$EXT" e="aicontroller-go/modelos/$(EMB_SHA).cubw" d="mainserver-java/modelos/$(DET_SHA).cubw"
  [ -x "$$ac" ] || { echo "falta $$ac: make compilar-aicontroller" >&2; return 1; }
  for f in "$$e" "$$d"; do [ -f "$$f" ] || { echo "falta el modelo $$f" >&2; return 1; }; done
  "$$ac" importar --datos "data/aicontroller-A" "$$e" "$$d"
}
# subir <rol>: lanza UN rol en segundo plano y espera su puerto. Es la unidad de «make arriba-<rol>».
subir() {
  local r="$$1" h p
  case "$$r" in
    mainserver)
      read -r h p <<< "$$(host_nodo)"
      lanzar mainserver bash despliegue/arrancar.sh mainserver "$(ALG)" "$(CORRIDA)" --config "$$CONFIG" --id "$$PC" $(call pasa,$(ARGS_MS_BG))
      esperar_puerto "$$h" "$$p" mainserver 40 ;;
    aicontroller)
      [ "$$CID" = A ] || [ "$$CID" = B ] || { echo "make: aicontroller necesita CID=A o CID=B" >&2; return 1; }
      [ "$$CID" != A ] || importar_modelos
      read -r h p <<< "$$(host_ctrl)"
      lanzar aicontroller bash despliegue/arrancar.sh aicontroller "$$CID" --config "$$CONFIG" $(call pasa,$(ARGS_aicontroller))
      esperar_puerto "$$h" "$$p" aicontroller 30 ;;
    aiworker)
      lanzar aiworker bash despliegue/arrancar.sh aiworker --config "$$CONFIG" $(call pasa,$(ARGS_aiworker))
      sleep 2; pid_vivo aiworker || { echo "  aiworker: terminó al arrancar:" >&2; tail -n 8 "$$RUN/aiworker.log" >&2; return 1; } ;;
    camara)
      lanzar camara bash despliegue/arrancar.sh camara -- --puerto "$(CAMARA_PUERTO)"
      esperar_puerto 127.0.0.1 "$(CAMARA_PUERTO)" camara 20 ;;
    pasarela)
      lanzar pasarela bash despliegue/arrancar.sh pasarela --config "$$CONFIG" --puerto "$(PASARELA_PUERTO)"
      esperar_puerto 127.0.0.1 "$(PASARELA_PUERTO)" pasarela 20 ;;
    *) echo "make: rol desconocido «$$r» (uno de: $(ORDEN))" >&2; return 1 ;;
  esac
}
# bajar <rol>: detiene UN rol (su grupo de procesos completo) y borra su pid. Unidad de «make parar-<rol>».
bajar() {
  local r="$$1" pid alvo
  pid_vivo "$$r" || { rm -f "$$RUN/$$r.pid"; echo "  $$r: no corría"; return 0; }
  pid="$$(cat "$$RUN/$$r.pid")"
  # Su propio grupo de procesos (setsid): la señal llega también a java, tee, etc.
  if [ "$$(ps -o pgid= -p "$$pid" | tr -d ' ')" = "$$pid" ]; then alvo="-$$pid"; else alvo="$$pid"; fi
  kill -TERM -- "$$alvo" 2>/dev/null || true
  # Se espera a todo el grupo (la JVM tarda unos segundos en cerrar después de que su shell termina).
  for _ in $$(seq 1 100); do kill -0 -- "$$alvo" 2>/dev/null || break; sleep 0.1; done
  if kill -0 -- "$$alvo" 2>/dev/null; then
    if [ "$(FORZAR)" = 1 ]; then kill -KILL -- "$$alvo" 2>/dev/null || true; echo "  $$r: forzado (SIGKILL)"
    else echo "  $$r: no cerró en 10 s (pid $$pid); repetir con FORZAR=1" >&2; return 1; fi
  else echo "  $$r: detenido"; fi
  rm -f "$$RUN/$$r.pid"
}
estado_local() {
  local r found=0
  for r in $(ORDEN); do
    [ -f "$$RUN/$$r.pid" ] || continue; found=1
    if pid_vivo "$$r"; then printf '  %-13s corre   pid %s  (%s)\n' "$$r" "$$(cat "$$RUN/$$r.pid")" "$$(ps -o etime= -p "$$(cat "$$RUN/$$r.pid")" | tr -d ' ')"
    else printf '  %-13s CAÍDO   (último log: %s/%s.log)\n' "$$r" "$$RUN" "$$r"; fi
  done
  [ "$$found" = 1 ] || echo "  (ningún proceso lanzado por make arriba en $$RUN)"
}
endef

# ---------------------------------------------------------------------------------------------------------------------
# Ayuda
# ---------------------------------------------------------------------------------------------------------------------
.PHONY: ayuda
ayuda:
	printf '\nDespliegue (make <objetivo> [VARIABLE=valor ...])\n\n'
	printf '  CONFIG=%s\n' "$(CONFIG)"
	printf '  esta PC: %s   ROLES: %s   CID: %s\n' "$(if $(PC),PC$(PC),sin deducir; usar PC=n)" "$(or $(ROLES),-)" "$(or $(CID),-)"
	printf '  ALG=%s   CORRIDA=%s   RUN=%s\n\n' "$(ALG)" "$(CORRIDA)" "$(RUN)"
	grep -h -E '^[a-zA-Z0-9_-]+:.*## ' $(MAKEFILE_LIST) | sort | awk -F':.*## ' '{printf "  %-22s %s\n", $$1, $$2}'
	printf '  %-22s %s\n' 'arriba-<rol>' 'sube UN rol en segundo plano y espera su puerto'
	printf '  %-22s %s\n' 'parar-<rol>' 'detiene UN rol (y todo su grupo de procesos)'
	printf '  %-22s %s\n' 'log-<rol>' 'últimas líneas de su log (LINEAS=40)'
	printf '  roles: %s\n' "$(ORDEN)"
	printf '\nVariables: CONFIG=ruta  PC=n  ROLES="mainserver ..."  CID=A|B  ALG=vr|tendermint|narwhal|hotstuff\n'
	printf '           CORRIDA=nombre  EMB_SHA  DET_SHA  VENTANA=1 (monitor Swing)  APLICAR=1 (firewall)  FORZAR=1 (parar con SIGKILL)\n'
	printf 'Todas las PCs usan el mismo CONFIG, ALG y CORRIDA. Para otra corrida: make corrida\n\n'

# ---------------------------------------------------------------------------------------------------------------------
# Comprobaciones previas
# ---------------------------------------------------------------------------------------------------------------------
.PHONY: _cfg _pc _cid
_cfg:
	[ -n "$(CONFIG)" ] && { [ -f "$(CONFIG)" ] || [ -f "$(RAIZ)/$(CONFIG)" ]; } || { echo "make: no existe la configuración «$(CONFIG)»; usar CONFIG=ruta" >&2; exit 1; }
_pc: _cfg
	[ "$(words $(PC))" = 1 ] || { echo "make: no pude deducir qué PC es esta con $(CONFIG) ($(if $(PC),coinciden varios nodos: $(PC),ningún node.<id> tiene una IP de esta máquina)); usar PC=n" >&2; exit 1; }
_cid:
	[ "$(CID)" = A ] || [ "$(CID)" = B ] || { echo "make: este PC no tiene controller asignado; usar CID=A o CID=B" >&2; exit 1; }

# ---------------------------------------------------------------------------------------------------------------------
# Compilar y firewall (una vez por PC)
# ---------------------------------------------------------------------------------------------------------------------
.PHONY: compilar compilar-todo compilar-mainserver compilar-detector compilar-aicontroller compilar-aiworker compilar-camara
compilar: _pc $(sort $(foreach r,$(ROLES),$(COMPILA_$(r)))) ## compila lo que corre esta PC (ROLES)
compilar-todo: compilar-mainserver compilar-detector compilar-aicontroller compilar-aiworker compilar-camara ## compila los 5 módulos
compilar-mainserver: ## mainserver-java (también la pasarela)
	cd "$(RAIZ)/mainserver-java" && ./build.sh
compilar-detector: ## detector-rust (necesita cargo)
	cd "$(RAIZ)/detector-rust" && ./compilar.sh
compilar-aicontroller: ## aicontroller-go (necesita go)
	cd "$(RAIZ)/aicontroller-go" && ./compilar.sh
compilar-aiworker: ## aiworker-cpp (necesita g++)
	cd "$(RAIZ)/aiworker-cpp" && ./compilar.sh
compilar-camara: ## camara-web-cpp
	cd "$(RAIZ)/camara-web-cpp" && ./compilar.sh

.PHONY: firewall
firewall: ## abre 7001-7208, 7601-7603 y 8080-8081/tcp (muestra el comando; aplicarlo: APLICAR=1)
	if command -v firewall-cmd >/dev/null 2>&1 && systemctl is-active --quiet firewalld 2>/dev/null; then
	  cmd="sudo firewall-cmd --add-port=7001-7208/tcp --add-port=7601-7603/tcp --add-port=8080-8081/tcp"
	elif command -v ufw >/dev/null 2>&1 && systemctl is-active --quiet ufw 2>/dev/null; then
	  cmd="sudo ufw allow 7001:7208/tcp && sudo ufw allow 7601:7603/tcp && sudo ufw allow 8080:8081/tcp"
	else
	  echo "no hay firewalld ni ufw activos: nada que abrir (en Windows: despliegue\\abrir-puertos.ps1 como administrador)"; exit 0
	fi
	echo "$$cmd"
	if [ "$(APLICAR)" = 1 ]; then eval "$$cmd"; else echo "(no aplicado; para aplicarlo: make firewall APLICAR=1)"; fi

# ---------------------------------------------------------------------------------------------------------------------
# Prueba de red
# ---------------------------------------------------------------------------------------------------------------------
.PHONY: red-escuchar red-probar corrida
red-escuchar: _pc ## prueba de red, paso 1: abre los puertos de esta PC (las 4 a la vez; Ctrl+C al terminar)
	cd "$(RAIZ)" && exec java despliegue/PruebaRed.java escuchar --config "$(CONFIG)" --id "$(PC)"
red-probar: _pc ## prueba de red, paso 2 (otra terminal): PING a todas las demás; todo debe decir OK
	cd "$(RAIZ)" && exec java despliegue/PruebaRed.java probar --config "$(CONFIG)" --id "$(PC)"
corrida: ## imprime un nombre de corrida nuevo; usarlo igual en las 4 PCs (CORRIDA=...)
	cd "$(RAIZ)" && bash despliegue/corrida.sh

# ---------------------------------------------------------------------------------------------------------------------
# Un proceso en primer plano (su propia terminal, Ctrl+C lo detiene)
# ---------------------------------------------------------------------------------------------------------------------
.PHONY: mainserver aicontroller aiworker camara pasarela importar-modelos
mainserver: _pc ## MainServer de esta PC (ALG, CORRIDA); abre el monitor, o SIN_VENTANA=1
	cd "$(RAIZ)" && exec bash despliegue/arrancar.sh mainserver "$(ALG)" "$(CORRIDA)" --config "$(CONFIG)" --id "$(PC)" $(call pasa,$(ARGS_MS_FG))
aicontroller: _pc _cid ## AIController de esta PC (CID=A|B); A importa antes los modelos
	$(FUNCS)
	[ "$$CID" != A ] || importar_modelos
	exec bash despliegue/arrancar.sh aicontroller "$$CID" --config "$$CONFIG" $(call pasa,$(ARGS_aicontroller))
aiworker: _cfg ## AIWorker (se conecta a todos los controllers del CONFIG)
	cd "$(RAIZ)" && exec bash despliegue/arrancar.sh aiworker --config "$(CONFIG)" $(call pasa,$(ARGS_aiworker))
camara: ## cámara web de esta laptop (MJPEG en el 8081)
	cd "$(RAIZ)" && exec bash despliegue/arrancar.sh camara -- --puerto "$(CAMARA_PUERTO)"
pasarela: _cfg ## pasarela web (8080)
	cd "$(RAIZ)" && exec bash despliegue/arrancar.sh pasarela --config "$(CONFIG)" --puerto "$(PASARELA_PUERTO)"
importar-modelos: ## importa los 2 modelos en el almacén de A (data/aicontroller-A); se puede repetir
	$(FUNCS)
	importar_modelos

# ---------------------------------------------------------------------------------------------------------------------
# En segundo plano: un rol (atómico) o todos los de esta PC (composición, en el orden del enunciado)
# ---------------------------------------------------------------------------------------------------------------------
ARRIBA_T := $(addprefix arriba-,$(ORDEN))
PARAR_T  := $(addprefix parar-,$(ORDEN))
LOG_T    := $(addprefix log-,$(ORDEN))
.PHONY: arriba parar estado estado-local $(ARRIBA_T) $(PARAR_T) $(LOG_T)

$(ARRIBA_T): arriba-%: _pc
	$(FUNCS)
	subir "$*"
$(PARAR_T): parar-%:
	$(FUNCS)
	bajar "$*"
$(LOG_T): log-%:
	$(FUNCS)
	[ -f "$$RUN/$*.log" ] || { echo "make: no hay $$RUN/$*.log" >&2; exit 1; }
	tail -n "$(or $(LINEAS),40)" "$$RUN/$*.log"

arriba: _pc ## arriba-<rol> de cada ROLES de esta PC, en orden (mainserver aicontroller aiworker camara pasarela)
	$(FUNCS)
	roles=" $(ROLES) "
	trap 'echo "make: arriba se detuvo; lo que ya arrancó sigue corriendo (ver make estado; detenerlo: make parar)" >&2' ERR
	[ -n "$(strip $(ROLES))" ] || { echo "make: esta PC no tiene roles (PC=$(PC)); usar ROLES=\"mainserver ...\"" >&2; exit 1; }
	for r in $(ORDEN); do case "$$roles" in *" $$r "*) subir "$$r" ;; esac; done
	echo "listo. Ver: make estado   Detener: make parar"

parar: ## parar-<rol> de todo lo que arrancó «make arriba», en orden inverso; FORZAR=1 si no cierra
	$(FUNCS)
	fallo=0
	for r in $$(printf '%s\n' $(ORDEN) | tac); do bajar "$$r" || fallo=1; done
	exit $$fallo

estado-local: ## procesos lanzados por «make arriba» en esta PC (sin consultar el clúster)
	$(FUNCS)
	estado_local
estado: ## estado-local y estado-cluster
	$(FUNCS)
	estado_local
	echo "clúster ($$CONFIG):"
	timeout 20 java despliegue/Admin.java --config "$$CONFIG" estado || echo "  no respondió (¿MainServers arriba?)"

# ---------------------------------------------------------------------------------------------------------------------
# Administración del clúster en marcha (desde cualquier PC, cuando los MainServer y los workers corren)
# ---------------------------------------------------------------------------------------------------------------------
ADMIN = cd "$(RAIZ)" && java despliegue/Admin.java --config "$(CONFIG)"
MODELO_D = modelo detector "$(DET_SHA)"
MODELO_E = modelo embeddings "$(EMB_SHA)"
.PHONY: estado-cluster catalogo modelos modelo-detector modelo-embeddings camara-agregar camara-propia alta
estado-cluster: _cfg ## las 4 instancias: activas y con el mismo hash
	$(ADMIN) estado
catalogo: _cfg ## personas y cámaras registradas
	$(ADMIN) catalogo
modelo-detector: _cfg ## activa el modelo del detector (DET_SHA)
	$(ADMIN) $(MODELO_D)
modelo-embeddings: _cfg ## activa el modelo de embeddings (EMB_SHA)
	$(ADMIN) $(MODELO_E)
modelos: _cfg ## modelo-detector y modelo-embeddings, en ese orden
	$(ADMIN) $(MODELO_D)
	$(ADMIN) $(MODELO_E)
camara-agregar: _cfg ## registra una cámara: CAM=2 NOMBRE="Laptop" URL=http://192.168.1.162:8081/video
	[ -n "$(CAM)" ] && [ -n "$(NOMBRE)" ] && [ -n "$(URL)" ] || { echo "make: faltan CAM, NOMBRE y URL" >&2; exit 1; }
	$(ADMIN) camara-agregar "$(CAM)" "$(NOMBRE)" "$(URL)"
camara-propia: _pc ## registra la cámara de ESTA PC (su IP sale del node del CONFIG): CAM=n [NOMBRE=...]
	$(FUNCS)
	[ -n "$(CAM)" ] || { echo "make: falta CAM (número de cámara, sin repetir)" >&2; exit 1; }
	read -r h _ <<< "$$(host_nodo)"
	java despliegue/Admin.java --config "$$CONFIG" camara-agregar "$(CAM)" "$(or $(NOMBRE),Camara$(CAM))" "http://$$h:$(CAMARA_PUERTO)/video"
alta: _cfg ## alta de una persona: PERSONA=Amir CAMARA=http://IP:8081  (o FOTOS="alta-Amir/*.jpg")
	[ -n "$(PERSONA)" ] && { [ -n "$(CAMARA)" ] || [ -n "$(FOTOS)" ]; } || { echo "make: faltan PERSONA y (CAMARA o FOTOS)" >&2; exit 1; }
	if [ -n "$(FOTOS)" ]; then cd "$(RAIZ)" && java despliegue/Admin.java --config "$(CONFIG)" alta "$(PERSONA)" $(FOTOS)
	else $(ADMIN) alta "$(PERSONA)" --camara "$(CAMARA)"; fi

# ---------------------------------------------------------------------------------------------------------------------
# Despliegue de una PC de cero, en pasos: cada paso es un objetivo que también se corre solo
# ---------------------------------------------------------------------------------------------------------------------
# La PC3 de Amir en la demo del 17 dic: sus tres procesos más la cámara web de su laptop.
AMIRE_ROLES ?= mainserver aicontroller aiworker camara
PASO = printf '\n== %s ==\n' "$$1"; shift; "$$@"
SUB  = $(MAKE) --no-print-directory -j1
.PHONY: deploy amire-deploy
deploy: _pc ## esta PC de cero: compilar, firewall, arriba, [camara-propia], estado (SIN_COMPILAR=1; REGISTRAR=1 CAM=n)
	paso() { $(PASO); }
	if [ "$(SIN_COMPILAR)" = 1 ]; then echo "(1/5 compilar omitido por SIN_COMPILAR=1)"; else paso "1/5 compilar" $(SUB) compilar; fi
	paso "2/5 firewall" $(SUB) firewall
	paso "3/5 arriba" $(SUB) arriba
	if [ "$(REGISTRAR)" = 1 ]; then paso "4/5 camara-propia" $(SUB) camara-propia; else echo "(4/5 camara-propia omitido; REGISTRAR=1 CAM=n lo registra)"; fi
	paso "5/5 estado" $(SUB) estado
amire-deploy: ## deploy de la PC3 de Amir (AMIRE_ROLES: mainserver aicontroller aiworker camara)
	$(SUB) deploy PC=3 ROLES="$(AMIRE_ROLES)"
