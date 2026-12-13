# Detalle del algoritmo del detector

Complementa `docs/interfaces.md` §6 y §7 (congelados) con lo que esos apartados no fijan: redondeos,
interpolación y orden. **No los reemplaza**: si algo aquí contradice a `docs/`, manda `docs/` y se avisa.
La referencia Java (`referencia/`) y la biblioteca Rust (`src/`) implementan esto por separado y deben coincidir.

Estado: propuesta del responsable del detector; falta que la vea Aaron (frontera §6).

## 1. Carga del modelo (CUBW v2)

Todo big-endian. `det_crear` devuelve `NULL` (JNI: `0`) si algo de esto falla:

- magia `CUBW`, versión 2, `tipoModelo` 1, `canales` 1, `alto` y `ancho` (la ventana, `Hv × Wv`) en [8, 128];
- `normalización` 0 (`x = píxel / 255`), `salidaNormalizada` 0;
- `caraMínPx` finito y en [8, 1920]; `factorEscala` finito y en [1,05, 4]; `nmsIoU` finito y en [0, 1];
- capas (códigos de v1: LINEAR 0, CONV 1, FLATTEN 2, MAXPOOL 3; activación 0 RELU, 1 SIGMOID, 2 TANH,
  3 LINEAR), con las formas encadenadas coherentes desde `1 × Hv × Wv`; pesos finitos; sin bytes sobrantes;
- `capaSalida` dentro de rango y su salida son 2 logits (clase 1 = cara). Solo se evalúan las capas
  `0..capaSalida`.

Formato de cada capa (después de `i32 capas`):

```
CONV:    i32 tipo=1, act, canalesEnt, altoEnt, anchoEnt, salidas, k, paso, relleno,
         f32 pesos[salidas][canalesEnt][k][k], f32 sesgo[salidas]
LINEAR:  i32 tipo=0, act, nEnt, nSal, f32 pesos[nEnt][nSal], f32 sesgo[nSal]
MAXPOOL: i32 tipo=3, canales, altoEnt, anchoEnt, k, paso
FLATTEN: i32 tipo=2
```

Conversión a totalmente convolucional (§7.2): la `LINEAR` que sigue a un `FLATTEN` de `C×H×W` es una
convolución de `nSal` filtros `C×H×W` con `conv[o][c][h][w] = lineal[(c·H + h)·W + w][o]`; las `LINEAR`
siguientes son convoluciones 1×1. Paso total `S` = producto de los pasos de CONV y MAXPOOL.
MAXPOOL no rellena: `salida = (entrada − k) / paso + 1` (división entera). CONV: `(entrada + 2·relleno − k) / paso + 1`.

## 2. Escalas

En `double` (los valores `f32` de la cabecera se amplían a `double` sin redondear):

```
cara = caraMínPx
mientras cara <= min(W, H):
    f  = Wv / cara
    rw = floor(W · f + 0,5)        rh = floor(H · f + 0,5)
    si rw >= Wv y rh >= Hv: procesar la escala (rw, rh)
    cara = cara · factorEscala
```

Si no hay ninguna escala (frame más chico que `caraMínPx`), el resultado es 0 cajas, no un error.

## 3. Reducción bilineal

Centros de píxel, sin filtro antialias, sin redondear el resultado (se queda en coma flotante). Para el eje x
(el eje y es igual con `H`, `rh`):

```
sx = (x + 0,5) · (W / rw) − 0,5       recortado a [0, W − 1]
x0 = floor(sx)    x1 = min(x0 + 1, W − 1)    fx = sx − x0
v  = (1 − fy)·((1 − fx)·p[y0][x0] + fx·p[y0][x1]) + fy·((1 − fx)·p[y1][x0] + fx·p[y1][x1])
entrada de la red = v / 255
```

## 4. Mapa de puntuaciones y candidatas

La red sobre la imagen reducida da un mapa de 2 canales. La puntuación de la celda `(i, j)` es
`p = 1 / (1 + exp(l0 − l1))`, convertida a `f32`. Es candidata si `p >= umbral` (comparación en `f32`).

La celda `(i, j)` corresponde a la ventana con esquina `(j·S, i·S)` en la imagen reducida. En el frame original:

```
x     = floor(j·S · (W / rw) + 0,5)        y    = floor(i·S · (H / rh) + 0,5)
ancho = floor(Wv · (W / rw) + 0,5)         alto = floor(Hv · (H / rh) + 0,5)
```

Luego se recorta al frame (`x2 = min(x + ancho, W)`, `ancho = x2 − x`; igual en y). **La caja es la ventana
detectada**: no se encoge. (Los positivos de D-33 son recortes de 1,2 veces la cara, así que la caja incluye ese
margen.)

## 5. NMS

Voraz sobre las candidatas de **todas** las escalas juntas, ordenadas por puntuación descendente; los empates
quedan en el orden de generación (escala, luego fila `i`, luego columna `j`). Se toma la primera que quede y se
eliminan las que tengan `IoU > nmsIoU` con ella. IoU en `double` sobre las cajas enteras ya recortadas.
El resultado son las primeras `max_cajas` supervivientes, en ese orden.

## 6. Recorte de 64×64

Para cada caja final, con enteros:

```
L  = floor(1,2 · max(ancho, alto) + 0,5)
ox = floorDiv(2·x + ancho − L, 2)          oy = floorDiv(2·y + alto − L, 2)
```

El cuadrado `L × L` con esquina `(ox, oy)` se lee replicando los bordes
(`q[v][u] = frame[clamp(oy + v, 0, H − 1)][clamp(ox + u, 0, W − 1)]`) y se reduce a 64×64 con la bilineal de §3
(con `W = H = L`, `rw = rh = 64`). Píxel de salida: `floor(v + 0,5)` recortado a [0, 255]. No se divide por 255.

## 7. Argumentos y errores

- `det_detectar` devuelve `-1` si algún puntero es nulo (`cajas` y `recortes` pueden serlo solo si
  `max_cajas = 0`), si `ancho` o `alto` son 0, si el lado mayor supera 1920 o el menor 1080, o si `umbral` es NaN.
- `-2` handle nulo o inválido. `-3` error interno (ningún pánico cruza la frontera FFI).
- JNI: además `-1` si `gris.length < ancho·alto`, `cajas.length != 4·max` o `recortes.length != 4096·max`.

## 8. Golden (prueba obligatoria de §6.3)

Los genera `referencia/` y los comprueba la prueba de Rust. Un caso es una carpeta
`pruebas/golden/<caso>/` con, todo big-endian:

| Archivo | Contenido |
| --- | --- |
| `modelo.cubw` | CUBW v2 de detector |
| `frame.gris` | `i32 ancho`, `i32 alto`, `u8[ancho·alto]` |
| `esperado.bin` | `f32 umbral`, `i32 max_cajas`, `i32 n`, `n ×` (`i32 x`, `i32 y`, `i32 ancho`, `i32 alto`, `f32 puntuación`), `n ×` `u8[4096]` |

Tolerancias: mismo `n`, cajas ±1 px, puntuación ±1e-4, cada píxel del recorte ±1. Los casos usan modelos
pequeños (cada carpeta por debajo de 300 KB) y deben cubrir: varias escalas, NMS que elimina algo, una caja
pegada al borde (recorte con réplica), `max_cajas` menor que las supervivientes, un caso sin cajas y al menos
uno con conv → maxpool → conv → flatten → lineal → lineal.

## 9. Arquitectura de partida

La biblioteca acepta cualquier cadena de capas que cumpla §1. Para entrenar se parte de esta (sin relleno, para
que la evaluación totalmente convolucional sea exactamente la clasificación de cada ventana), que la validación
en PyTorch puede ajustar:

```
entrada 1×24×24
CONV 16 filtros 3×3, paso 1, RELU      → 16×22×22
MAXPOOL 2×2, paso 2                    → 16×11×11
CONV 32 filtros 4×4, paso 1, RELU      → 32×8×8
MAXPOOL 2×2, paso 2                    → 32×4×4
FLATTEN
LINEAR 512 → 64, RELU
LINEAR 64 → 2, LINEAR                  (capaSalida)
```

Paso total 4. Cabecera: `caraMínPx` 40, `factorEscala` 1,25, `nmsIoU` 0,3.

**Modelo entrenado el 13 dic** (esta arquitectura, `c16k3,p2,c32k4,p2,f,l64,l2`, 41 346 parámetros): datasets
de `entrenamiento/compilar.sh preparar` con semilla 42 y `entrenamiento/ronda-completa.sh` (30 épocas, semilla
1, dos rondas con minería de falsos positivos). En 500 imágenes de validación de WIDER FACE a 640×480 con 1 a 5
caras: con puntuación mínima 0,8 encuentra el 73 % de las caras con 0,41 falsos positivos por imagen; con 0,877,
el 69 % con 0,20; con 0,9, el 68 % con 0,16 (D-35). Falta medirlo con nuestras cámaras. Las cifras que estaban
aquí de un "modelo del 8 dic" no tenían respaldo (no hay archivo de ese modelo).

## 10. Datos de entrenamiento iguales a los de inferencia

Para que la red vea al entrenar lo mismo que al detectar:

- Gris con la luma que usa `MainServer` (`camaras/ImagenGris`): `(77·R + 150·G + 29·B + 128) >> 8`.
- Positivos y negativos se recortan y se reducen a 24×24 con la bilineal de §3 (sin antialias) y el redondeo de
  §6. Para los positivos, `L` y `(ox, oy)` salen de la caja anotada como en §6.
- En CUBS v1 (`docs/interfaces.md` §7.5) la etiqueta es 1 para cara y 0 para no cara.

## 11. Casos límite

- El relleno de una CONV son ceros alrededor del mapa de la imagen reducida completa, no de cada ventana.
- Los rangos de la cabecera (§1) se comparan en `f32` (en `double`, el `f32` 1,05 quedaría fuera de `[1,05, 4]`).
- También se rechaza al cargar: `relleno >= k`, un FLATTEN sobre un tensor ya plano y un FLATTEN de salida sin
  densa detrás (salvo `2×1×1`). Se acepta una salida convolucional `2×1×1` sin FLATTEN.
- Una candidata cuya caja queda vacía al recortarla al frame se descarta.
- El handle se comprueba antes que los argumentos (`-2` antes que `-1`).
- La biblioteca usa `min(4, núcleos)` hilos por llamada; se cambia con la variable de entorno `DETECTOR_HILOS`,
  leída en `det_crear`. El resultado no depende del número de hilos.
