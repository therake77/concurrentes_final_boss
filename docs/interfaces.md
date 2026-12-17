# Interfaces entre módulos

Estado: **CONGELADO v1 (7 dic); v1.1 (17 dic): comprobación y origen de `MODEL_ACTIVATE` (§2.6).** Códigos de tipo, orden de campos y ejemplos en hexadecimal fijados. Un cambio
se acuerda en el equipo, sube la versión de este documento y actualiza los ejemplos y las pruebas de **los dos
lados** de la interfaz. Los ejemplos se copian a las pruebas unitarias de cada módulo (`AGENTS.md`). Las reglas
de cada entrada del log están en `maquina-estados.md`.

## 1. Convenciones comunes

Formato de trama de Dog Messenger:

```
┌──────────────┬──────────┬──────────────────┐
│ largo  (u32) │ tipo (u8)│ carga (largo-1 B)│
└──────────────┴──────────┴──────────────────┘
```

- Enteros sin signo y big-endian. `str` = `u16 largo` + UTF-8. `bytes` = `u32 largo` + datos.
  `f32` = IEEE 754 big-endian. `vec` = `u32 n` + `n × f32`. `sha` = `bytes` de exactamente 32 B (SHA-256).
- Carga máxima: 1 MiB (1 048 576 B). Un largo de trama 0 o mayor que 1 MiB + 1 cierra la conexión. Tipos
  desconocidos se ignoran. Una carga que no se puede decodificar, o con bytes sobrantes, recibe `ERROR 1` si la
  petición lleva `reqId`; si no, se ignora.
- Toda petición lleva `u64 reqId` elegido por quien pide, distinto de 0; la respuesta lo repite. `reqId` solo
  tiene sentido dentro de una conexión.
- **Transferencias por partes** (modelos, pesos, gradientes, blobs): cada parte lleva `u32 parte` (desde 0),
  `u32 total` y `bytes datos` de como máximo 900 000 B. Las partes de una misma transferencia se envían en orden
  por la misma conexión y pueden intercalarse con otras tramas. El receptor junta por la clave de la
  transferencia y verifica el SHA-256 si la transferencia lo declara.
- **Recorte** = `bytes` de exactamente 4096 B: 64×64 píxeles en gris `u8`, por filas, de arriba abajo.
- **Muestra del detector** = 24×24 `u8` (576 B), mismo orden.

### 1.1 Rangos de tipo

| Rango | Uso | Dónde |
| --- | --- | --- |
| `0x01–0x0F` | generales: `ERROR`, `PING`, `PONG`, `STATE_REQ`, `STATE_RESP` (de Dog) | §1.2 |
| `0x10–0x3F` | cliente ↔ `MainServer` | §2 |
| `0x40–0x4F` | reservado (era Raft; no se usa, D-5) | — |
| `0x50–0x5F` | VR (de Dog) | código |
| `0x60–0x6F` | Tendermint (de Dog) | código |
| `0x70–0x7F` | almacén por quórum (de Dog: `FILE_PUT`, `FILE_GET`, …) | §2.4 |
| `0x80–0x8F` | saludo entre nodos (de Dog) | código |
| `0x90–0x9F` | `MainServer` ↔ `AIController` | §3 |
| `0xA0–0xAF` | `AIController` ↔ `AIWorker` | §4 |
| `0xB0–0xB7` | `AIController` ↔ `AIController` | §8 |
| `0xC0–0xCF` | agente ↔ consola (herramienta) | §9 |
| `0xD0–0xDF` | Narwhal | `narwhal.md` (Jarem) |
| `0xE0–0xEF` | HotStuff | `hotstuff.md` (Jarem) |

Los mensajes internos de cada algoritmo los define su responsable: los dos extremos son el mismo código Java.

### 1.2 Generales y códigos de `ERROR`

`ERROR` (`0x01`): `u16 código`, `u64 reqId` (0 si no aplica), `str mensaje`. `STATE_RESP` es el de Dog
(`protocolo-cable.md` §3.3) con `algoritmo`: `2` VR, `3` Tendermint, `4` Narwhal, `5` HotStuff (`1` Raft queda
reservado). En Narwhal `época` es la ronda del DAG y `rol 2` el autor del ancla de esa ronda; en HotStuff `época`
es la vista y `rol 2` su líder.

| Código | Significado |
| --- | --- |
| `1` | petición mal formada |
| `5` | sin quórum o líder desconocido; reintentar |
| `10` | blob no encontrado en ningún nodo |
| `12` | tipo de entrada no permitido a clientes (§2.2) |
| `13` | brecha demasiado grande para `SUBSCRIBE`; usar `HISTORY_REQ` |
| `20` | foto sin rostro (el mensaje dice cuál) |
| `21` | foto con más de un rostro |
| `22` | foto no encontrada en el almacén o JPEG ilegible |
| `23` | subsistema de IA no disponible |
| `30–35` | resultado de la máquina de estados (`maquina-estados.md` §3) |
| `99` | interno |

Ejemplo, `ERROR 20` con `reqId 3`:

```
00 00 00 26 01 00 14 00 00 00 00 00 00 00 03 00 19 6c 61 20 66 6f 74 6f 20 32 20 6e 6f 20 74 69 65 6e 65 20 72 6f 73 74 72 6f
```

## 2. Cliente ↔ `MainServer` (`0x10–0x3F`)

Sirve a la app Android, al cliente web (por la pasarela, que transporta estas mismas tramas), al generador de
carga y a las herramientas de administración. Cualquier instancia atiende; lo que necesita orden se redirige.

| Tipo | Nombre | Sentido | Carga |
| --- | --- | --- | --- |
| `0x10` | `CLIENT_HELLO` | c→n | `u64 reqId`, `str idCliente`, `u8 papel` (1 vigilante, 2 registros, 3 alta, 4 administración, 5 banco de pruebas) |
| `0x11` | `CLIENT_WELCOME` | n→c | `u64 reqId`, `u8 idNodo`, `u8 idLíder` (0 = desconocido o no aplica), `u64 índiceConfirmado`, `u16 n`, `n ×` (`u8 id`, `str host`, `u16 puertoClientes`, `u16 puertoArchivos`) |
| `0x12` | `REDIRECT` | n→c | `u8 idNodo`, `str host`, `u16 puertoClientes` (de Dog) |
| `0x13` | `SUBMIT` | c→n | `u64 reqId`, `bytes entrada` (sobre de `maquina-estados.md`) |
| `0x14` | `SUBMIT_OK` | n→c | `u64 reqId`, `u64 índice` |
| `0x15` | `EVENT` | n→c | `u64 índice`, `bytes entrada` (vista para clientes, `maquina-estados.md` §5) |
| `0x16` | `HISTORY_REQ` | c→n | `u64 reqId`, `u64 despuésDeÍndice`, `u32 límite` |
| `0x17` | `HISTORY_RESP` | n→c | `u64 reqId`, `u8 hayMás`, `u32 n`, `n ×` (`u64 índice`, `bytes entrada`) |
| `0x18` | `SUBSCRIBE` | c→n | `u64 reqId`, `u64 desdeÍndice` |
| `0x19` | `SUBSCRIBE_OK` | n→c | `u64 reqId`, `u64 índiceConfirmado` |
| `0x1A` | `ENROLL` | c→n | `u64 reqId`, `str origen`, `u64 seq`, `str nombre`, `u16 n` (3 a 10), `n × sha` (fotos ya subidas al almacén) |
| `0x1B` | `ENROLL_OK` | n→c | `u64 reqId`, `u64 índice`, `u32 personaId` |
| `0x1C` | `MODEL_ACTIVATE` | c→n | `u64 reqId`, `u8 tipoModelo` (1 detector, 2 embeddings), `sha modelo` |
| `0x1D` | `MODEL_ACTIVATE_OK` | n→c | `u64 reqId`, `u64 índice`, `u32 versión` |
| `0x1E` | `CATALOG_REQ` | c→n | `u64 reqId` |
| `0x1F` | `CATALOG` | n→c | `u64 reqId`, `u64 índice` (estado a ese índice), `u32 versiónEmbeddings`, `u32 versiónDetector`, `u16 nPersonas`, `nPersonas ×` (`u32 personaId`, `str nombre`), `u16 nCámaras`, `nCámaras ×` (`u16 cámara`, `str nombre`, `str url`) |

### 2.1 Sesión

- `CLIENT_HELLO` es opcional y no autentica (red de laboratorio): devuelve la lista de instancias para que el
  cliente pueda cambiar de nodo si el suyo cae.
- `idCliente`: `<papel>-<8 hex aleatorios>` generado una vez por instalación (`and-…`, `web-…`, `bench-…`,
  `admin-…`).
- **Origen y seq de las entradas** (clave de idempotencia): `origen = <idCliente>-<arranqueMs>`, con
  `arranqueMs` la hora en ms al abrir la app o el proceso, y `seq` desde 1, creciente dentro de ese origen. Un
  reintento repite exactamente la misma entrada. Así un reinicio nunca reutiliza una clave.

### 2.2 `SUBMIT`

Comportamiento de Dog (`REDIRECT`, `ERROR 5`, un duplicado responde lo mismo que la original). Antes de
proponer, el nodo verifica el tamaño (1 a 1 000 000 B), que el sobre se pueda leer (`ERROR 1`) y que el tipo de
entrada esté permitido a clientes (`ERROR 12`):

| Entrada | Permitida por `SUBMIT` |
| --- | --- |
| `DETECTION` | solo sintética: `idInstancia 0` y `cámara 0` (banco de pruebas) |
| `MANUAL_ENTRY`, `CAMERA_ADD`, `CAMERA_REMOVE`, `TRAIN_REQUEST` | sí |
| `PERSON_ADD` | no: se usa `ENROLL` |
| `MODEL_ACTIVE` | no: se usa `MODEL_ACTIVATE` |
| `INSTANCE_DOWN`, `INSTANCE_UP` | no: solo los nodos |

El resultado de aplicar la entrada llega como `SUBMIT_OK` (resultado 0) o como `ERROR` con el código del
resultado (30–35).

### 2.3 Lectura: catálogo, historial y suscripción

Un cliente vigilante, al conectarse:

1. `CATALOG_REQ`: personas, cámaras y versiones vigentes al índice `i`.
2. `HISTORY_REQ` desde `max(0, i − 500)` para llenar la tabla con lo reciente.
3. `SUBSCRIBE desde = i`: el nodo responde `SUBSCRIBE_OK` y envía `EVENT` de **todos** los índices mayores que
   `desde`, en orden, primero los que faltan y luego en vivo. Antes de `SUBSCRIBE` la conexión no recibe `EVENT`.
   Si la brecha supera 10 000 entradas, `ERROR 13`.
4. Si la instancia cae, el cliente se conecta a otra de la lista y repite `SUBSCRIBE` con el último índice que
   recibió: no pierde ni repite filas (criterio D-30).

El cliente mantiene personas y cámaras al día con los `EVENT` de `PERSON_ADD`, `CAMERA_ADD`, `CAMERA_REMOVE` y
`MODEL_ACTIVE`. El frame de una detección se pide por su hash con `FILE_GET` al puerto de archivos (§2.4).

### 2.4 Almacén

Mensajes `0x70–0x77` de Dog sin cambios (`FILE_PUT` hasta 262 144 B por blob, id = SHA-256 de los datos). El
cliente de alta reduce cada foto a 640 px de lado mayor y la comprime en JPEG hasta que mida ≤ 262 144 B antes
de subirla.

### 2.5 Alta (`ENROLL`)

1. El cliente sube las fotos con `FILE_PUT` y envía `ENROLL` con su propio `origen` y `seq`.
2. El nodo, para cada foto: la lee del almacén (`ERROR 22`), la decodifica, detecta (`ERROR 20` si no hay
   rostro, `ERROR 21` si hay más de uno), sube el recorte al almacén y pide su embedding con la versión vigente
   (`ERROR 23` si no hay controller).
3. Calcula el prototipo (promedio normalizado) y propone `PERSON_ADD` con el `origen` y `seq` del cliente. Si
   sale `34 VERSIÓN_OBSOLETA` (cambió el modelo en medio), repite desde el paso 2 con `seq` nuevo.
4. Responde `ENROLL_OK` con el `personaId` que asignó la máquina de estados.

### 2.6 Activación de un modelo (`MODEL_ACTIVATE`)

Para un modelo ya guardado en los controllers (importado o entrenado). El nodo comprueba primero que el archivo
se consiga en los controllers (`GET_MODEL`), de los dos tipos: si no, `ERROR 10`, o `ERROR 23` si no hay
controllers. Con embeddings, el nodo recalcula la galería (pide `EMBED` de los recortes de alta de todas las
personas con el modelo nuevo) y propone `MODEL_ACTIVE`. Origen `modelo-<primeros 16 hex del sha>-v<versión que
tendrá>` y `seq` = número de intento (`maquina-estados.md` §1, v1.1), de modo que si varias instancias lo
intentan a la vez solo una entrada tiene efecto, y volver más tarde a un modelo anterior sí se aplica. Al recibir `MODEL_READY` (§3), cada instancia hace
lo mismo sin que nadie lo pida.

### 2.7 Ejemplos

`CLIENT_HELLO` (`reqId 1`, `and-1a2b3c4d`, vigilante):

```
00 00 00 18 10 00 00 00 00 00 00 00 01 00 0c 61 6e 64 2d 31 61 32 62 33 63 34 64 01
```

`CLIENT_WELCOME` (`reqId 1`, nodo 2, líder 1, índice 42, instancias 1 y 2):

```
00 00 00 3d 11 00 00 00 00 00 00 00 01 02 01 00 00 00 00 00 00 00 2a 00 02 01 00 0d 31 39 32 2e 31 36 38 2e 35 30 2e 31 31 1b 59 1c 21 02 00 0d 31 39 32 2e 31 36 38 2e 35 30 2e 31 32 1b 5a 1c 22
```

`SUBSCRIBE` (`reqId 2`, desde 40) y `SUBSCRIBE_OK` (`reqId 2`, índice 42):

```
00 00 00 11 18 00 00 00 00 00 00 00 02 00 00 00 00 00 00 00 28
00 00 00 11 19 00 00 00 00 00 00 00 02 00 00 00 00 00 00 00 2a
```

`ENROLL` (`reqId 3`, origen `and-1a2b3c4d-1733600000000`, seq 7, "Ana", fotos SHA-256 de `foto1`, `foto2`,
`foto3`) y `ENROLL_OK` (índice 43, persona 1):

```
00 00 00 a0 1a 00 00 00 00 00 00 00 03 00 1a 61 6e 64 2d 31 61 32 62 33 63 34 64 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 00 00 00 00 00 00 00 07 00 03 41 6e 61 00 03 00 00 00 20 1a 59 18 b7 ca c3 14 ae c2 ee 8f 51 5e f2 ec ab 03 fc 8d 13 e9 a2 6e c6 d8 6d e8 ac 88 26 0f ff 00 00 00 20 01 b1 ee 4c be b5 e1 2d 7f 78 cd aa 17 79 b8 f1 71 62 87 1d ad 9e 00 d5 22 4a 65 f4 81 28 21 28 00 00 00 20 e2 71 18 45 54 0d 7f d3 37 cc 29 4e 30 74 29 7d cf 79 2c c4 d4 bf f8 5f e3 ee 1a 21 98 f7 de c4
00 00 00 15 1b 00 00 00 00 00 00 00 03 00 00 00 00 00 00 00 2b 00 00 00 01
```

`MODEL_ACTIVATE` (`reqId 4`, embeddings, SHA-256 de `emb2`) y `MODEL_ACTIVATE_OK` (índice 44, versión 2):

```
00 00 00 2e 1c 00 00 00 00 00 00 00 04 02 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5
00 00 00 15 1d 00 00 00 00 00 00 00 04 00 00 00 00 00 00 00 2c 00 00 00 02
```

`CATALOG_REQ` (`reqId 5`) y `CATALOG` (índice 44, embeddings v2, detector v1, persona 1 "Ana", cámara 1
"Puerta" en `http://192.168.50.21:8080/video`):

```
00 00 00 09 1e 00 00 00 00 00 00 00 05
00 00 00 51 1f 00 00 00 00 00 00 00 05 00 00 00 00 00 00 00 2c 00 00 00 02 00 00 00 01 00 01 00 00 00 01 00 03 41 6e 61 00 01 00 01 00 06 50 75 65 72 74 61 00 1f 68 74 74 70 3a 2f 2f 31 39 32 2e 31 36 38 2e 35 30 2e 32 31 3a 38 30 38 30 2f 76 69 64 65 6f
```

## 3. `MainServer` ↔ `AIController` (`0x90–0x9F`)

`MainServer` abre una conexión a **cada** controller, saluda con `AI_HELLO` y reparte sus peticiones; ante
plazo vencido, `ERROR` o conexión caída, reintenta en el otro. Los modelos se identifican por su SHA-256; la
"versión" (1, 2, …) es solo la numeración de la máquina de estados.

| Tipo | Nombre | Sentido | Carga |
| --- | --- | --- | --- |
| `0x90` | `AI_HELLO` | MS→AC | `u8 idInstancia`, `str corrida` |
| `0x91` | `AI_WELCOME` | AC→MS | `str idController` (`A` o `B`), `u16 workersEmbed`, `u16 workersGrad` |
| `0x92` | `GET_MODEL` | MS→AC | `u64 reqId`, `u8 tipoModelo`, `sha modelo` |
| `0x93` | `MODEL_PART` | AC→MS | `u64 reqId`, `u8 tipoModelo`, `sha modelo`, `u32 parte`, `u32 total`, `bytes datos` (archivo CUBW v2, §7) |
| `0x94` | `EMBED` | MS→AC | `u64 reqId`, `sha modelo`, `u16 n` (1 a 64), `n × recorte` |
| `0x95` | `EMBED_RESULT` | AC→MS | `u64 reqId`, `sha modelo`, `u16 n`, `n × vec` (128, longitud 1) |
| `0x96` | `VERSION_NOT_LOADED` | AC→MS | `u64 reqId`, `sha modelo` (el controller ordena cargarlo; `MainServer` reintenta en 500 ms) |
| `0x97` | `BUSY` | AC→MS | `u64 reqId` (cola llena; `MainServer` descarta el frame) |
| `0x98` | `TRAIN` | MS→AC | `u64 reqId`, `u64 jobId`, `bytes parámetros` (cuerpo de `TRAIN_REQUEST` tal cual) |
| `0x99` | `TRAIN_ACK` | AC→MS | `u64 reqId`, `u64 jobId`, `u8 estado` |
| `0x9A` | `TRAIN_STATUS` | AC→MS | `u64 jobId`, `u8 estado`, `u32 época`, `u32 épocasTotales`, `f32 pérdida`, `f32 exactitudValidación` |
| `0x9B` | `MODEL_READY` | AC→MS | `u64 jobId`, `u8 tipoModelo`, `sha modelo` |
| `0x9C` | `AI_STATUS_REQ` | MS→AC | `u64 reqId` |
| `0x9D` | `AI_STATUS` | AC→MS | `u64 reqId`, `u16 n`, `n ×` (`str idWorker`, `u8 rol`, `u16 tareasEnVuelo`, `f32 carga`), `u16 m`, `m × sha` (modelos guardados) |

- `estado`: 0 en cola, 1 entrenando, 2 listo, 3 error, 4 cancelado.
- `TRAIN`: cada instancia lo envía al aplicar un `TRAIN_REQUEST` (`jobId` = su índice en el log); el controller
  descarta los repetidos por `jobId`. `TRAIN_STATUS` y `MODEL_READY` se envían a todos los `MainServer`
  conectados, sin `reqId`.
- Plazo de `EMBED`: 1 s (P-15); de `GET_MODEL`: 30 s.
- El dataset no viaja por esta interfaz: se importa en el controller con su herramienta (`aicontroller
  importar <archivo>`), queda guardado por SHA-256 y se replica al otro controller (§8).

Ejemplos: `AI_HELLO` (instancia 1, corrida `demo1`) y `AI_WELCOME` (`A`, 3 y 1 workers):

```
00 00 00 09 90 01 00 05 64 65 6d 6f 31
00 00 00 08 91 00 01 41 00 03 00 01
```

`GET_MODEL` (`reqId 5`, detector, SHA-256 de `det`) y `MODEL_PART` (una sola parte con los 4 bytes `CUBW`):

```
00 00 00 2e 92 00 00 00 00 00 00 00 05 01 00 00 00 20 3c 2d 49 3a 01 a7 5b fe cc 82 d8 6c eb 18 0a 13 18 d5 0f 3e c9 ae 1a 8c a9 ec a8 d2 6e 52 79 06
00 00 00 3e 93 00 00 00 00 00 00 00 05 01 00 00 00 20 3c 2d 49 3a 01 a7 5b fe cc 82 d8 6c eb 18 0a 13 18 d5 0f 3e c9 ae 1a 8c a9 ec a8 d2 6e 52 79 06 00 00 00 00 00 00 00 01 00 00 00 04 43 55 42 57
```

`EMBED` (`reqId 6`, SHA-256 de `emb2`, un recorte) y `EMBED_RESULT` (vector con 1 en la primera componente):

```
00 00 10 33 94 00 00 00 00 00 00 00 06 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5 00 01 00 00 10 00 + 4096 bytes del recorte
00 00 02 33 95 00 00 00 00 00 00 00 06 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5 00 01 00 00 00 80 3f 80 00 00 + 127 × (00 00 00 00)
```

`VERSION_NOT_LOADED` y `BUSY` (`reqId 6`):

```
00 00 00 2d 96 00 00 00 00 00 00 00 06 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5
00 00 00 09 97 00 00 00 00 00 00 00 06
```

`TRAIN` (`reqId 7`, `jobId 14`, parámetros del ejemplo de `maquina-estados.md` §2.10), `TRAIN_ACK` (en cola),
`TRAIN_STATUS` (entrenando, época 3 de 20, pérdida 2,5, exactitud 0,4) y `MODEL_READY` (embeddings, `emb2`):

```
00 00 00 65 98 00 00 00 00 00 00 00 07 00 00 00 00 00 00 00 0e 00 00 00 50 02 02 00 06 65 6d 62 2d 76 31 00 00 00 20 b7 77 e4 6a b3 02 83 00 f2 70 54 31 d4 39 50 35 1b b1 6c 8a 3a 6b 12 9c 22 bf eb 1a 50 9b e1 db 00 00 00 00 00 00 00 14 00 00 00 80 3c 23 d7 0a 3f 66 66 66 3a 03 12 6f 00 00 00 00 00 00 00 2a 00 00
00 00 00 12 99 00 00 00 00 00 00 00 07 00 00 00 00 00 00 00 0e 00
00 00 00 1a 9a 00 00 00 00 00 00 00 0e 01 00 00 00 03 00 00 00 14 40 20 00 00 3e cc cc cd
00 00 00 2e 9b 00 00 00 00 00 00 00 0e 02 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5
```

## 4. `AIController` ↔ `AIWorker` (`0xA0–0xAF`)

El worker abre una conexión a **cada** controller y se registra en los dos. Planificación por créditos: un
controller no le tiene más de `crédito` tareas en vuelo.

| Tipo | Nombre | Sentido | Carga |
| --- | --- | --- | --- |
| `0xA0` | `W_REGISTER` | W→AC | `str idWorker` (`<pc>-w<n>`), `str lenguaje`, `str so`, `u16 núcleos`, `u16 hilos`, `u16 crédito`, `u16 n`, `n × sha` (modelos ya cargados) |
| `0xA1` | `W_WELCOME` | AC→W | `str idController`, `u8 rol`, `u16 hilos` (0 = todos) |
| `0xA2` | `W_ROLE` | AC→W | `u8 rol`, `u16 hilos` |
| `0xA3` | `W_MODEL_REQ` | W→AC | `u64 reqId`, `sha modelo` |
| `0xA4` | `W_MODEL_PART` | AC→W | `u64 reqId`, `sha modelo`, `u32 parte`, `u32 total`, `bytes datos` |
| `0xA5` | `W_LOAD` | AC→W | `sha modelo` (cargarlo junto a los que ya tiene; si no lo tiene, lo pide con `W_MODEL_REQ`) |
| `0xA6` | `W_LOADED` | W→AC | `sha modelo`, `u8 ok` |
| `0xA7` | `W_UNLOAD` | AC→W | `sha modelo` |
| `0xA8` | `W_TASK_EMBED` | AC→W | `u64 taskId`, `sha modelo`, `u16 n`, `n × recorte` |
| `0xA9` | `W_RESULT_EMBED` | W→AC | `u64 taskId`, `u32 computeMs`, `u16 n`, `n × vec` |
| `0xAA` | `W_TASK_GRAD` | AC→W | `u64 taskId`, `u64 jobId`, `u32 paso`, `u16 n`, `n ×` (`u32 etiqueta`, `bytes muestra`) |
| `0xAB` | `W_RESULT_GRAD` | W→AC | `u64 taskId`, `u32 computeMs`, `u16 n`, `f32 sumaPérdida`, `u32 aciertos`, `u32 parte`, `u32 total`, `bytes datos` |
| `0xAC` | `W_WEIGHTS` | AC→W | `u64 jobId`, `u32 paso`, `u32 parte`, `u32 total`, `bytes datos` (archivo CUBW v2 completo) |
| `0xAD` | `W_HEARTBEAT` | ambos | `u16 tareasEnVuelo`, `f32 carga` |
| `0xAE` | `W_CANCEL` | AC→W | `u64 jobId` (descartar pesos y tareas de ese trabajo) |

- `rol`: 1 embeddings (inferencia), 2 gradientes (entrenamiento), 3 detector centralizado (solo para la
  comparación del informe, D-6).
- **Entrenamiento síncrono por paralelismo de datos:** en cada paso el controller envía `W_WEIGHTS (jobId, paso)`
  a los workers del trabajo, reparte el lote global en sublotes con `W_TASK_GRAD` y espera todos los
  `W_RESULT_GRAD`. Los gradientes son la **suma** sobre las muestras del sublote (no el promedio), en el orden de
  parámetros del formato de pesos (§7.3), en `f32`. El controller suma, divide por el tamaño del lote, aplica SGD
  con momento y decaimiento (él guarda el estado del optimizador) y emite los pesos del paso siguiente. Una
  tarea sin respuesta en `task.timeout.ms` se reenvía a otro worker; los resultados repetidos se descartan por
  `taskId`.
- El modo secuencial de D-32 es un solo worker con `hilos = 1`.
- Heartbeat cada 1 s; un worker sin tramas por 5 s se da por caído.

Ejemplos: `W_REGISTER` (`pc2-w1`, `cpp`, `linux`, 8 núcleos, 8 hilos, crédito 2, sin modelos) y `W_WELCOME`
(`A`, rol embeddings, todos los hilos):

```
00 00 00 1d a0 00 06 70 63 32 2d 77 31 00 03 63 70 70 00 05 6c 69 6e 75 78 00 08 00 08 00 02 00 00
00 00 00 07 a1 00 01 41 01 00 00
```

`W_LOAD` y `W_LOADED` (SHA-256 de `emb2`):

```
00 00 00 25 a5 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5
00 00 00 26 a6 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5 01
```

`W_TASK_GRAD` (tarea 9, trabajo 14, paso 3, una muestra de etiqueta 5) y `W_RESULT_GRAD` (120 ms, una muestra,
pérdida 2,0, 0 aciertos, una parte con los gradientes `[0.5, -0.25]`):

```
00 00 10 1f aa 00 00 00 00 00 00 00 09 00 00 00 00 00 00 00 0e 00 00 00 03 00 01 00 00 00 05 00 00 10 00 + 4096 bytes de la muestra
00 00 00 2b ab 00 00 00 00 00 00 00 09 00 00 00 78 00 01 40 00 00 00 00 00 00 00 00 00 00 00 00 00 00 01 00 00 00 08 3f 00 00 00 be 80 00 00
```

`W_HEARTBEAT` (1 tarea, carga 0,5) y `W_CANCEL` (trabajo 14):

```
00 00 00 07 ad 00 01 3f 00 00 00
00 00 00 09 ae 00 00 00 00 00 00 00 0e
```

## 5. Entradas del log

Sobre, tipos, cuerpos, validaciones, forma canónica y kit de prueba: `maquina-estados.md`.

## 6. Detector (FFI Java ↔ Rust)

Biblioteca `cdylib` llamada `detector` (`libdetector.so` en Linux, `detector.dll` en Windows). Sin estado global:
una instancia por handle; dos hilos no usan el mismo handle a la vez (cada hilo de proceso de cámara crea el
suyo).

### 6.1 Interfaz C (para pruebas y para otros lenguajes)

```c
typedef struct { uint16_t x, y, ancho, alto; float puntuacion; } Caja;
void*  det_crear(const uint8_t* pesos, size_t n_pesos);          // NULL si los pesos no son válidos
void   det_destruir(void* h);
int    det_detectar(void* h,
                    const uint8_t* gris, uint32_t ancho, uint32_t alto,
                    float umbral,
                    Caja* cajas, uint32_t max_cajas,
                    uint8_t* recortes /* max_cajas × 4096 */);    // n ≥ 0, o < 0 = error
```

### 6.2 JNI

Clase Java `mainserver.detector.DetectorNativo`:

```java
static native long crear(byte[] pesos);                 // 0 si los pesos no son válidos
static native void destruir(long h);
static native int detectar(long h, byte[] gris, int ancho, int alto, float umbral,
                           int[] cajas,                 // 4 × max: x, y, ancho, alto
                           float[] puntuaciones,        // max
                           byte[] recortes);            // max × 4096
```

Símbolos exportados por Rust: `Java_mainserver_detector_DetectorNativo_crear`, `…_destruir`, `…_detectar`.
`max = puntuaciones.length`; `cajas.length` debe ser `4 × max` y `recortes.length` `4096 × max`. Retorno de
`detectar`: `n ≥ 0` cajas, ordenadas por puntuación descendente; `-1` argumentos inválidos, `-2` handle
inválido, `-3` error interno. Java carga la biblioteca con `System.load(ruta)` desde la configuración
`detector.lib`; si no está, `System.loadLibrary("detector")`.

### 6.3 Comportamiento

- Entrada: gris `u8` por filas, `ancho × alto` (hasta 1920×1080).
- Escalas: la ventana del modelo (24×24) cubre caras desde `caraMínPx` (cabecera del modelo, §7.2) y crece por
  `factorEscala` hasta el lado menor del frame. En cada escala el frame se reduce con interpolación bilineal y
  la red totalmente convolucional da un mapa de puntuaciones (softmax de la clase 1). Puntuación ≥ `umbral` es
  candidata.
- NMS con superposición (IoU) `nmsIoU` de la cabecera.
- Coordenadas de las cajas: en píxeles del frame original.
- Recorte: cuadrado centrado en la caja, de lado `round(1,2 × max(ancho, alto))`, con los bordes replicados si se
  sale del frame, reducido a 64×64 con interpolación bilineal, en gris `u8`.
- Prueba obligatoria: el mismo frame da las mismas cajas (±1 px, puntuación ±1e-4) que la referencia en Java.

## 7. Formato de pesos CUBW v2

Extiende CUBW v1 de `open-ai-cubes` (`docs/protocolo.md` §3). Todos los enteros `int32` big-endian; floats
`float32` big-endian. El mismo archivo sirve para entrenar y para inferir.

### 7.1 Estructura

```
magic             4 B ASCII "CUBW"
version           int32 = 2
tipoModelo        int32   1 detector, 2 embeddings
canales           int32   1 (gris)
alto, ancho       int32   24×24 detector, 64×64 embeddings
normalización     int32   0: x = píxel / 255
salidaNormalizada int32   1: la salida de capaSalida se normaliza a longitud 1 (embeddings); 0 si no
capaSalida        int32   índice de la capa cuya salida es el resultado en inferencia
si tipoModelo = 1:
  caraMínPx       float32  lado mínimo de cara a buscar (propuesta 40)
  factorEscala    float32  (propuesta 1,25)
  nmsIoU          float32  (P-15: 0,3)
capas             int32
por capa: igual que v1 (LINEAR 0, CONV 1, FLATTEN 2, MAXPOOL 3; activación 0 RELU, 1 SIGMOID, 2 TANH, 3 LINEAR)
```

### 7.2 Semántica

- **Embeddings:** se entrena el clasificador completo. La capa `capaSalida` es la densa de 128 con activación
  `3 LINEAR` (sin ReLU); detrás viene la densa de clasificación (logits, una salida por identidad). En
  inferencia se calcula hasta `capaSalida` y se normaliza a longitud 1.
- **Detector:** clasificador de 2 clases (logits; clase 1 = cara) sobre 24×24. El archivo guarda las capas
  densas tal como se entrenaron; el detector las convierte a convolución al cargarlas: una `LINEAR` de
  `nIn = C·H·W` a `nOut` que sigue a un `FLATTEN` de un tensor `C×H×W` equivale a una `CONV` de `nOut` filtros
  `C×H×W` con `peso_conv[o][c][h][w] = peso_lineal[(c·H + h)·W + w][o]`; las densas siguientes son
  convoluciones 1×1.
- El softmax no se serializa.

### 7.3 Orden de parámetros (gradientes y pesos)

Capas en orden de archivo; en cada capa con parámetros, primero los pesos y luego los sesgos, con el mismo
layout del archivo (`LINEAR [in][out]`, `CONV [out][in][kh][kw]`). `W_RESULT_GRAD` concatena así los gradientes.

### 7.4 Ejemplo

Embeddings de entrada 1×2×2: `FLATTEN` y `LINEAR` 4→2 con activación `LINEAR`, pesos identidad en las dos
primeras entradas, sesgos 0, `capaSalida 1`:

```
43 55 42 57 00 00 00 02 00 00 00 02 00 00 00 01 00 00 00 02 00 00 00 02 00 00 00 00 00 00 00 01 00 00 00 01 00 00 00 02 00 00 00 02 00 00 00 00 00 00 00 03 00 00 00 04 00 00 00 02 3f 80 00 00 00 00 00 00 00 00 00 00 3f 80 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00
```

### 7.5 Muestras de entrenamiento (CUBS v1)

Dataset que guarda el controller (por SHA-256) y del que salen las muestras de `W_TASK_GRAD`:

```
magic     4 B ASCII "CUBS"
version   int32 = 1
tipoModelo int32, alto int32, ancho int32, nClases int32, nMuestras int32
por muestra: etiqueta int32, píxeles u8[alto × ancho]
```

## 8. `AIController` ↔ `AIController` (`0xB0–0xB7`)

| Tipo | Nombre | Carga |
| --- | --- | --- |
| `0xB0` | `C_HELLO` | `str idController` |
| `0xB1` | `C_HAVE` | `u32 n`, `n × sha` (blobs que tengo: modelos, datasets, checkpoints) |
| `0xB2` | `C_WANT` | `u32 n`, `n × sha` (los que me faltan) |
| `0xB3` | `C_BLOB_PART` | `sha blob`, `u8 clase` (1 modelo, 2 dataset, 3 checkpoint), `u32 parte`, `u32 total`, `bytes datos` |
| `0xB4` | `C_JOB` | `u64 jobId`, `u8 estado`, `u32 época`, `bytes sha` (checkpoint o resultado; vacío si aún no hay) |

- `C_HAVE` al conectar y cada 10 s. Sin consenso: los blobs son inmutables (D-9).
- **Quién entrena:** el controller `A`. El `B` sigue los `C_JOB` (cada 5 s); si `A` calla 20 s, `B` adopta el
  trabajo desde el último checkpoint que tenga. Si `A` vuelve, no retoma un trabajo que `B` adoptó.

`C_HAVE` (un blob, `emb2`) y `C_JOB` (trabajo 14 listo, época 20, `emb2`):

```
00 00 00 29 b1 00 00 00 01 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5
00 00 00 32 b4 00 00 00 00 00 00 00 0e 02 00 00 00 14 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5
```

## 9. Agente ↔ consola (`0xC0–0xCF`, herramienta)

Java en los dos lados; no entra al zip.

| Tipo | Nombre | Carga |
| --- | --- | --- |
| `0xC0` | `AG_HELLO` | `str idPc`, `str so`, `str token`, `u16 n`, `n × str rol` (lista blanca) |
| `0xC1` | `AG_START` | `u64 reqId`, `str rol`, `str algoritmo`, `str corrida`, `u16 n`, `n × str argumento` |
| `0xC2` | `AG_KILL` | `u64 reqId`, `str rol` (abrupto) |
| `0xC3` | `AG_STOP` | `u64 reqId`, `str rol` |
| `0xC4` | `AG_RESTART` | `u64 reqId`, `str rol` |
| `0xC5` | `AG_STATUS` | `u64 reqId` |
| `0xC6` | `AG_STATUS_RESP` | `u64 reqId`, `u16 n`, `n ×` (`str rol`, `u64 pid`, `u64 segundos`, `f32 cpu`, `u64 ramBytes`) |
| `0xC7` | `AG_LOGS` | `u64 reqId`, `str rol`, `u32 líneas` |
| `0xC8` | `AG_LOGS_RESP` | `u64 reqId`, `u32 n`, `n × str línea` |
| `0xC9` | `AG_OK` | `u64 reqId` |
