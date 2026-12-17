# Modelo de embeddings (emb-v1) — 16 dic 2026

CNN de D-10: gris 64×64 → embedding de 128 normalizado. Pesos en CUBW v2. No incluye fotos del equipo.

## Archivos

| Archivo | Qué es | SHA-256 |
| --- | --- | --- |
| emb-v1-d33-1000.cubw | 1 000 identidades × 20 fotos (dataset de D-33). GPU. Referencia | 5edd481b67249d7212f89e2c395674544b48d8d66dfde8f94a2f9b4737c40287 |
| emb-v1-ampliado-5000.cubw | **Oficial (D-38)**: igual, con 5 000 identidades. GPU | 0e020603229bcd636e39174f3ffb5255a1ef2e15716727502e70ea811fe05f37 |
| emb-v1-distribuido-cpu.cubw | Entrenado desde cero por AIController + 4 AIWorker. Prueba del flujo, no para producción | c28e558b084510a676214d82b5e8b8d40b351f3ea0a3bfe919d2352a0afbda56 |
| detalles.zip | Código de entrenamiento, métricas CSV y registros | |

## Exactitud

200 identidades que ninguna red vio, 10 fotos cada una. Embeddings calculados por el AIWorker (C++) con `bench/exactitud-n`.

| Modelo | Exactitud (pares) | EER | AUC | TAR con FAR ≤ 1 % |
| --- | --- | --- | --- | --- |
| d33-1000 | 84,4 % | 16,1 % | 0,917 | 49,1 % |
| ampliado-5000 | 87,5 % | 12,6 % | 0,942 | 57,3 % |
| distribuido-cpu | 76,3 % | 24,3 % | 0,844 | 29,0 % |

### Umbral: no usar el de pares

El umbral de pares (0,159 en d33-1000) compara foto contra foto. Contra una galería de 10 personas acepta al 82 % de los
desconocidos. Con el umbral ajustado a una galería de n personas (5 fotos de alta):

| n | umbral | d33: identifica bien / acepta desconocidos | ampliado: ídem |
| --- | --- | --- | --- |
| 5 | 0,35 | 79,6 % / 8,5 % | 86,1 % / 8,4 % |
| 10 | 0,40 | 71,5 % / 8,7 % | 79,5 % / 9,1 % |
| 20 | 0,43 (ampliado 0,42) | 64,7 % / 10,1 % | 75,4 % / 12,0 % |

Estos umbrales se eligieron con los mismos datos con que se miden: son algo optimistas. Falta medirlos con las cámaras.

## Entrenamiento en GPU (RTX 4070 Ti, PyTorch 2.15)

- d33-1000: 80 épocas en 45 s. ampliado-5000: 60 épocas en 172 s.
- SGD con momento 0,9 (Nesterov), lote 128, tasa máxima 0,05 (OneCycle), decaimiento 2e-3, semilla 42, aumentos de D-33.
- Softmax con margen coseno (margen 0,3; escala 15) y BatchNorm solo al entrenar, fundido en los pesos al exportar.
- Hiperparámetros elegidos con otras 200 identidades, distintas de las de entrenamiento y de validación.
- Comprobado: el AIWorker y PyTorch dan los mismos vectores (diferencia máxima 5e-7).

## Entrenamiento distribuido del sistema (CPU i7-13700, 24 hilos, todo en una PC)

Corrida completa: 4 workers × 6 hilos, 25 épocas, lote 32, tasa 0,01: **unos 25 min** (60,4 s por época).
Se mató un worker en la época 12: siguió con 3 y lo reincorporó al volver, sin perder el trabajo.

Tiempo por época con lote 128 y 20 000 muestras (2 épocas por modo; incluye validación y checkpoint):

| Modo | s por época | Aceleración | 25 épocas | 80 épocas |
| --- | --- | --- | --- | --- |
| Secuencial (1 hilo) | 273,9 | 1,0 | 1 h 54 min | 6 h 5 min |
| 1 worker, 24 hilos | 46,2 | 5,9 | 19 min | 1 h 2 min |
| 2 workers × 12 hilos | 49,6 | 5,5 | 21 min | 1 h 6 min |
| 4 workers × 6 hilos | 49,1 | 5,6 | 20 min | 1 h 5 min |

Las columnas de 25 y 80 épocas son proyecciones. En una sola PC más workers no aceleran, porque comparten los mismos
núcleos; la ganancia entre PCs hay que medirla en la LAN.

Con lote 128 y tasa 0,01 (los valores por omisión de `bancoia`) la pérdida casi no bajó en 2 épocas. La corrida completa
usó lote 32. En GPU, una receta equivalente a la del sistema se estancó con lote 32 y tasa 0,02 o mayor.

## Decidido (D-38, 17 dic)

Ratificados: pesos de PyTorch como oficiales, margen coseno, 5 000 identidades y umbral 0,40. Los integrantes no
entran al entrenamiento: se dan de alta en el momento. Abajo, los puntos tal como se plantearon.

### Puntos planteados

1. Los pesos oficiales salen de PyTorch, no del sistema; D-23 prevé PyTorch solo como validación.
2. Margen coseno en vez de softmax simple (D-10).
3. ¿Pasar de 1 000 a 5 000 identidades (D-33)?
4. Faltan las 20 fotos por integrante (D-10, D-33).
5. CelebA vino de la réplica `flwrlabs/celeba` (202 599 fotos, 10 177 identidades), porque el Drive oficial agotó su cuota.
   Sus números de identidad son otros, así que el CUBS no sale igual byte a byte que con el original.

Datasets: emb-entrenamiento.cubs 147daca5336f932b5a332e0d937819cf0cb581f09049de29f17ec43ea2b2a48a,
emb-validacion.cubs 472bd63e09a6fc2e1d6d58b0a6c1c18dd9511fb6bde3b83925c3d0fee4c07e16. No se suben: la licencia de CelebA
(investigación no comercial) no permite redistribuirlos.

## Uso

    aicontroller importar --datos data/ai-A emb-v1-ampliado-5000.cubw

Después, activarlo con `MODEL_ACTIVATE` (tipo 2 y su SHA-256).
