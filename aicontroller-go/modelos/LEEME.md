# Modelos de embeddings

Pesos de la red de embeddings en formato CUBW v2 (`docs/interfaces.md` §7), tipo 2, entrada 64×64 en gris, salida de
128 normalizada a longitud 1. El nombre de cada archivo es su SHA-256 en hexadecimal. Los `MainServer` no los leen: se
importan en los `AIController`, que los reparten a los `AIWorker`.

## `0e020603229bcd636e39174f3ffb5255a1ef2e15716727502e70ea811fe05f37.cubw` (el que se usa)

- **Qué es:** `emb-v1-ampliado-5000`, 5 000 identidades de CelebA (4,0 MB, 1 004 424 parámetros).
- **Arquitectura:** `emb-v1` de `cubw/arquitecturas.go`; solo cambia la capa de clasificación, que no se usa al
  reconocer.
- **Cómo se entrenó:** en GPU con PyTorch (172 s) y exportado a CUBW. Softmax con margen, no el simple de D-10.
- **Resultado:** 87,5 % de exactitud en pares de fotos de 200 personas que ninguna red vio, con los embeddings
  calculados por el `AIWorker` en C++ (coseno ≥ 0,9999997 frente a PyTorch).
- **Oficial (D-38, 17/12/2026):** se usa este modelo en lugar del de 1 000 identidades de D-33, y se aceptan pesos
  entrenados en PyTorch como pesos oficiales (D-23 los preveía solo como validación).
- Resumen del entrenamiento y detalles (código de PyTorch, registros, CSV): `entrega/RESUMEN.md` y
  `entrega/detalles.zip` (el `.zip` no entra al zip de entrega).

## `5edd481b67249d7212f89e2c395674544b48d8d66dfde8f94a2f9b4737c40287.cubw`

- **Qué es:** `emb-v1-d33-1000`, las 1 000 identidades del dataset oficial de D-33 (1,9 MB, 488 424 parámetros).
- **Cómo se entrenó:** igual que el anterior, en GPU (45 s).
- **Resultado:** 84,4 % en la misma validación. Se conserva como referencia.

## Umbral de similitud

Con una galería de 10 personas, alrededor de **0,40** (`reconocimiento.umbral`). El calibrado con pares (0,159)
aceptaría al 82 % de los desconocidos. Con 0,40, el de 5 000 identifica bien al 79,5 % y acepta al 9,1 % de los
desconocidos; el de 1 000, 71,5 % y 8,7 %.

Primera prueba con una cámara web (17/12/2026, una persona): con 6 fotos de alta casi iguales, solo la pose de las
fotos superaba el umbral (0,89; las demás, de 0,17 a 0,39); con 9 fotos variadas (ángulos y distancias distintos),
la reconocía al moverse (0,64 y 0,68). **Las fotos de alta tienen que ser variadas.** Falta medir el umbral con
cámaras reales y con personas que no estén dadas de alta (falsos positivos).

## Uso

```
aicontroller importar --datos data/ai-A aicontroller-go/modelos/0e020603229bcd636e39174f3ffb5255a1ef2e15716727502e70ea811fe05f37.cubw
```

Basta con importarlo en un controller: el otro lo pide solo. Después se activa con `MODEL_ACTIVATE` (tipo 2 y el
SHA-256 de arriba), desde el panel Administración del cliente web o con
`java despliegue/Admin.java modelo embeddings <archivo o sha>`. Para comprobar un archivo: `sha256sum` (Linux) o
`certutil -hashfile <archivo> SHA256` (Windows).

## Licencia

Los pesos se derivan de CelebA, que es solo para investigación no comercial. Aquí van únicamente los pesos, para uso
académico del curso; las imágenes y los datasets CUBS **no** entran al repositorio (D-33).
