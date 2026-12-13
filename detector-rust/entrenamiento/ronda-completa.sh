#!/usr/bin/env bash
# Entrenamiento completo del detector (D-33): ronda 1, minería de falsos positivos, ronda 2 y evaluación.
#
#   ./ronda-completa.sh <carpeta de datos externa> <carpeta de salida> [arquitectura]
#
# La carpeta externa (fuera del repositorio; WIDER FACE no se redistribuye) debe tener los datasets que escribe
# ./compilar.sh preparar <anotaciones> <WIDER_train/images> <carpeta externa>:
#   datasets/det-entrenamiento.cubs  datasets/det-validacion.cubs
#   descargas/wider/WIDER_train/images/  descargas/wider/wider_face_split/wider_face_train_bbx_gt.txt
#   validacion/particion.json   (listas "entrenamiento" y "validacion" de nombres de imagen)
# Variables: EPOCAS (30), HILOS (8), SEMILLA (1).
set -euo pipefail
if [ $# -lt 2 ]; then
  sed -n '2,11p' "$0"
  exit 2
fi
DATOS=$(cd "$1" && pwd)
mkdir -p "$2"
SALIDA=$(cd "$2" && pwd)
ARQUITECTURA=${3:-c16k3,p2,c32k4,p2,f,l64,l2}
EPOCAS=${EPOCAS:-30}
HILOS=${HILOS:-8}
SEMILLA=${SEMILLA:-1}
cd "$(dirname "$0")"
./compilar.sh >/dev/null
# Copia de las clases: recompilar mientras corre no rompe el proceso.
CLASES=$SALIDA/clases
rm -rf "$CLASES"
cp -r build/clases "$CLASES"
J=(java -Xmx4g -XX:+UseParallelGC -XX:ParallelGCThreads=4 -Djava.awt.headless=true -cp "$CLASES")

ANOTACIONES=$DATOS/descargas/wider/wider_face_split/wider_face_train_bbx_gt.txt
IMAGENES=$DATOS/descargas/wider/WIDER_train/images
PARTICION=$DATOS/validacion/particion.json
COMUN=(--entrenamiento "$DATOS/datasets/det-entrenamiento.cubs" --validacion "$DATOS/datasets/det-validacion.cubs"
  --arquitectura "$ARQUITECTURA" --epocas "$EPOCAS" --zoom 0.1 --hilos "$HILOS" --semilla "$SEMILLA")

echo "== ronda 1"
"${J[@]}" detector.entrenamiento.Entrenar "${COMUN[@]}" --salida "$SALIDA/ronda1"
echo "== minería"
"${J[@]}" detector.entrenamiento.Minar --modelo "$SALIDA/ronda1/detector.cubw" --anotaciones "$ANOTACIONES" \
  --imagenes "$IMAGENES" --particion "$PARTICION" --excluir validacion --salida "$SALIDA/negativos-minados.cubs" \
  --maximo 40000 --por-imagen 12 --hilos "$HILOS"
echo "== ronda 2"
"${J[@]}" detector.entrenamiento.Entrenar "${COMUN[@]}" --mineria "$SALIDA/negativos-minados.cubs" \
  --negativos-por-positivo 4 --salida "$SALIDA/ronda2" --modelo "$SALIDA/detector.cubw"
for ronda in "ronda1/detector.cubw" "detector.cubw"; do
  echo "== evaluación de $ronda (frames de hasta 640x480, 1 a 5 caras)"
  "${J[@]}" detector.entrenamiento.Evaluar --modelo "$SALIDA/$ronda" --anotaciones "$ANOTACIONES" \
    --imagenes "$IMAGENES" --particion "$PARTICION" --parte validacion --escalar 640x480 --caras 1-5 --hilos "$HILOS"
done
