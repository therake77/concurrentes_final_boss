#!/usr/bin/env bash
# Funciones comunes de los scripts de despliegue. Se carga con «source», no se ejecuta.

# Raíz del repo: la carpeta que contiene despliegue/.
RAIZ="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

es_windows() { [ "${OS:-}" = Windows_NT ]; }

# Extensión de los ejecutables nativos (Go, C++).
EXT=""
es_windows && EXT=".exe"

# Clases de MainServer y de la pasarela (se compilan con mainserver-java/build.sh).
CLASES_MS="mainserver-java/build/classes"

# ---------------------------------------------------------------------------------------------------------------
# Cómo se lanza cada proceso del sistema. Es la ÚNICA tabla: arrancar.sh la usa. Las rutas son relativas a la raíz
# del repo y son las que dejan los scripts de compilación de cada módulo (compilar.sh/.bat, build.sh).
# ---------------------------------------------------------------------------------------------------------------
# Archivo que debe existir para poder lanzar el proceso, y con qué compilarlo.
archivo_de() {
  case "$1" in
    mainserver|pasarela) echo "$CLASES_MS/mainserver/node/Main.class" ;;
    aicontroller)        echo "aicontroller-go/build/aicontroller$EXT" ;;
    aiworker)            echo "aiworker-cpp/build/aiworker$EXT" ;;
    camara)              echo "camara-web-cpp/build/camara-web$EXT" ;;
  esac
}
compilar_con() {
  case "$1" in
    mainserver|pasarela) echo "(cd mainserver-java && ./build.sh)" ;;
    aicontroller)        echo "(cd aicontroller-go && ./compilar.sh)   [Windows: compilar.bat]" ;;
    aiworker)            echo "(cd aiworker-cpp && ./compilar.sh)   [Windows: compilar.bat]" ;;
    camara)              echo "(cd camara-web-cpp && ./compilar.sh)   [Windows: compilar.bat]" ;;
  esac
}

# Direcciones IPv4 de esta máquina, una por línea, sin repetir (incluye 127.0.0.1).
ips_locales() {
  # cada fuente puede faltar o fallar (hostname -I no existe en macOS ni en Git Bash): se prueban todas
  local salida
  salida="$(
    echo 127.0.0.1
    if command -v hostname >/dev/null 2>&1; then { hostname -I 2>/dev/null || true; } | tr ' ' '\n'; fi
    if command -v ip >/dev/null 2>&1; then
      { ip -4 -o addr show 2>/dev/null || true; } | sed -n 's/.* inet \([0-9.]*\)\/.*/\1/p'
    fi
    if command -v ifconfig >/dev/null 2>&1; then
      { ifconfig 2>/dev/null || true; } | sed -n 's/.*inet \(addr:\)\{0,1\}\([0-9][0-9.]*\).*/\2/p'
    fi
    if es_windows && command -v ipconfig >/dev/null 2>&1; then
      { ipconfig 2>/dev/null || true; } | tr -d '\r' | sed -n 's/.*IPv4[^:]*: *\([0-9.]*\).*/\1/p'
    fi
  )" || true
  echo "$salida" | { grep -E '^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$' || true; } | sort -u
}

# Líneas «id host puertoClientes puertoConsenso puertoArchivos» de un archivo de configuración.
nodos_de_config() {
  sed -n 's/^node\.\([0-9][0-9]*\)=\([^:]*\):\([0-9]*\):\([0-9]*\):\([0-9]*\)[[:space:]]*$/\1 \2 \3 \4 \5/p' "$1" | tr -d '\r'
}

# Líneas «host puerto» de los ai.controller.<n>=host:puerto del archivo (puerto = el de los MainServer).
controllers_de_config() {
  sed -n 's/^ai\.controller\.[0-9][0-9]*=\([^:]*\):\([0-9]*\)[[:space:]]*$/\1 \2/p' "$1" | tr -d '\r'
}

# ¿Hay algo escuchando en 127.0.0.1:puerto?
puerto_ocupado() {
  (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null
}

# Ruta absoluta (con barras normales, que Java entiende en Windows) de un archivo o carpeta existente o por crear.
ruta_abs() {
  local p="$1"
  case "$p" in /*|[A-Za-z]:*) ;; *) p="$PWD/$p" ;; esac
  if command -v cygpath >/dev/null 2>&1; then cygpath -m "$p"; else echo "$p"; fi
}

# ¿El host es un marcador de posición de la tabla de IPs pendiente (p. ej. 192.168.X.PC1)?
es_marcador() {
  case "$1" in *.X.*|*PC[0-9]*) return 0 ;; *) return 1 ;; esac
}
