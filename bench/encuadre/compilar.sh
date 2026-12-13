#!/usr/bin/env sh
# Compila la medición del encuadre y el preparador del dataset de embeddings (solo JDK 17+). Usa las clases de producción de mainserver-java (Detector,
# ImagenGris) por -sourcepath, para medir con el mismo código que corre en MainServer. Salida en build/.
# Uso: ./compilar.sh            compila
#      ./compilar.sh pruebas    compila y corre las pruebas (no necesitan la biblioteca del detector)
#      java --enable-native-access=ALL-UNNAMED -cp build encuadre.MedirEncuadre --lib <libdetector.so> \
#           --modelo <detector.cubw> --celeba <img_align_celeba> [--n 2000] [--umbral 0,86] [--salida data/encuadre]
#      DETECTOR_HILOS=1 java --enable-native-access=ALL-UNNAMED -cp build encuadre.PrepararEmbeddings \
#           --lib <libdetector.so> --modelo <detector.cubw> --celeba <img_align_celeba> \
#           --identidades <identity_CelebA.txt> [--equipo <carpeta>] [--salida data/dataset-emb]   (D-33)
set -e
cd "$(dirname "$0")"
rm -rf build
mkdir -p build
javac --release 17 -Xlint:all,-serial -Werror -encoding UTF-8 -sourcepath ../../mainserver-java/src/main/java \
  -d build $(find src pruebas -name '*.java')
echo "compilado en build/"
if [ "${1:-}" = pruebas ]; then java -cp build encuadre.PruebasEncuadre; fi
