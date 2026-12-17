# Máquina de estados de `MainServer`

Estado: **CONGELADO v1 (7 dic); v1.1 (17 dic): origen de la activación de modelos (§1).** Contrato de las entradas del log: formato, reglas de aplicación, resultados,
forma canónica del estado y kit de prueba. Lo aplican las 4 instancias y lo leen los clientes (Android y web).
Una implementación es correcta si reproduce el kit (§7). Decisiones de fondo: D-3, D-10, D-11, D-12, D-15.

## 1. Sobre e idempotencia

Toda entrada es un sobre: `u8 tipoEntrada | str origen | u64 seq | cuerpo` (el cuerpo ocupa el resto, sin
largo). Formatos de `interfaces.md` §1.

- `origen + seq` es la clave de idempotencia. Formato de `origen`:
  - instancias: `ms<id>-<arranqueMs>`, `seq` desde 1 por arranque (un reinicio cambia el origen);
  - clientes: `<idCliente>-<arranqueMs>` (`interfaces.md` §2.1);
  - activación de modelos: `modelo-<primeros 16 hex del sha>-v<versión que tendrá el modelo>`, `seq` = número de
    intento. Las instancias que activan el mismo modelo a la vez ven la misma versión vigente y chocan (una sola
    entrada tiene efecto); volver más tarde a un modelo anterior es otra versión y otra clave. (v1.1, 17 dic: sin
    `-v…` la clave dependía solo del sha y un modelo ya activado nunca más podía reactivarse: el reintento se
    tomaba por repetido. Las entradas del kit de §7 con el formato anterior siguen valiendo: la máquina de estados
    no interpreta el origen.)
- `origen` mide de 1 a 64 B; si no, el sobre cuenta como ilegible (`1 MAL_FORMADA`). Se compara byte a byte en
  UTF-8, sin signo.

## 2. Entradas

Si el cuerpo no se puede leer, le sobran bytes o le faltan, el resultado es `1 MAL_FORMADA`. Cada sección
lista las validaciones en el orden en que se comprueban; la primera que falla da el resultado.

### 2.1 `DETECTION` (1)

`u8 idInstancia`, `u16 cámara`, `u64 horaMs` (UTC, reloj de la instancia), `u32 versiónModelo`
(embeddings), `sha frame`, `u16 n`, `n ×` (`u16 x`, `u16 y`, `u16 ancho`, `u16 alto`, `u32 personaId`,
`f32 similitud`).

- Sintética (benchmark, D-20): `idInstancia 0` exige `cámara 0` y `personaId 0` en todas las cajas; no se
  validan versión ni frame.
- Real: `idInstancia` de 1 a N (`31`); `cámara` en el catálogo (`33`); `1 ≤ versiónModelo ≤ vigente`
  (`31`; se acepta una versión anterior porque pudo estar en vuelo durante un cambio de modelo).
- `n` de 1 a 32 (`31`). Luego, caja por caja: `ancho` y `alto` > 0 (`31`); `personaId` 0 (desconocido) o
  registrado (`33`); `similitud` en [-1, 1] y no NaN (`31`).
- Efecto: suma 1 al contador de detecciones.

### 2.2 `MANUAL_ENTRY` (2)

`str texto`: de 1 a 500 B (`31`). Sin efecto sobre el estado; queda en el log y los monitores lo muestran.

### 2.3 `PERSON_ADD` (3)

`str nombre`, `u16 n`, `n ×` (`sha foto`, `sha recorte`), `u32 versiónModelo`, `vec prototipo`.

- `nombre` de 1 a 60 B; `n` de 3 a 10 (`31`).
- `versiónModelo` igual a la vigente de embeddings y distinta de 0 (`34`).
- `prototipo` de 128 componentes, sin NaN, con `|‖p‖ − 1| ≤ 1e-3` calculado en `double` (`31`).
- Efecto: asigna `personaId` = cantidad de personas + 1 y la agrega a la galería con ese prototipo. Los
  nombres pueden repetirse.

### 2.4 Reservado (4)

Antes `GALLERY_UPDATE`. Da `30 TIPO_DESCONOCIDO`.

### 2.5 `MODEL_ACTIVE` (5)

`u8 tipoModelo`, `sha modelo`; si `tipoModelo = 2`, además `u16 n`, `n ×` (`u32 personaId`, `vec prototipo`).

- `tipoModelo` 1 o 2 (`31`); `sha` distinto del vigente de ese tipo (`32`).
- Con embeddings: los `personaId` en orden estrictamente creciente y exactamente el conjunto de personas
  registradas (`35 GALERÍA_DESACTUALIZADA`); cada prototipo como en §2.3 (`31`).
- Efecto: la versión de ese tipo sube en 1 y apunta a `sha`; con embeddings, la galería se reemplaza entera. Es
  el cambio atómico de D-11.

### 2.6 `CAMERA_ADD` (6)

`u16 cámara`, `str url`, `str nombre`. `cámara` ≥ 1, `url` de 1 a 200 B que empiece por `http://`,
`nombre` de 1 a 60 B (`31`); `cámara` no registrada (`32`).

### 2.7 `CAMERA_REMOVE` (7)

`u16 cámara`, registrada (`33`).

### 2.8 `INSTANCE_DOWN` (8)

`u8 idInstancia` de 1 a N y `u8 motivo` (1 nodo sin latidos, 2 módulo de cámaras caído) (`31`); la instancia
estaba viva (`32`). Efecto: deja de estar viva para la asignación de cámaras (D-12).

### 2.9 `INSTANCE_UP` (9)

`u8 idInstancia` de 1 a N (`31`); la instancia estaba caída (`32`). Al arrancar, todas las instancias
configuradas están vivas.

### 2.10 `TRAIN_REQUEST` (10)

`u8 tipoModelo` (1, 2), `u8 modo` (1 secuencial, 2 distribuido), `str arquitectura` (preset del controller,
1 a 32 B), `sha dataset`, `bytes base` (0 B = desde cero, o 32 B), `u32 épocas` (1 a 1000), `u32 loteGlobal`
(1 a 4096), `f32 tasa` (> 0), `f32 momento` ([0, 1)), `f32 decaimiento` (≥ 0), `u64 semilla`,
`u16 workersMax` (0 = todos). Cualquier valor fuera de rango: `31`.

Efecto: registra el trabajo con `jobId` = índice de esta entrada. Cada instancia envía `TRAIN` al controller
(`interfaces.md` §3).

Ejemplo de cuerpo (embeddings, distribuido, `emb-v1`, dataset SHA-256 de `dataset-emb`, desde cero, 20
épocas, lote 128, tasa 0,01, momento 0,9, decaimiento 0,0005, semilla 42, todos los workers):

```
02 02 00 06 65 6d 62 2d 76 31 00 00 00 20 b7 77 e4 6a b3 02 83 00 f2 70 54 31 d4 39 50 35 1b b1 6c 8a 3a 6b 12 9c 22 bf eb 1a 50 9b e1 db 00 00 00 00 00 00 00 14 00 00 00 80 3c 23 d7 0a 3f 66 66 66 3a 03 12 6f 00 00 00 00 00 00 00 2a 00 00
```

## 3. Orden de aplicación y resultados

1. Entrada vacía (la generan los algoritmos como no-op): `0xFFFE INTERNO`.
2. Sobre ilegible: `1 MAL_FORMADA`.
3. `origen + seq` ya visto: `0xFFFF DUPLICADO`, que lleva el índice y el resultado de la original. A quien
   espera se le responde lo mismo que a la original.
4. `tipoEntrada` desconocido: `30 TIPO_DESCONOCIDO`.
5. Cuerpo y validaciones del tipo (§2).

Desde el paso 4, el resultado (cualquiera) queda guardado con su clave. Una entrada con resultado distinto de 0
no tiene efecto sobre el estado.

| Código | Nombre |
| --- | --- |
| 0 | OK |
| 1 | MAL_FORMADA |
| 30 | TIPO_DESCONOCIDO |
| 31 | CAMPO_INVÁLIDO |
| 32 | YA_EXISTE (o ya estaba en ese estado) |
| 33 | NO_EXISTE |
| 34 | VERSIÓN_OBSOLETA |
| 35 | GALERÍA_DESACTUALIZADA |
| 0xFFFE | INTERNO |
| 0xFFFF | DUPLICADO |

Al cliente: `SUBMIT_OK` si es 0; `ERROR` con el código si es 1 o 30–35; `ERROR 99` si es `INTERNO`.

## 4. Estado y forma canónica

`hashEstado` = SHA-256 de, en este orden:

1. `"MSEST1"` (6 B ASCII) y `u64 últimoÍndice`.
2. Personas: `u32 n` y, por `personaId` creciente, `u32 id`, `str nombre`, `u16 m`, `m ×` (`sha foto`,
   `sha recorte`), `vec prototipo` vigente.
3. Cámaras: `u16 n` y, por id creciente, `u16 id`, `str url`, `str nombre`.
4. Instancias: `u8 N` y `u8` por instancia (1 viva, 0 caída), de 1 a N.
5. Detector: `u32 versión`, `bytes sha` (vacío si versión 0). Embeddings: `u32 versión`, `u32 n`,
   `n ×` (`u32 versión`, `sha`) de todas las versiones, crecientes.
6. Trabajos: `u32 n`, `n × u64 jobId` crecientes.
7. `u64 detecciones` (cantidad de `DETECTION` con resultado 0).
8. Idempotencia: `u32 n` y, ordenadas por `origen` (bytes sin signo) y luego `seq`, `str origen`, `u64 seq`,
   `u64 índice`, `u16 resultado`.

N viene de la configuración del clúster (en el kit, N = 4).

## 5. Vista para clientes

`EVENT` y `HISTORY_RESP` llevan la entrada tal cual si su resultado fue 0, y una lápida si no: sobre de tipo
0, origen vacío, seq 0, sin cuerpo (`00 00 00 00 00 00 00 00 00 00 00`). Los clientes ignoran el tipo 0.

## 6. `hashHistorial`

`h₀` = 32 B en cero; `hᵢ = SHA-256(hᵢ₋₁ ‖ u64 i ‖ bytes entradaᵢ)`, con `bytes` = `u32 largo` + datos. Cubre
todas las entradas, también las rechazadas. Es el `hashHistorial` de `STATE_RESP`.

## 7. Kit

Aplicar en orden, desde el índice 1 y con N = 4. Columnas: entrada en hexadecimal, resultado esperado, nota y
los primeros 8 B de `hᵢ`. Los SHA-256 del kit son de textos ASCII (`det`, `emb1`, `emb2`, `foto1`, `rec1`,
`frame1`, …). Los prototipos son vectores base (1 en una componente, 0 en el resto).

| # | Entrada | Resultado | Nota | hᵢ (8 B) |
| --- | --- | --- | --- | --- |
| 1 | `06 00 13 61 64 6d 69 6e 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 01 00 01 00 1f 68 74 74 70 3a 2f 2f 31 39 32 2e 31 36 38 2e 35 30 2e 32 31 3a 38 30 38 30 2f 76 69 64 65 6f 00 06 50 75 65 72 74 61` | 0 OK | cámara 1 | `14fb803405ea536e` |
| 2 | `06 00 13 61 64 6d 69 6e 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 02 00 01 00 1f 68 74 74 70 3a 2f 2f 31 39 32 2e 31 36 38 2e 35 30 2e 32 32 3a 38 30 38 30 2f 76 69 64 65 6f 00 05 50 61 74 69 6f` | 32 YA_EXISTE |  | `1d00e44595ea860e` |
| 3 | `05 00 17 6d 6f 64 65 6c 6f 2d 33 63 32 64 34 39 33 61 30 31 61 37 35 62 66 65 00 00 00 00 00 00 00 01 01 00 00 00 20 3c 2d 49 3a 01 a7 5b fe cc 82 d8 6c eb 18 0a 13 18 d5 0f 3e c9 ae 1a 8c a9 ec a8 d2 6e 52 79 06` | 0 OK | detector versión 1 | `6ea6e5ae0d7b5ff9` |
| 4 | `05 00 17 6d 6f 64 65 6c 6f 2d 61 35 66 35 37 34 34 30 63 35 34 62 33 66 66 64 00 00 00 00 00 00 00 01 02 00 00 00 20 a5 f5 74 40 c5 4b 3f fd 62 a1 72 21 17 0b 4f 7f 4f 7e 0c e6 cd 2d b0 3a e4 3b ec ea 45 3c 30 71 00 00` | 0 OK | embeddings versión 1, galería vacía | `cf012306866222bf` |
| 5 | `03 00 11 6d 73 31 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 01 00 03 41 6e 61 00 03 00 00 00 20 1a 59 18 b7 ca c3 14 ae c2 ee 8f 51 5e f2 ec ab 03 fc 8d 13 e9 a2 6e c6 d8 6d e8 ac 88 26 0f ff 00 00 00 20 c9 7c 12 1a 37 e6 64 a6 cc be 87 4f 9b 0a fb 22 e2 16 61 30 57 72 e0 c2 93 9e 61 dd fd b7 49 24 00 00 00 20 01 b1 ee 4c be b5 e1 2d 7f 78 cd aa 17 79 b8 f1 71 62 87 1d ad 9e 00 d5 22 4a 65 f4 81 28 21 28 00 00 00 20 19 19 04 44 0c 3a 56 7c 05 4e 56 ee 18 31 20 4c 42 25 53 73 2b 25 5a d5 62 f7 03 4e 54 54 35 54 00 00 00 20 e2 71 18 45 54 0d 7f d3 37 cc 29 4e 30 74 29 7d cf 79 2c c4 d4 bf f8 5f e3 ee 1a 21 98 f7 de c4 00 00 00 20 b0 8c 81 16 19 ab 6a 28 24 2d 27 5d 96 4c 74 c9 f0 ae 0a a9 15 93 73 d8 f4 44 1d 28 32 b6 90 6a 00 00 00 01 00 00 00 80 3f 80 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00` | 0 OK | personaId 1 | `8059ad128caaa030` |
| 6 | `01 00 11 6d 73 31 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 02 01 00 01 00 00 01 93 a2 9e 3e a0 00 00 00 01 00 00 00 20 70 14 9f ad 0b f5 79 bf 60 63 46 21 c2 b2 a8 04 90 b6 24 c0 14 d3 d7 16 de af 7b 5d b6 98 a1 63 00 01 00 64 00 50 00 40 00 40 00 00 00 01 3f 54 7a e1` | 0 OK |  | `0c35b1b1f9ca9178` |
| 7 | `01 00 11 6d 73 31 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 02 01 00 01 00 00 01 93 a2 9e 3e a0 00 00 00 01 00 00 00 20 70 14 9f ad 0b f5 79 bf 60 63 46 21 c2 b2 a8 04 90 b6 24 c0 14 d3 d7 16 de af 7b 5d b6 98 a1 63 00 01 00 64 00 50 00 40 00 40 00 00 00 01 3f 54 7a e1` | 0xFFFF DUPLICADO | original: índice 6, resultado 0 | `a40feb9ae1ef9bbc` |
| 8 | `02 00 1a 61 6e 64 2d 31 61 32 62 33 63 34 64 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 01 00 18 49 6e 67 72 65 73 6f 20 6d 61 6e 75 61 6c 20 64 65 20 70 72 75 65 62 61` | 0 OK |  | `15d509ffc9d7228c` |
| 9 | `02 00 1a 61 6e 64 2d 31 61 32 62 33 63 34 64 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 02 00 00` | 31 CAMPO_INVÁLIDO | texto vacío | `ba166858a2970276` |
| 10 | `03 00 11 6d 73 31 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 03 00 04 42 65 74 6f 00 03 00 00 00 20 d8 97 9b db a8 d1 39 24 2a fd 46 a0 c9 f0 4b 3c 42 fc 87 c4 19 dd d8 d3 e5 3e d3 c3 45 bf de 53 00 00 00 20 a8 72 d1 91 57 c2 dd 2b 5c 35 30 a4 9c 01 12 7d 29 d6 bb b7 f6 20 f8 88 5b cf aa 7e 08 a4 76 94 00 00 00 20 0e 6f ec e5 4a 11 38 33 f1 67 b0 dc fc 83 d3 ae 07 8b 6e b4 a1 3d 4a c5 d5 98 b5 05 4d e7 44 11 00 00 00 20 12 ae f4 10 4e af 5b 42 9c e2 f3 64 5f a7 e2 8e 2c 7d 22 27 16 55 a0 94 9b c0 95 ee f4 d9 2c b1 00 00 00 20 a9 92 bd 0e 9d 7b cf 08 9f 04 d9 99 fd 86 97 0a ce df 2d b3 50 7f df c2 a5 73 3b 47 75 b2 57 32 00 00 00 20 e8 6c 64 86 47 18 04 e2 5a 43 f5 8a 06 39 77 ae 3a f9 6c 0e 4a 03 6d f4 68 7f 45 04 c8 8c ee 63 00 00 00 00 00 00 00 80 00 00 00 00 3f 80 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00` | 34 VERSIÓN_OBSOLETA | versión 0 ≠ vigente 1 | `d446a7e194fd97e6` |
| 11 | `01 00 11 6d 73 31 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 04 01 00 01 00 00 01 93 a2 9e 42 88 00 00 00 01 00 00 00 20 bf 60 39 d8 ac f8 98 1f 85 51 5b 31 94 f6 31 28 40 8c c4 10 72 58 f6 6a 96 93 5e 16 52 e2 db 22 00 01 00 0a 00 0a 00 32 00 32 00 00 00 09 3f 66 66 66` | 33 NO_EXISTE | persona 9 | `503191bcd5f27cf0` |
| 12 | `08 00 11 6d 73 31 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 05 02 01` | 0 OK | instancia 2 caída | `24076827a1ce6645` |
| 13 | `08 00 11 6d 73 33 2d 31 37 33 33 36 30 30 30 30 30 35 30 30 00 00 00 00 00 00 00 01 02 01` | 32 YA_EXISTE | ya estaba caída | `7b1fd6f09f8f624e` |
| 14 | `0a 00 13 61 64 6d 69 6e 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 03 02 02 00 06 65 6d 62 2d 76 31 00 00 00 20 b7 77 e4 6a b3 02 83 00 f2 70 54 31 d4 39 50 35 1b b1 6c 8a 3a 6b 12 9c 22 bf eb 1a 50 9b e1 db 00 00 00 00 00 00 00 14 00 00 00 80 3c 23 d7 0a 3f 66 66 66 3a 03 12 6f 00 00 00 00 00 00 00 2a 00 00` | 0 OK | jobId 14 | `a7a44ba666c5f4b0` |
| 15 | `05 00 17 6d 6f 64 65 6c 6f 2d 65 61 37 65 64 66 34 35 35 30 63 37 61 32 32 64 00 00 00 00 00 00 00 01 02 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5 00 00` | 35 GALERÍA_DESACTUALIZADA | falta la persona 1 | `50f83c63d7a2ac38` |
| 16 | `05 00 17 6d 6f 64 65 6c 6f 2d 65 61 37 65 64 66 34 35 35 30 63 37 61 32 32 64 00 00 00 00 00 00 00 02 02 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5 00 01 00 00 00 01 00 00 00 80 00 00 00 00 3f 80 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00` | 0 OK | embeddings versión 2 | `330982e3f6b6fb0d` |
| 17 | `01 00 11 6d 73 31 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 06 01 00 01 00 00 01 93 a2 9e 46 70 00 00 00 01 00 00 00 20 8c 85 6b 1f 52 b6 4d 21 38 18 f8 8e 74 9e 06 1d e7 c4 34 a6 dc 02 72 6b 70 d7 5c 54 f1 83 f9 3a 00 01 00 64 00 50 00 40 00 40 00 00 00 00 3e 4c cc cd` | 0 OK | versión anterior aceptada | `559b45632da8ff43` |
| 18 | `01 00 11 6d 73 31 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 07 01 00 01 00 00 01 93 a2 9e 4a 58 00 00 00 07 00 00 00 20 85 1b 80 1d 20 82 22 b6 44 50 de aa b7 fa 0b 19 54 df fe 03 bf 44 2e cc bc 84 39 ac dc 2a 51 2c 00 01 00 64 00 50 00 40 00 40 00 00 00 00 3e 4c cc cd` | 31 CAMPO_INVÁLIDO | versión 7 no existe | `fc240d0003d2942c` |
| 19 | `ff` | 1 MAL_FORMADA | sobre ilegible | `567a82a69db2f0c3` |
| 20 | `` | 0xFFFE INTERNO | entrada vacía del consenso | `18641ea9c7ea2413` |
| 21 | `63 00 1a 61 6e 64 2d 31 61 32 62 33 63 34 64 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 03 01 02` | 30 TIPO_DESCONOCIDO |  | `b0c240227c8a9871` |
| 22 | `07 00 13 61 64 6d 69 6e 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 04 00 01` | 0 OK | cámara 1 eliminada | `91d6dddb2c504495` |
| 23 | `07 00 13 61 64 6d 69 6e 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 05 00 01` | 33 NO_EXISTE |  | `c4e3ce273e0923ea` |
| 24 | `01 00 15 62 65 6e 63 68 2d 31 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 01 00 00 00 00 00 01 93 a2 9e 4e 40 00 00 00 00 00 00 00 20 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 01 00 00 00 00 00 01 00 01 00 00 00 00 00 00 00 00` | 0 OK | DETECTION sintética | `522392d705d757f3` |
| 25 | `09 00 11 6d 73 32 2d 31 37 33 33 36 30 30 32 30 30 30 30 30 00 00 00 00 00 00 00 01 02` | 0 OK | instancia 2 vuelve | `4e1c5280f73d9532` |
| 26 | `02 00 1a 61 6e 64 2d 31 61 32 62 33 63 34 64 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 04 00 05 54 65 78 74 6f 00` | 1 MAL_FORMADA | byte sobrante | `e5dd8bbb596c4e66` |

`hashHistorial` final (índice 26):

```
e5dd8bbb596c4e66cc008fa8975d813176420285c6db3bd65d5233e0f1dedb87
```

Estado esperado al final: persona 1 "Ana" con el prototipo `e1` (el de la galería de la versión 2); sin
cámaras; las 4 instancias vivas; detector versión 1 (`det`); embeddings versión 2 (`emb1`, `emb2`); trabajo
14; 3 detecciones (índices 6, 17 y 24).

`hashEstado` final, calculado por la implementación de referencia (`mainserver-java`, 7 dic). Falta que el
revisor (Jarem) lo confirme con un cálculo independiente:

```
7f63cecf4532b64f7c4bac4593c0f2317267e77a413afa5a2680753989210e60
```
