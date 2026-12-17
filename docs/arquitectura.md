# Arquitectura

Estado: **acordada** (6 y 7 de dic de 2026). Lo que sigue abierto está en `pendientes.md`. Los contratos exactos
están en `interfaces.md` y `maquina-estados.md`. El porqué de cada decisión está en `decisiones.md` (citado como D-n).

## 1. Vista general

```
Clientes ──► Sistema ◄── Cámaras IP

Sistema = ConsensusSubsystem ◄──interfaz única──► AISubsystem
           (N × MainServer)                        (AIController ×2 + AIWorker ×n)
```

- Los **clientes** y las **cámaras** solo hablan con instancias de `MainServer`. Nunca con el subsistema de IA.
- Los dos subsistemas **interactúan pero no se tocan**: no comparten estado ni archivos; solo intercambian
  mensajes por la interfaz de `interfaces.md` §3 (D-1).

## 2. Entidades

### 2.1 Externas

| Entidad | Qué es | Habla con |
| --- | --- | --- |
| Cámara IP | Cámaras IP del profesor, cámara web de una laptop o celular con app de cámara IP, expuestas como una URL de video en la red local, a 640×480 o menos (D-28): MJPEG o JPEG por HTTP | `MainServer` (que se conecta a ella) |
| Cliente vigilante | Solo lee: tabla de detecciones (rostros, nombres, frame, fecha y hora, cámara), continua | `MainServer` |
| Cliente de registros | Escribe registros uno por uno a mano (`MANUAL_ENTRY`); en modo masivo es el generador de carga del benchmark | `MainServer` |
| Cliente de alta | Da de alta una persona: nombre + 5 a 10 fotos (cámara del celular o archivos) | `MainServer` |

Los tres tipos de cliente pueden ser pantallas de la misma app. Implementaciones: app Android (Java, SDK de
Android), cliente web (JS del navegador a través de la pasarela). El desktop Swing de Dog puede mantenerse como
cliente extra.

### 2.2 ConsensusSubsystem

Formado por **N instancias de `MainServer`** (N máximo fijo y configurable; 4 en el despliegue base, D-12).
Cada instancia es **un proceso Java** que carga el detector en Rust como biblioteca dinámica (D-6). Contiene:

| Módulo | Función | Origen |
| --- | --- | --- |
| Puerto de clientes | Protocolo de tramas cliente↔nodo; cualquier instancia atiende; redirección si no puede ordenar | Dog |
| Pasarela web | HTTP escrito a mano que transporta tramas para el navegador | Dog |
| Motor de consenso | `ConsensusEngine` intercambiable: VR, Tendermint, Narwhal y HotStuff (D-5) | Dog + nuevo |
| WAL | Log duradero; un solo hilo escribe | Dog |
| Máquina de estados | Aplica las entradas del registro (§4); determinista | nueva |
| Almacén por quórum | Fotos, frames y fotos de alta, por SHA-256, replicados en 3 de 4; sin orden ni consenso | Dog |
| Módulo de cámaras | Atiende las cámaras que la máquina de estados le asigna (§5): lee MJPEG o pide JPEG por HTTP, muestrea, decodifica (`javax.imageio`), detecta, filtra, pide embeddings, compara con la galería, sube el frame y propone `DETECTION` | nuevo |
| Detector (Rust, FFI) | CNN cara/no cara totalmente convolucional, multiescala, NMS; recibe píxeles en gris, devuelve cajas y recortes normalizados | nuevo |
| Monitor | Ventana o consola que muestra el log aplicándose en vivo (los "monitores de los workers n") y el video de cada cámara con las cajas y los nombres (obligatorio, D-29) | nuevo |

### 2.3 AISubsystem

| Entidad | Instancias | Función | Estado |
| --- | --- | --- | --- |
| `AIController` (Go) | 2, activos a la vez | Plano de control: recibe peticiones, despacha a workers de forma asíncrona, correlaciona respuestas, coordina el entrenamiento distribuido, guarda los modelos versionados y el dataset | Blando: despachador, pendientes, registro de workers. Duradero: modelos, trabajos de entrenamiento, dataset (D-9) |
| `AIWorker` (C++) | n, uno o más por PC | Tiene la red completa cargada. Calcula embeddings (inferencia) o gradientes (entrenamiento). Rol configurable por el controller | Sin estado duradero |

El subsistema de IA **no conoce** cámaras, personas ni detecciones: recibe recortes y devuelve vectores; recibe
trabajos de entrenamiento y devuelve modelos.

## 3. Qué se consensúa y qué no

**Se consensúa una sola cosa: el orden de las entradas del log.** Como la máquina de estados es determinista,
todas las instancias llegan al mismo estado (D-3).

| Dato | ¿Pasa por consenso? | Cómo se replica o recupera |
| --- | --- | --- |
| Entradas del registro (§4) | **Sí** | Log replicado por el algoritmo en uso |
| Frames de video | No | Efímeros; si se pierde uno, viene el siguiente |
| Micro trabajos de la CNN | No | El controller reintenta en otro worker |
| JPEG de frames con detección, fotos de alta | No | Almacén por quórum, por SHA-256 (solo el hash va al log) |
| Pesos de modelos | No | Almacén duradero del `AIController`, por SHA-256; en el log solo la versión |

El consenso garantiza que el registro sea **único, ordenado y duradero**. **No** garantiza que el reconocimiento
sea correcto. Límite conocido heredado de Dog: las entradas no van firmadas, así que un nodo bizantino podría
inventar una entrada.

## 4. Entradas del log (máquina de estados)

Campos, validaciones y resultados: `maquina-estados.md`.

| Entrada | Qué decide |
| --- | --- |
| `DETECTION` | "La instancia i vio a la persona p (o desconocido) en la cámara c a la hora t, con la versión de modelo v", con el hash del frame y las cajas. Una sola vez (clave de idempotencia) |
| `MANUAL_ENTRY` | Registro ingresado a mano por un cliente; la transacción del benchmark es una `DETECTION` sintética (D-20) |
| `PERSON_ADD` | Alta: id, nombre, hashes de las fotos y de sus recortes, prototipo (embedding promedio) y versión de modelo con la que se calculó; la galería vive en el log (D-10) |
| `MODEL_ACTIVE` | Desde este punto del log rige el modelo v (detector o embeddings, por SHA-256); con embeddings lleva la galería completa recalculada para v, para que modelo y galería cambien en el mismo instante (D-11) |
| `CAMERA_ADD` / `CAMERA_REMOVE` | Catálogo de cámaras (id, dirección) |
| `INSTANCE_DOWN` / `INSTANCE_UP` | Conjunto de instancias vivas; base de la asignación de cámaras |
| `TRAIN_REQUEST` | Pide un entrenamiento; su índice es el `jobId` (D-9, D-37) |

## 5. Asignación de cámaras

Regla determinista calculada por cada instancia sobre su máquina de estados (D-12):

```
dueño(c) = la primera instancia viva en la secuencia  c mod N, (c+1) mod N, (c+2) mod N, …
```

- N es el número de instancias configuradas en el clúster (4 en el despliegue base), no las vivas. No debe ser
  mayor que las instancias configuradas: las cámaras cuyo resto cae en un id inexistente se acumularían en la
  misma instancia. La membresía del clúster es fija, como en Dog.
- El conjunto de vivas sale del log (`INSTANCE_DOWN`/`INSTANCE_UP`), nunca de la vista local de cada nodo.
- Cualquier instancia que detecte un timeout de otra (o de su propio módulo de cámaras) propone `INSTANCE_DOWN`;
  los duplicados se ignoran. Al volver, la instancia propone `INSTANCE_UP`.
- Con VR, Tendermint, Narwhal o HotStuff la regla es la misma: no depende de que haya un líder.

## 6. Recorrido de una detección

1. El módulo de cámaras lee el MJPEG de cada cámara que le toca (un hilo por cámara), separa los JPEG por su
   delimitador y se queda con 2 a 5 por segundo; cola corta que descarta lo viejo.
2. Decodifica con `javax.imageio`, convierte a gris y llama al detector (Rust, en proceso). Recibe cajas y
   recortes 64×64 normalizados.
3. Envía los recortes al `AIController` (`EMBED`). Recibe un embedding por recorte.
4. Compara cada embedding con la galería por similitud coseno; si la mejor supera el umbral, es esa persona;
   si no, desconocido.
5. Filtro temporal: un evento por (cámara, persona) y silencio durante T segundos mientras siga a la vista. En el
   modo de prueba sin filtro (D-15) se omite este paso.
6. Sube el JPEG del frame al almacén por quórum y obtiene su hash.
7. Propone `DETECTION` a su motor de consenso. Al confirmarse, los clientes la reciben como evento y piden el
   frame por hash; la miniatura de cada cara se recorta en el cliente con las coordenadas.

## 7. Recorrido de un alta

1. El cliente de alta sube las fotos al almacén y pide el alta con el nombre.
2. `MainServer` pasa cada foto por **el mismo pipeline** que un frame (detector → recorte); rechaza fotos sin
   cara o con más de una. Guarda los recortes en el almacén: se reutilizan para recalcular la galería cuando
   cambia el modelo (D-11).
3. Pide los embeddings al `AIController` y calcula el prototipo (promedio normalizado).
4. Propone `PERSON_ADD`. Al confirmarse, todas las instancias reconocen a la persona. No hay reentrenamiento.

## 8. Modelos de IA

| Modelo | Arquitectura | Dónde corre | Entrenamiento |
| --- | --- | --- | --- |
| Detector | CNN cara/no cara sobre 24×24, convertida a totalmente convolucional; 2–3 escalas; NMS | En cada `MainServer` (Rust, FFI) | Offline, una vez, distribuido en el subsistema de IA. Positivos: recortes de caras; negativos: fondos (idealmente de las propias cámaras) + minería de falsos positivos |
| Embeddings | CNN clasificadora sobre 64×64 gris entrenada con muchas identidades de un dataset público de caras; se quita la softmax; capa de embedding de 128 **sin ReLU**, normalizada a longitud 1 | `AIWorker` (C++) | Distribuido (paralelismo de datos, D-8). Ocasional: solo al mejorar la red, no al dar de alta personas |

El umbral de "desconocido" se calibra con pares de verificación de personas que la red no vio en el
entrenamiento. Las arquitecturas y un umbral de referencia se validan antes en PyTorch, fuera del sistema; el
umbral final se vuelve a medir con los pesos del modelo real (D-23).

## 9. Distribución del cómputo

- **Entre workers: paralelismo de datos.** Cada worker tiene el modelo completo; la unidad de trabajo es un
  recorte (inferencia) o un sublote (entrenamiento). Sin sincronización entre workers (D-8).
- **Dentro de un worker: paralelismo con hilos** sobre la misma imagen o lote (reparto por filtros/filas, como
  los micro chunks del parcial).
- **Sistema: pipeline de etapas** conectadas por colas (captura → detección → embeddings → filtro → registro).
- **Planificación por créditos:** cada worker tiene k tareas en vuelo; pide más al terminar. El balance de carga
  sale solo con workers heterogéneos.
- Modo `tensor` (barrera por capa, el del parcial) se conserva solo como comparación en el benchmark.

## 10. Despliegue base

| PC | SO (asignación final en `pendientes.md`) | Procesos |
| --- | --- | --- |
| PC1 | Windows | `MainServer` 1, `AIWorker`, pasarela web |
| PC2 | Linux | `MainServer` 2, `AIWorker`, `AIController` A |
| PC3 | Linux | `MainServer` 3, `AIWorker` |
| PC4 | Linux | `MainServer` 4, `AIWorker`, `AIController` B |

Red: router propio sin internet, `192.168.50.0/24`, reservas DHCP por MAC (PCs `.11–.14`, cámaras `.21–.23`,
celular vigilante `.31`). Modo LAN (PCs por cable) y modo WiFi (todo inalámbrico); los celulares siempre WiFi.

Puertos (los que usan el código y las configuraciones; las IPs siguen pendientes):

| Servicio | Puerto |
| --- | --- |
| `MainServer` clientes / consenso / archivos | `7001–7008` / `7101–7108` / `7201–7208` (uno por id de instancia) |
| `AIController` para `MainServer` | `7601` |
| `AIController` para workers | `7602` |
| `AIController` ↔ `AIController` | `7603` |
| Pasarela web | `8080` (PC1) |
| Agente de despliegue | `7900` |
| Cámaras | las del profesor (JPEG por HTTP); `camara-web-cpp` en `8081` de cada laptop |

En `cluster.properties`, `ai.controller.1` es A y `ai.controller.2` es B, cada uno con su puerto para `MainServer`;
el de workers y el de pares son ese puerto `+1` y `+2`. Cuando A y B corren en la misma PC (pruebas y despliegue
local), B usa `7611–7613`.

Orden de arranque (enunciado): `MainServer` (nodos de consenso) → `AIController` → `AIWorker` → módulos de
cámaras → clientes. El agente de despliegue lo automatiza (D-17).

## 11. Valores operativos (D-35)

| Valor | Propuesta | Criterio |
| --- | --- | --- |
| Muestreo | 3 frames/s por cámara | Una persona caminando está 1–3 s en cuadro; con menos de 2 se la puede perder. Costo = cámaras × fps × tiempo del detector |
| Filtro temporal T | 15 s | Una detección por (cámara, persona); el reloj se reinicia mientras siga a la vista: se vuelve a registrar solo si desaparece más de T |
| Modo de prueba sin filtro | Desactivado | D-15: activarlo solo para medir el consenso con cámaras |
| Confirmación | 2 de los últimos 3 frames | Evita falsos positivos de un solo frame |
| Desconocidos | Mismo filtro, agrupando por superposición de cajas en frames seguidos | No tienen id |
| Detector | Puntuación 0,85–0,9; NMS con superposición 0,3 | Modelo del 13 dic en WIDER FACE (validación, 640×480): 0,877 → 69 % de caras y 0,20 falsos positivos por imagen; 0,9 → 68 % y 0,16 (D-35). Falta corroborarlo con video real |
| Umbral de similitud | 0,40 (D-38) | Galería de unas 10 personas con `emb-v1-ampliado-5000`: 79,5 % bien identificados, 9,1 % de desconocidos aceptados |
| Créditos por worker | 2 | Uno calculando y otro en tránsito |
| Timeout de `EMBED` | 1 s; luego se reintenta en el otro controller | Perder algún frame antes que acumular retraso |
| Timeout para `INSTANCE_DOWN` | 3–5 s, mayor que el plazo de elección | Si es menor, las cámaras saltan de instancia sin motivo |
| N | Igual al número de instancias configuradas (4) | D-12 |

