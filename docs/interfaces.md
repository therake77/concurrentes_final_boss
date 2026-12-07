# Interfaces entre módulos

Estado: **BORRADOR, no congelado.** Define qué mensajes existen y qué llevan, para que cada módulo pueda
diseñarse. Antes de implementar el cable de una interfaz hay que: asignar códigos de tipo, fijar el orden exacto
de campos, agregar ejemplos en hexadecimal y congelarla con acuerdo del equipo. Un agente que necesite un detalle
que no está aquí se detiene y avisa (ver `AGENTS.md`).

## 1. Convenciones comunes

Se reutiliza el formato de trama de Dog Messenger (`pc4-cocurrentes/docs/protocolo-cable.md` §1–§2):

```
┌──────────────┬──────────┬──────────────────┐
│ largo  (u32) │ tipo (u8)│ carga (largo-1 B)│
└──────────────┴──────────┴──────────────────┘
```

- Enteros big-endian; `str` = `u16 largo` + UTF-8; `bytes` = `u32 largo` + datos; carga máxima 1 MiB.
- Tipos desconocidos se ignoran. Trama truncada se descarta. Largo fuera de rango cierra la conexión.
- `f32` = IEEE 754 big-endian. Vectores = `u32 n` + `n × f32`.
- Todo mensaje de petición lleva `u64 reqId` elegido por quien pide; la respuesta lo repite.
- Rangos de tipo propuestos: `0x01–0x0F` generales (los de Dog: `ERROR`, `PING`, `PONG`, `STATE_REQ`,
  `STATE_RESP`); `0x10–0x3F` cliente↔`MainServer`; `0x40–0x6F` y siguientes, algoritmos de consenso (los de Dog
  más los nuevos); `0x70–0x7F` almacén; `0x90–0x9F` `MainServer`↔`AIController`; `0xA0–0xAF`
  `AIController`↔`AIWorker`; `0xB0–0xB7` `AIController`↔`AIController`; `0xC0–0xCF` agente↔consola.

## 2. `MainServer` ↔ `AIController` (la interfaz entre subsistemas)

`MainServer` abre la conexión. Conoce las direcciones de los dos controllers y reintenta en el otro ante timeout
o `ERROR`.

| Mensaje | Sentido | Contenido |
| --- | --- | --- |
| `AI_HELLO` | MS → AC | `u8 idInstancia`, `str corrida` |
| `GET_MODEL` | MS → AC | `reqId`, `u8 tipoModelo` (1 detector) |
| `MODEL` | AC → MS | `reqId`, `u8 tipoModelo`, `u32 versión`, `bytes sha256`, `bytes pesos` (en varias tramas si supera 1 MiB: `u32 parte`, `u32 total`) |
| `EMBED` | MS → AC | `reqId`, `u32 versiónModelo` (obligatoria: la vigente según la máquina de estados de quien pide, D-11), `u16 n`, `n × bytes recorte` (64×64 `u8` en gris, ya normalizado por el detector) |
| `VERSION_NOT_LOADED` | AC → MS | `reqId`, `u32 versiónModelo` (ningún worker la tiene todavía; el controller ordena cargarla y `MainServer` reintenta) |
| `EMBED_RESULT` | AC → MS | `reqId`, `u32 versiónModelo`, `u16 n`, `n × vector` (128 `f32`, longitud 1) |
| `BUSY` | AC → MS | `reqId` (cola llena; `MainServer` descarta el frame) |
| `TRAIN` | MS → AC | `reqId`, `u64 jobId` (índice del log que lo pidió), `u8 tipoModelo` (2 embeddings), parámetros (`PENDIENTE`) |
| `TRAIN_STATUS` | AC → MS | `u64 jobId`, `u8 estado` (en cola, entrenando, listo, error), `u32 época`, `f32 pérdida` |
| `MODEL_READY` | AC → MS | `u64 jobId`, `u32 versión`, `bytes sha256` |
| `AI_STATUS_REQ` / `AI_STATUS` | MS → AC / AC → MS | workers por rol, colas, versión vigente de cada modelo (alimenta monitores y consola) |

El dataset de entrenamiento pertenece al subsistema de IA (D-9) y se carga con una herramienta propia
(`PENDIENTE`). Las fotos de alta **no** se envían al controller para entrenar: solo sus recortes para `EMBED`.

## 3. `AIController` ↔ `AIWorker`

El worker abre la conexión a **los dos** controllers. Planificación por créditos: el worker anuncia cuántas
tareas acepta en vuelo.

| Mensaje | Sentido | Contenido |
| --- | --- | --- |
| `W_REGISTER` | W → AC | `str lenguaje`, `u16 núcleos`, `u16 hilos`, `u16 crédito`, lista de (`u8 tipoModelo`, `u32 versión`) ya cargados |
| `W_ROLE` | AC → W | `u8 rol` (1 embeddings, 2 gradientes, 3 detector centralizado para comparación), `u32 versión` |
| `W_MODEL_REQ` / `W_MODEL` | W → AC / AC → W | pedir y recibir pesos por versión (en partes) |
| `W_LOAD` | AC → W | `u32 versión`: cargarla junto a las que ya tiene (un worker puede tener dos versiones a la vez, D-11) |
| `W_UNLOAD` | AC → W | `u32 versión`: descargarla (nadie la pidió durante el plazo) |
| `W_TASK_EMBED` | AC → W | `u64 taskId`, `u32 versión`, `u16 n`, `n × bytes recorte` |
| `W_RESULT_EMBED` | W → AC | `u64 taskId`, `u32 computeMs`, `u16 n`, `n × vector` |
| `W_TASK_GRAD` | AC → W | `u64 taskId`, `u64 jobId`, `u32 versiónPesos`, sublote (`PENDIENTE`: muestras en el mensaje o referencias al dataset) |
| `W_RESULT_GRAD` | W → AC | `u64 taskId`, `u32 computeMs`, `f32 pérdida`, gradientes en el mismo orden que el formato de pesos (§6) |
| `W_WEIGHTS` | AC → W | `u64 jobId`, `u32 paso`, pesos actualizados tras promediar (o diferencia, `PENDIENTE`) |
| `W_HEARTBEAT` | ambos | `u16 tareasEnVuelo`, `f32 carga` |

Timeouts: tarea sin respuesta en `task.timeout.ms` se reenvía a otro worker; resultados duplicados se descartan
por `taskId`.

## 4. Entradas del log (máquina de estados de `MainServer`)

Sobre común (heredado de Dog, adaptado): `u8 tipoEntrada | str origen | u64 seq | cuerpo`. `origen + seq` es la
clave de idempotencia.

| tipoEntrada | Nombre | Cuerpo (borrador) |
| --- | --- | --- |
| 1 | `DETECTION` | `u8 idInstancia`, `u16 cámara`, `u64 horaMs`, `u32 versiónModelo`, `bytes sha256Frame`, `u16 n`, `n ×` (`u16 x`, `u16 y`, `u16 ancho`, `u16 alto`, `u32 personaId` (0 = desconocido), `f32 similitud`) |
| 2 | `MANUAL_ENTRY` | `str texto` (registro manual de un cliente). La transacción del benchmark es una `DETECTION` sintética (D-20) |
| 3 | `PERSON_ADD` | `u32 personaId`, `str nombre`, `u16 n`, `n ×` (`bytes sha256Foto`, `bytes sha256Recorte`), `u32 versiónModelo`, `vector prototipo` (`PENDIENTE` P-6) |
| 4 | (reservado) | Antes `GALLERY_UPDATE`; se fusionó en `MODEL_ACTIVE` |
| 5 | `MODEL_ACTIVE` | `u32 versión`, `bytes sha256`, `u16 n`, `n ×` (`u32 personaId`, `vector prototipo`): galería completa para esa versión |
| 6 | `CAMERA_ADD` | `u16 cámara`, `str dirección` (host:puerto/ruta MJPEG), `str nombre` |
| 7 | `CAMERA_REMOVE` | `u16 cámara` |
| 8 | `INSTANCE_DOWN` | `u8 idInstancia`, `u8 motivo` (nodo, módulo de cámaras) |
| 9 | `INSTANCE_UP` | `u8 idInstancia` |

Reglas de aplicación, validaciones y forma canónica para el hash del estado: por escribir en
`maquina-estados.md`, con kit de vectores como en Dog.

## 5. Detector (FFI Java ↔ Rust)

Biblioteca `cdylib`, interfaz C, sin estado global (una instancia por handle; seguro llamar desde varios hilos
con handles distintos).

```c
void*  det_crear(const uint8_t* pesos, size_t n_pesos);          // NULL si los pesos no son válidos
void   det_destruir(void* h);
int    det_detectar(void* h,
                    const uint8_t* gris, uint32_t ancho, uint32_t alto,
                    float umbral,
                    Caja* cajas, uint32_t max_cajas,
                    uint8_t* recortes /* max_cajas × 64×64 */);   // devuelve n ≥ 0, o < 0 = error
typedef struct { uint16_t x, y, ancho, alto; float puntuacion; } Caja;
```

- Escalas, tamaño de ventana y NMS: parámetros internos del modelo (`PENDIENTE` valores).
- Enlace desde Java: **JNI** (D-6). La biblioteca expone además funciones `Java_<paquete>_<Clase>_<método>` que
  envuelven las de arriba, con los tipos de JNI declarados a mano en Rust. Nombres exactos: por fijar al
  congelar esta interfaz.
- Prueba obligatoria: el mismo frame da las mismas cajas (con tolerancia) que la implementación de referencia en
  Java.

## 6. Formato de pesos

Se parte del formato `CUBW` de `open-ai-cubes` (`docs/protocolo.md` §3: capas `LINEAR`, `CONV`, `FLATTEN`,
`MAXPOOL`, `float32` big-endian). Cambios necesarios (`PENDIENTE` de especificar):

- Activación `NONE` para la capa de embedding y marca de "normalizar a longitud 1".
- Tipo de modelo, versión y forma de entrada en la cabecera.
- Para el detector: la capa densa convertida a convolución.

## 7. `AIController` ↔ `AIController`

Anti-entropía de blobs inmutables: `C_HAVE` (lista de sha256 que tengo), `C_WANT` (los que me faltan),
`C_BLOB` (sha256 + datos en partes), `C_JOB` (estado de un trabajo de entrenamiento por `jobId`). La versión
vigente se deriva del `jobId` mayor terminado (D-9).

## 8. Agente ↔ consola (herramienta)

`AG_HELLO` (id de PC, SO, roles disponibles), `AG_START` (rol, algoritmo, corrida), `AG_KILL`, `AG_STOP`,
`AG_RESTART`, `AG_STATUS` → `AG_STATUS_RESP` (procesos, PID, tiempo, CPU, RAM), `AG_LOGS` (rol, n líneas).
Token compartido en `AG_HELLO`. El agente solo ejecuta roles de su lista blanca. La consola corre en una PC de
la LAN (por defecto PC1); no entra al zip.
