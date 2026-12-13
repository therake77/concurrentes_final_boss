# Modelos del detector

Pesos de la red del detector de rostros en formato CUBW (`docs/interfaces.md` §7). El nombre del archivo es su
SHA-256 en hexadecimal, que es como lo buscan `MainServer` (clave `detector.modelos`, que apunta a esta carpeta)
y `MODEL_ACTIVATE` (tipo 1, detector).

## `44c80e6af1f08ad9481707dda601fd891e7115a64dda5083e7a2366070799cca.cubw`

- **Qué es:** el detector entrenado el 13/12/2026 (162 KB, 41 346 parámetros).
- **Arquitectura:** `c16k3,p2,c32k4,p2,f,l64,l2`, ventana 24×24 en gris; cabecera `caraMínPx` 40,
  `factorEscala` 1,25, `nmsIoU` 0,3 (`detector-rust/ALGORITMO.md` §9).
- **Cómo se entrenó:** datasets de `detector-rust/entrenamiento/compilar.sh preparar` (WIDER FACE train, semilla
  42) y `entrenamiento/ronda-completa.sh` (30 épocas, semilla 1, dos rondas con minería de falsos positivos).
- **Resultado** en 500 imágenes de validación de WIDER FACE a 640×480 con 1 a 5 caras (IoU de acierto 0,5):

  | Puntuación mínima | Caras encontradas | Falsos positivos por imagen | Precisión |
  | --- | --- | --- | --- |
  | 0,80 | 73,1 % | 0,41 | 73,6 % |
  | 0,877 | 69,2 % | 0,20 | — |
  | 0,90 | 67,6 % | 0,16 | 86,6 % |
  | 0,95 | 62,4 % | 0,08 | 92,8 % |

  El equipo acordó una puntuación mínima de 0,85–0,9 (D-35). Falta medirlo con nuestras cámaras.

## Uso

```
# en la configuración del clúster
detector.modelos=mainserver-java/modelos
detector.umbral=0.86
```

Después, un cliente de administración activa el modelo con `MODEL_ACTIVATE` (tipo 1 y el SHA-256 de arriba). Para
comprobar el archivo: `sha256sum` (Linux) o `certutil -hashfile <archivo> SHA256` (Windows).

## Licencia

Los pesos se derivan de WIDER FACE, que es solo para investigación no comercial. Aquí van únicamente los pesos,
para uso académico del curso; las imágenes y los datasets CUBS **no** entran al repositorio (D-33).
