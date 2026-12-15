#!/usr/bin/env bash
# Cliente Android. El núcleo (Java puro) se compila y se prueba solo con el JDK; el APK, con el wrapper de Gradle y el
# SDK de Android (plataforma 36, build-tools 36). La app no usa ninguna biblioteca.
#
#   ./build.sh                 compila el núcleo en build/nucleo
#   ./build.sh test            pruebas del núcleo en la JVM
#   ./build.sh integracion [vr|tendermint|narwhal|hotstuff ...]
#                              pruebas contra MainServer real (4 instancias en 127.0.0.1) con cada algoritmo
#                              pedido; sin argumentos, los cuatro (unos 4 min). Compila ../mainserver-java en una
#                              carpeta propia, sin tocarla.
#   ./build.sh servidor [base] clúster de desarrollo en memoria (clientes base+1.., archivos base+201..; base 17000)
#   ./build.sh apk             APK de depuración: app/build/outputs/apk/debug/app-debug.apk
#
# Gradle necesita un JDK que Gradle admita (probado con 17): JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./build.sh apk
# local.properties (no se sube ni va al zip) indica el SDK: sdk.dir=/ruta/al/Android/Sdk
# VIGIA_TRABAJO: carpeta para las pruebas de integración (configuración, datos y registros de los nodos).
set -euo pipefail
cd "$(dirname "$0")"

# El classpath se separa con «;» en Windows y con «:» en el resto.
if [ "${OS:-}" = Windows_NT ]; then SEP=';'; else SEP=':'; fi

NUCLEO=build/nucleo
PRUEBAS=build/pruebas

compilar() {
  rm -rf "$NUCLEO" "$PRUEBAS"
  mkdir -p "$NUCLEO" "$PRUEBAS"
  javac --release 17 -Xlint:all -encoding UTF-8 -d "$NUCLEO" $(find nucleo/src/main/java -name '*.java')
}

compilar_pruebas() {
  compilar
  javac --release 17 -encoding UTF-8 -cp "$NUCLEO" -d "$PRUEBAS" $(find nucleo/src/test/java -name '*.java')
}

case "${1:-nucleo}" in
  nucleo)
    compilar
    echo "núcleo compilado en $NUCLEO"
    ;;
  test)
    compilar_pruebas
    java -cp "$NUCLEO$SEP$PRUEBAS" vigia.TodasLasPruebas
    ;;
  integracion)
    compilar_pruebas
    trabajo="${VIGIA_TRABAJO:-$(mktemp -d)}"
    mkdir -p "$trabajo/mainserver"
    javac --release 17 -encoding UTF-8 -d "$trabajo/mainserver" $(find ../mainserver-java/src/main/java -name '*.java')
    shift
    java -cp "$NUCLEO$SEP$PRUEBAS" vigia.IntegracionMainServer "$trabajo/mainserver" "$trabajo" "$@"
    ;;
  servidor)
    compilar_pruebas
    shift
    exec java -cp "$NUCLEO$SEP$PRUEBAS" vigia.ServidorDesarrollo "$@"
    ;;
  apk)
    ./gradlew :app:assembleDebug
    echo "APK: $PWD/app/build/outputs/apk/debug/app-debug.apk"
    ;;
  *)
    echo "uso: $0 [nucleo|test|integracion [algoritmo ...]|servidor [base]|apk]"
    exit 2
    ;;
esac
