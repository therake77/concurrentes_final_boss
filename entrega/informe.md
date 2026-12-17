<!-- INICIO-INSTRUCCIONES -->
# Cómo se rellena este informe (esta parte no sale en el PDF)

1. Cada casilla amarilla del PDF viene de una marca `[[RELLENAR · quién · qué va · de dónde sale]]`, escrita **en una sola línea**.
   Al rellenar, borra la marca entera y escribe el texto, la cifra o la figura en su lugar. No dejes marcas "para después".
2. `./compilar-informe.sh` arma el borrador en `build/informe-borrador.pdf`, con las casillas a la vista.
   `./compilar-informe.sh final` escribe `informe.pdf` solo si no queda ninguna marca; si queda alguna, la lista con su responsable.
3. Cada cifra lleva su fuente: el archivo de la corrida o el comando que la produjo, y en qué red se midió (LAN, WiFi o loopback; no se mezclan, D-18).
   Sin archivo de corrida no entra. Los datos sintéticos no se presentan nunca como resultado.
4. Vocabulario de `docs/glosario.md`: "rostro (objeto)" la primera vez y luego "rostro" (A-4); "nodo de consenso (`MainServer`)" frente a
   "trabajador de IA (`AIWorker`)" (A-6).
5. Cada uno escribe su parte y Aaron integra. Las figuras van en `entrega/figuras/` (SVG o PNG) y se citan con `![pie](/entrega/figuras/nombre.svg)`.
   Los diagramas de protocolo ya están en `docs/diagramas/` y se citan con `/docs/diagramas/…` (la ruta parte de la raíz del repositorio).
6. El zip excluye este archivo (`*.md`): lo que se entrega es `informe.pdf`.
<!-- FIN-INSTRUCCIONES -->

# Resumen

Construimos un sistema distribuido de reconocimiento de rostros (objeto): cámaras IP, un detector propio en Rust que cada nodo de consenso
(`MainServer`, Java) carga por JNI, redes neuronales escritas por nosotros en un subsistema de IA (`AIController` en Go y `AIWorker` en C++), un
registro replicado con cuatro algoritmos de consenso intercambiables (VR, Tendermint, Narwhal con el orden de Bullshark y HotStuff) y clientes
vigilantes en Android y en la web. Todo usa sockets nativos y solo la biblioteca estándar de cada lenguaje.

Medimos el 17 de diciembre de 2026, solo en WiFi y con 4 PCs; el nodo 4 corrió en una PC de reemplazo más lenta y el simulador de cámaras
compartió CPU con el nodo 1. Con 1 000 000 de `DETECTION` sintéticas (8 conexiones, ventana de 64), VR confirma 14 501 por segundo
(p50 33 ms, p99 72 ms), Tendermint 5 007, Narwhal 3 836 y HotStuff 3 009. La inferencia pasa de 909 a 1 995 recortes por segundo al sumar
3 `AIWorker` (2,2×, lote 8). Con cámaras emuladas el sistema se satura en c = 24 sin filtro temporal (p99 de 2 359 ms). El modelo oficial de
embeddings (5 000 identidades, pesos de PyTorch, umbral 0,40), medido por Jose sin que lo reprodujéramos, acierta el 87,5 % de los pares.
Falta la corrida en LAN por cable, la medición en Windows y el entrenamiento distribuido entre varias PCs.

# Introducción y alcance

## El problema

Sistema distribuido de reconocimiento de rostros: cámaras IP, reconocimiento con redes neuronales propias, un registro replicado con
algoritmos de consenso y clientes vigilantes (Android y web) (`AGENTS.md`).

El enunciado del examen final (`Final262_cc4P1-v07.pdf`, CC4P1, 2026-II) pide cámaras que envían video a un servidor de testeo (que resultó ser el propio
nodo de consenso, D-2), el reconocimiento de rostros con redes neuronales propias y un registro replicado por algoritmos de consenso, «para garantizar si
un nodo falla, los demás continúen». Los clientes vigilantes muestran las detecciones en vivo (miniatura del rostro, nombre o «desconocido», cámara, fecha y
hora; un clic abre el frame con la caja, D-30), permiten ingresar registros uno por uno y dar de alta a personas con sus fotos. El enunciado deja libre
la estrategia de distribución del cómputo de IA (D-8) y el lenguaje del entrenamiento (D-4).

También pide medir: el consenso con cargas de 1 000 a 1 000 000 de transacciones y con cámaras que identifican constantemente (D-15, D-20), la
escalabilidad en el número c de cámaras (D-31), el entrenamiento secuencial frente al paralelo y distribuido (D-32), la inferencia contra el número de workers
y la exactitud contra el tamaño n de la galería (D-10). El proyecto añade sus propias reglas de implementación (`AGENTS.md`): sockets nativos, solo la
biblioteca estándar de cada lenguaje, Linux y Windows, sin internet en tiempo de ejecución.

Requisitos, tal como los recogen `docs/decisiones.md` y `docs/plan.md` (el PDF no está en el repositorio), y la sección de este informe que responde a cada uno:

1. Varias cámaras como fuente: las del profesor (JPEG por HTTP) y cámaras web de laptops, con un mínimo de 3 (D-28). Sección «Cámaras y reconocimiento en el borde».
2. Detección de rostros con una red propia, en el borde (D-6, D-7). Sección «Detector de rostros».
3. Reconocimiento con redes escritas por nosotros, inferencia repartida entre workers y entrenamiento secuencial y distribuido (D-8, D-10, D-32). Sección «Subsistema de IA».
4. Registro único, ordenado y duradero que sobrevive a la caída de un nodo, con cuatro algoritmos de consenso (D-3, D-5). Sección «Consenso».
5. Banco de pruebas del consenso: cargas de 1 000 a 1 000 000, p50 y p99, recuperación tras matar al líder y líneas de código por algoritmo (D-20). Sección «Banco de pruebas de consenso (D-20)».
6. Evaluar el consenso con cámaras que identifican constantemente, con el modo sin filtro temporal (D-15), y la escalabilidad en c cámaras (D-31). Sección «Escalabilidad en el número de cámaras c (D-31)».
7. Exactitud del reconocimiento contra el tamaño n de la galería (D-10). Sección «Exactitud del reconocimiento».
8. Clientes: vigilante con clic y cambio de instancia (D-30), registros uno por uno (`MANUAL_ENTRY`) y alta de personas (D-16). Sección «Cliente Android y cliente web».
9. Monitores del log y del video, con cajas y nombres, en cada nodo (D-29, D-36). Sección «Cámaras y reconocimiento en el borde».
10. Despliegue en varias PCs con Linux y Windows, sin internet y con arranque ordenado (D-17 a D-19). Sección «Despliegue y operación».
11. Diagramas de arquitectura y de protocolo de cada algoritmo. Secciones «Arquitectura» y «Consenso».
12. Hilos donde corresponda, documentados por módulo, con sockets nativos y solo biblioteca estándar (`AGENTS.md`). Secciones «Arquitectura» y «Anexo A».
13. Entregables: código, informe, presentación y un video vertical de un minuto, aparte (D-27). Sección «Fuentes» para el código reutilizado.

[[RELLENAR · Aaron · contrastar esta lista con el enunciado y corregir las frases que difieran · Final262_cc4P1-v07.pdf, que no está en el repositorio]]

## Ambigüedades del enunciado y cómo se leyeron

| Id | Frase | Lectura |
| --- | --- | --- |
| A-1 | Video vertical de aproximadamente un minuto | Entregable aparte, sin relación con el repositorio (D-27) |
| A-2 | "Poder ingresar cada cliente, los registros uno por uno, y visualizarlos en los monitores de los workers n" | Cliente de registros (`MANUAL_ENTRY`) y monitor del log en cada `MainServer` (D-36) |
| A-3 | "Workers n" | Los nodos de consenso (`MainServer`), por la figura de la página 4 ("Trabajador") |
| A-4 | "Objeto" y "rostro" usados como sinónimos | En el informe: "rostro (objeto)" una vez, luego "rostro" |
| A-5 | "Tomar como base las explicaciones y el código de clase" | Los entregables anteriores del curso: `open-ai-cubes` (parcial) y `pc4-cocurrentes` (Dog Messenger) (D-25) |
| A-6 | "Nodo" usado para servidores de entrenamiento, nodos de consenso y workers | Glosario: nodo de consenso (`MainServer`) frente a trabajador de IA (`AIWorker`) |
| D-2 | El servidor de testeo aparece como entidad aparte, dibujado del lado de los clientes del módulo de consenso | Es el mismo nodo de consenso (`MainServer`); el profesor lo confirmó el 7 de diciembre |
| D-5 | El enunciado menciona Raft en el servidor de testeo | Error del enunciado: el profesor no quiere Raft y lo corregirá. Se implementan VR, Tendermint, Narwhal (con el orden de Bullshark) y HotStuff |
| D-10 | "Entrenar con un grupo n de personas" e "incluir más personas nuevas" | Lo primero es el entrenamiento distribuido de la red de embeddings; lo segundo es el alta, que no reentrena. La n que se evalúa es el tamaño de la galería |
| D-15 | "Evaluar enfoque cámaras que constantemente estén identificando objetos, para evaluar desempeño del algoritmo de consenso" | Modo de prueba sin filtro temporal ni confirmación por varios frames: cada rostro de cada frame muestreado produce una `DETECTION`. Solo para medir |

Las filas A-2, A-3, A-4 y A-6 son las de `docs/pendientes.md`. A-1 y A-5 se resolvieron el 6 de diciembre. Las filas D-n recogen lecturas del enunciado
que `docs/decisiones.md` registra en la decisión indicada; el PDF del enunciado no está en el repositorio, así que las frases del enunciado se citan como
las transcribe ese documento.

## Reparto del trabajo

| Persona | Módulos | Secciones de este informe |
| --- | --- | --- |
| Ángel Aarón Flores Alberca | `MainServer` (núcleo, máquina de estados, protocolo de clientes, módulo de cámaras, asignación D-12, canalización de reconocimiento, monitores), `camara-web-cpp`, emulador de cámaras y barrido de c (D-31), dataset de embeddings con el recorte del detector (D-33), integración de punta a punta | Arquitectura, cámaras, despliegue, resumen |
| Amir Abants Canto Gamboa | detector en Rust (FFI/JNI), su dataset, su validación en PyTorch y su entrenamiento, formatos CUBW v2 y CUBS, cliente Android, exactitud contra n | Detector, Android, exactitud |
| Jarem Alexssander Villalobos Palomino | Narwhal y HotStuff (nuevos), con VR y Tendermint reutilizados de Dog Messenger (D-5, D-25), banco de pruebas de consenso, diagramas de protocolo, cliente web, consola y agentes de despliegue | Consenso, cliente web |
| Jose Estalin Muñoz Diaz | `AIController`, `AIWorker`, validación en PyTorch y entrenamiento de embeddings, comparación secuencial frente a distribuido (D-32), benchmark de inferencia, video vertical (D-27) | Subsistema de IA |

Los módulos y responsables son los de la sección «Reparto» de `docs/plan.md`, y `AGENTS.md` los refleja en la estructura del repositorio. Cada integrante
responde por sus módulos de punta a punta (código, pruebas, compilación en Linux y Windows, sus mediciones y su sección del informe). Un revisor lee los cambios
antes de unirlos a `main` y reemplaza al responsable si se atrasa: Aaron revisa a Jarem, Jarem a Aaron, Jose a Amir y Amir a Jose. Las decisiones pendientes las cierra
el equipo, no el responsable solo. Aaron integra el informe y la presentación; el video vertical es de Jose (D-27).

En la corrida del 17 de diciembre las PCs fueron: PC1 de Jarem, PC2 de Aaron, PC3 de Amir y, para el nodo 4, una PC de reemplazo llamada acecom, porque la PC de
Windows prevista no tenía SSH a tiempo (`bench/resultados/2026-12-17-wifi/LEEME.md`). `config/LEEME.md` asigna esa PC4 prevista a «Estalin».

[[RELLENAR · todos · confirmar el reparto final y que Estalin, dueño de la PC4, es Jose Estalin Muñoz Diaz · config/LEEME.md y docs/plan.md; los nombres completos los sabe el equipo]]

# Arquitectura

Responsable: Aaron. Material: `docs/arquitectura.md` (§1 a §3, §10, §11), D-1 a D-6, D-18, D-37 y `docs/interfaces.md`.

![Entidades, subsistemas y fronteras: las cámaras y los clientes solo hablan con los MainServer; el subsistema de IA solo recibe recortes y devuelve vectores](/entrega/figuras/arquitectura.svg)

El sistema son dos subsistemas que interactúan por una sola interfaz de mensajes y no comparten estado ni archivos (D-1). Las cámaras y los clientes solo
hablan con instancias de `MainServer`, nunca con el subsistema de IA (`docs/arquitectura.md` §1). Las decisiones de fondo:

- Cada `MainServer` es a la vez nodo de consenso y servidor de testeo (D-2), y carga el detector en Rust como biblioteca dinámica por JNI (D-6): al
  subsistema de IA viajan recortes de unos 4 KB, no frames completos.
- Un lenguaje por módulo (D-4): Java (`MainServer`, cliente Android), Rust (detector), Go (`AIController`), C++ (`AIWorker`, `camara-web-cpp`) y
  JavaScript del navegador (cliente web).
- El cómputo de IA se reparte por datos entre workers, con hilos dentro de cada worker y una canalización de etapas en el sistema (D-8). Los dos
  `AIController` están activos a la vez y se replican por SHA-256, sin consenso (D-9).
- Las cámaras se reparten entre las instancias con una regla determinista sobre el log: `dueño(c)` es la primera instancia viva en la secuencia `c mod N`,
  `(c+1) mod N`, … con N igual a las instancias configuradas (D-12).

- **Qué se consensúa y qué no.** Frames, cálculos de la CNN, imágenes y pesos no pasan por consenso: son efímeros (`docs/decisiones.md`).
  Lo único que se consensúa es el orden de las entradas del log: como la máquina de estados es determinista, las cuatro instancias llegan al mismo estado y al
  mismo `hashHistorial` (D-3). Los JPEG de los frames con detección y las fotos de alta van a un almacén por SHA-256 replicado en 3 de 4 instancias, sin orden ni
  consenso (al log solo entra el hash); los pesos de los modelos, al almacén del `AIController` (al log solo entra la versión). `ENROLL` y `MODEL_ACTIVATE` no son
  entradas: son pedidos de un cliente que el nodo atiende (detecta, calcula embeddings, recalcula la galería) y solo después propone `PERSON_ADD` o `MODEL_ACTIVE`
  (D-37). El consenso garantiza un registro único, ordenado y duradero; no garantiza que el reconocimiento sea correcto. Límite heredado de Dog Messenger: las
  entradas no van firmadas (`docs/arquitectura.md` §3). Las entradas son estas (`docs/maquina-estados.md` §2), cada una con la clave de idempotencia `origen` + `seq`
  (D-15, `docs/maquina-estados.md` §1):

| Tipo | Entrada | Qué decide |
| --- | --- | --- |
| 1 | `DETECTION` | la instancia i vio a la persona p (o a un desconocido) en la cámara c a la hora t con la versión de modelo v; lleva el hash del frame y las cajas; se aplica una sola vez |
| 2 | `MANUAL_ENTRY` | registro ingresado a mano por un cliente |
| 3 | `PERSON_ADD` | alta: id, nombre, hashes de las fotos y de sus recortes, prototipo y versión de modelo con la que se calculó (la galería vive en el log, D-10) |
| 4 | reservado | antes `GALLERY_UPDATE`; da `30 TIPO_DESCONOCIDO` |
| 5 | `MODEL_ACTIVE` | desde este índice rige el modelo v (detector o embeddings, por SHA-256); con embeddings lleva la galería recalculada, para que modelo y galería cambien juntos (D-11) |
| 6 y 7 | `CAMERA_ADD`, `CAMERA_REMOVE` | catálogo de cámaras |
| 8 y 9 | `INSTANCE_DOWN`, `INSTANCE_UP` | instancias vivas, base de la asignación de cámaras |
| 10 | `TRAIN_REQUEST` | pide un entrenamiento; su índice es el `jobId` (D-9) |

- **Contratos congelados.** `docs/interfaces.md` v1 y `docs/maquina-estados.md` (D-37).
  La versión 1.1 del 17 de diciembre hace que `MODEL_ACTIVATE` compruebe que el modelo se consiga y pasa el origen de la activación a
  `modelo-<sha16>-v<versión que tendrá>`, para poder volver a un modelo anterior; las tramas y el kit no cambian. Los ejemplos en hexadecimal de los contratos se
  copiaron a las pruebas de cada módulo, porque esas pruebas no pueden leer `docs/` (no va en el zip):

  - Tramas de cliente (`docs/interfaces.md` §2.7): `bench/consenso/pruebas/consenso/Pruebas.java`, `cliente-android/nucleo/src/test/java/vigia/EjemplosContrato.java` y
    `cliente-web/pruebas/ejemplos.mjs`.
  - Kit de la máquina de estados (`docs/maquina-estados.md` §7: 26 entradas y los dos hash finales): `mainserver-java/src/test/java/mainserver/nodo/NucleoTests.java`.
  - `AIController` y `AIWorker` (`docs/interfaces.md` §3, §4 y §8): `aicontroller-go/cable/cable_test.go` y `aiworker-cpp/pruebas/pruebas_nodo.cpp` (§3 y §4).
  - Pesos CUBW v2 (§7.4): `aicontroller-go/cubw/cubw_test.go`, `detector-rust/tests/formato.rs` y `aiworker-cpp/pruebas/pruebas.cpp`.

  El `hashEstado` final del kit lo calculó la implementación de referencia (`mainserver-java`); su recálculo independiente se trata en la sección «Consenso»,
  apartado «Máquina de estados y verificación».
- **Hilos y candados por módulo.** Cada módulo documenta qué hilos crea y qué protege cada candado (`AGENTS.md`): en el Javadoc de cada clase (Java), en el comentario de cabecera
  de cada archivo (Go, C++ y Rust) o en su `LEEME.md` (`consola/`). La tabla resume los módulos del sistema y las herramientas; el detalle de cada candado está
  en esos comentarios.

| Módulo | Hilos que crea | Qué protege cada candado |
| --- | --- | --- |
| `mainserver-java`, motores de consenso (`vr`, `tendermint`, `narwhal`, `hotstuff`) | Un `EventLoop` por motor (un solo hilo, con el nombre del algoritmo) ejecuta todo lo que toca el estado del motor: tramas, plazos, propuestas y avisos de durabilidad; los hilos de red solo encolan. `wal-escritor` es el único que escribe el WAL | Ninguno en los motores: el estado es de un solo hilo y lo único compartido es `state()`, una instantánea `volatile`. Ninguna trama sale antes del `fsync` del registro del que depende (`DurableOutbox`) |
| `mainserver-java`, nodo | `aplicador` (único que aplica el log y envía los `EVENT`); `clientes-accept` y un lector por conexión, con un `escritor-<nombre>` por conexión; `latidos-<id>` por cada otra instancia y `latidos-revisor`; `proponedor-plazos`; `altas` (2) y `activaciones` (1), para que un alta o una activación lenta no frene al lector; `modelos-io`; en el puerto de archivos, `archivos-accept`, `archivos-fondo`, `archivos-io`, `archivos-plazos` y un lector por conexión | El monitor de la máquina de estados (`synchronized`) lo toman el aplicador, al aplicar y al enviar `EVENT`, y el puerto de clientes, al suscribir: así un cliente no pierde ni repite índices. El resto son colecciones concurrentes y contadores atómicos |
| `mainserver-java`, cámaras y reconocimiento | Por cámara, `camara-N-lector-G` (conecta, lee, muestrea y reconecta) y `camara-N-proceso-G` (decodifica, detecta y pide embeddings); `camaras-vigilante`, que reinicia al hilo que se pase del plazo (D-26); `camaras-nodo` (reasignación y métricas); `ia-<host:puerto>` por controller e `ia-plazos` | `ModuloCamaras`: `synchronized` serializa agregar, quitar y cerrar. `ColaFrames` y cada `FiltroTemporal` (uno por cámara) tienen el suyo. La galería y el detector vigentes son `volatile` (los escribe el aplicador). Un handle del detector no es seguro entre hilos: cada hilo de proceso crea el suyo. `DetectorNativo.cargar` es `synchronized` sobre la clase, para cargar la biblioteca una sola vez |
| `mainserver-java`, monitores y pasarela web | Monitor: el hilo de eventos de Swing con un `Timer` de 200 ms (el aplicador solo encola), o `monitor-consola`. Pasarela: `pasarela-aceptar`, `http-<puerto>` por petición, `tunel-<id>` por túnel y `pasarela-reloj` | Ninguno en los monitores (cola concurrente). En cada túnel, un `ReentrantLock` para escribir al nodo y otro para el flujo SSE |
| `detector-rust` | `detectar` reparte las bandas de todas las escalas entre el hilo que llama y hasta `hilos − 1` hilos `detector` (`std::thread::scope`) que nacen y terminan dentro de la llamada; por omisión `hilos` es el menor entre 4 y los núcleos, o `DETECTOR_HILOS` | Ninguno: los hilos comparten solo datos de lectura y un contador atómico que reparte las bandas; el resultado no depende del número de hilos. Un handle no se usa desde dos hilos a la vez |
| `aicontroller-go` | Goroutines: una por puerto que acepta, y por conexión una que lee y otra que escribe; una por transferencia de modelo; la de mantenimiento (`revisar`, cada 100 ms); la que entrena; las de la conexión con el otro controller | `conexion.mu` (cola de escritura), `despacho.mu` (workers, colas y peticiones; con él tomado solo se encolan tramas), `trabajos.mu`, `par.mu`, `buzon.mu` (eventos hacia el entrenador), `Servidor.mu` (escuchas, conexiones y `MainServer` saludados) y el del almacén (lectores abiertos y borrados pendientes). Nunca se toma uno con otro tomado, salvo `conexion.mu` y `buzon.mu`, que van siempre al final |
| `aiworker-cpp` | Un hilo de enlace por controller (lee, se registra y reconecta), un hilo de latido por conexión, un hilo de cálculo que reparte cada tarea entre `hilos` hilos (`paraleloRango` crea `hilos − 1` y los une antes de volver) | `Sesion::escritura` (una trama entera por vez en el socket), `mCola_` (colas de `EMBED` y de gradientes), `mModelos_` (modelos cargados, inmutables y compartidos por `shared_ptr`), `mEspera_` (dormir entre reconexiones) y `mSesiones_`. `paraleloRango` no usa candados: cada rango escribe en su porción de la salida |
| `cliente-android` | La interfaz solo dibuja y lee copias del estado 4 veces por segundo y nunca toca la red; `vigia-sesion` (conecta, lee y es el único que escribe el modelo), `vigia-reloj` (2 hilos: `PING` y sondeo), `frames-0` y `frames-1` (descargas), `miniaturas`, `ampliado`, `registros` y `alta` | El monitor de `ModeloVigilante` protege todo el modelo; el de `CargadorFrames`, la caché y los pendientes; `candadoEscritura` de `Conexion` evita que dos tramas se mezclen |
| `cliente-web` | Uno: el bucle de eventos del navegador (`cliente-web/js/sesion.js`) | Ninguno |
| `camara-web-cpp` | Un hilo de captura y uno por cliente conectado | `Ultimo`: un `mutex` protege el último JPEG, su número y el estado; una variable de condición despierta a los clientes cuando llega un frame |
| `consola/`, `bench/` (herramientas) | Consola: `agente-conexion`, `agente-cmd`, `muestreador`, `consola-aceptar`, un lector por agente y el sondeo en paralelo. `bench/consenso`: un escritor y un lector por conexión del generador. `bench/camara-sim`: un hilo de aceptación y uno por cliente de cada cámara emulada | Consola: `candados[rol]` serializa las operaciones de un mismo rol y `LineaDeTiempo` es `synchronized`. `bench/consenso`: sin candados (un contador atómico reparte las transacciones y un semáforo limita las que están en vuelo). `bench/camara-sim`: ninguno |

- **Puertos y despliegue base.** Los puertos son los de `docs/arquitectura.md` §10 y de `config/cluster.properties`; el diseño base de máquinas es el de ese mismo apartado, y la
  última columna dice qué corrió cada PC en las mediciones del 17 de diciembre (`bench/resultados/2026-12-17-wifi/LEEME.md`). La red (router, IPs y reservas) está
  en la sección «Despliegue y operación».

| Servicio | Puerto |
| --- | --- |
| `MainServer`: clientes, consenso y archivos | 7001–7008, 7101–7108 y 7201–7208 (uno por id de instancia; con N = 4 se usan 7001–7004, 7101–7104 y 7201–7204) |
| `AIController` para `MainServer` | 7601 |
| `AIController` para workers | 7602 |
| `AIController` ↔ `AIController` | 7603 (si A y B comparten PC, B usa 7611–7613) |
| Pasarela web | 8080 |
| Agente de despliegue | 7900 |
| `camara-web-cpp` (cámara web de una laptop) | 8081 |
| Cámaras del profesor | por confirmar: la ruta HTTP y la resolución siguen en `docs/pendientes.md` |

| PC | Diseño base (`docs/arquitectura.md` §10) | Corrida del 17 de diciembre (WiFi) |
| --- | --- | --- |
| PC1 | Windows: `MainServer` 1, `AIWorker`, pasarela web | Fedora, 8 núcleos: `MainServer` 1, generador de carga de los bancos y simulador de cámaras (`camara-sim`) |
| PC2 | Linux: `MainServer` 2, `AIWorker`, `AIController` A | Fedora, 16 núcleos: `MainServer` 2, `AIController` A y `AIWorker` |
| PC3 | Linux: `MainServer` 3, `AIWorker` | CachyOS, 16 núcleos: `MainServer` 3, `AIController` B y `AIWorker` |
| PC4 | Linux: `MainServer` 4, `AIWorker`, `AIController` B | acecom, PC de reemplazo, Ubuntu 26.04, 8 núcleos: solo `MainServer` 4 |

El sistema arranca en el orden del enunciado: nodos de consenso (`MainServer`), `AIController`, `AIWorker`, módulos de cámaras y clientes.

# Cámaras y reconocimiento en el borde

Responsable: Aaron. Material: D-12, D-14, D-15, D-26, D-28, D-29, D-31; `mainserver-java/` (cámaras, reconocimiento, monitores); `bench/barrido` y `bench/camara-sim`.



- **Propiedad de cada cámara.** El dueño de la cámara c es la primera instancia viva en el orden c mod N, (c + 1) mod N, …, con N = 4
  instancias; «viva» se lee del log (`INSTANCE_DOWN` e `INSTANCE_UP`) y nunca de la vista local (D-12). Cada instancia recalcula qué cámaras le
  tocan cada 500 ms (`camaras.reasignar.ms`), y una instancia se declara caída tras 4 s sin latidos (`instancias.timeout.ms`, D-26).
  Medido a mano en `demo1` (VR, WiFi, cámaras web reales; ver «Despliegue y operación»): se mató con `kill -9` al líder, el nodo 1, dueño de la
  cámara 1; el nodo 2 fue líder en menos de 1,8 s, se propuso `INSTANCE_DOWN 1` y la cámara 1 volvió a procesar frames en el nodo 2 unos 3,5 s
  después de la caída. Esas cifras son las del `LEEME.md` de la corrida: el instante exacto de la caída no está en los CSV, que solo lo acotan
  (entre la última fila del nodo 1 y la primera fila de la cámara 1 en el nodo 2 hay 7,8 s, con filas cada 5 s). No se midió la reasignación con
  c grande (D-31), solo con 2 cámaras. Fuente: `bench/resultados/2026-12-17-wifi/LEEME.md` §4 y `demo1/metricas-1.csv`, `demo1/metricas-2.csv`.
- **Fallas de la cámara.** Tres casos (D-26), con los valores por omisión de `ParametrosCamaras`. (1) Excepciones (corte de la conexión, JPEG
  corrupto): se reconecta con una espera que se duplica de 0,5 s a 10 s, y tres fallos de conexión seguidos marcan la cámara `FUERA_DE_LINEA`.
  (2) Bloqueos sin excepción: tiempo límite en todos los sockets (3 s para conectar, 5 s para leer) y un hilo vigilante que reinicia al lector sin
  progreso en 20 s o un frame que lleva más de 10 s procesándose. (3) Caída del detector nativo: tumba el proceso y las demás instancias proponen
  `INSTANCE_DOWN` tras 4 s de silencio; si la biblioteca ni siquiera carga, la instancia se declara caída ella misma (motivo 2). Observado en
  `demo1` (`demo1/metricas-2.csv`): la cámara 2 apareció `CONECTANDO` en la primera fila, pasó a `FUERA_DE_LINEA` 10 s después y volvió sola a
  `EN_LINEA` 230 s más tarde, sin reiniciar el MainServer 2 (sus filas siguen sin cortes cada 5 s). El CSV solo registra el estado, no la causa de esos
  230 s.
- **Monitor de video (D-29).** Cada `MainServer` abre una ventana Swing con dos pestañas (D-36): «Log», con las entradas a medida que se aplican y el estado del nodo, y
  «Video», obligatoria, con los frames de cada cámara asignada a esa instancia, con las cajas y los nombres reconocidos. El monitor es local (no hay monitor remoto) y lee copias de lo
  ya procesado, por lo que no frena el pipeline; con `--sin-ventana` el del log se imprime en la consola.
  

## Escalabilidad en el número de cámaras c (D-31)

Método (D-31): cámaras emuladas con `bench/camara-sim`; c = 3, 6, 12, 24, 48 y luego se duplica hasta saturar; cada punto con el filtro
activo y sin él (D-15) y con 2 y 4 `AIWorker`. Punto de saturación: primer c en que los frames procesados por cámara caen por debajo del 90 % del muestreo
objetivo o la p99 supera 2 s.

**Qué se midió y en qué condiciones.** Medición del 17 dic de 2026, **solo en WiFi** (red de casa 192.168.1.0/24; falta la corrida en LAN por cable,
D-18 y D-20). Cuatro `MainServer` con VR en cuatro PC (tabla en «Despliegue y operación») y 2 `AIWorker` (PC2 y PC3, un `AIController` en cada una),
muestreo de 3 fps por cámara y umbral de similitud 0,40 (`config/demo/cluster-acecom.properties`, archivo retirado después del 17 dic: hoy es la línea comentada de `node.4` en `config/cluster.properties`). Dos salvedades de la corrida: (1) el nodo 4
corrió en `acecom`, una PC de reemplazo más lenta, porque la PC de Estalin no tenía SSH a tiempo; (2) **el simulador de cámaras corrió en la PC1,
que también aloja al `MainServer` 1, así que comparten CPU** (D-31 pide otra PC; `acecom` tenía el firewall cerrado salvo los puertos del
`MainServer`). Las cámaras son secuencias de 60 s grabadas a 5 fps con las cámaras web de tres integrantes, con su consentimiento (D-21), servidas
en bucle a 10 fps por `bench/camara-sim`; cada c las rota (`urls-12.txt` y `urls-24.txt`: URL `http://192.168.1.187:8101` a `:8124` `/video`). Cada
punto es de 15 s de calentamiento y 40 s de medición. Se hicieron dos barridos, uno con el filtro activo y otro sin él (`reconocimiento.sinFiltro=true`, D-15); el modo se fija al arrancar el
clúster (`bench/barrido`). El barrido sin filtro llegó hasta c = 24 y el de con filtro hasta c = 12.

Fuente de ambas tablas: `bench/resultados/2026-12-17-wifi/camaras/` (`resumen.csv`, `puntos.csv`, `con-filtro/` y `sin-filtro/` con los
`metricas-N.csv` y `latencias-N.csv` de cada instancia). Las cifras se recalcularon a mano desde esos CSV con la misma fórmula que `bench/barrido`
(`Resumen.java`): frames/s por cámara = incremento de `procesados` en la ventana ÷ 40 s, media entre las c cámaras y, entre paréntesis, la
cámara más lenta; p50 y p99 exactos de las latencias frame → commit cuya hora de commit cae en la ventana; detecciones/s = `DETECTION` que llegaron
por `EVENT` en la ventana ÷ 40 s (`puntos.csv`). **CPU y RAM** son los del proceso `MainServer` de cada instancia: carga de CPU del proceso Java
(`OperatingSystemMXBean.getProcessCpuLoad`, fracción de todos los núcleos de su PC; PC1 y PC4 tienen 8, PC2 y PC3 tienen 16), media de las
muestras de 5 s dentro de la ventana, y heap en uso (total menos libre) en MB, el máximo de esas muestras, que incluye basura aún no recolectada.

*Con el filtro temporal activo (D-15, uso normal), 2 `AIWorker`:*

| c | frames/s por cámara (la más lenta) | descartados por la cola | p50 frame → commit | p99 frame → commit | detecciones/s (en la ventana) | CPU %, instancias 1 / 2 / 3 / 4 | heap máx. MB, instancias 1 / 2 / 3 / 4 | saturado |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 3 | 3,00 (3,00) | 0 | n/d | n/d | 0,00 (0) | 4 / 1 / 3 / – | 207 / 127 / 13 / – | no por fps; p99 n/d |
| 6 | 3,00 (3,00) | 0 | n/d | n/d | 0,00 (0) | 8 / 3 / 3 / 5 | 216 / 106 / 19 / 93 | no por fps; p99 n/d |
| 12 | 3,00 (2,98) | 0 | n/d | n/d | 0,05 (2) | 12 / 4 / 10 / 16 | 211 / 126 / 57 / 140 | no por fps; p99 n/d |
| 24 | no corrido | no corrido | no corrido | no corrido | no corrido | no corrido | no corrido | no corrido |
| 48 | no corrido | no corrido | no corrido | no corrido | no corrido | no corrido | no corrido | no corrido |

Con filtro no hay latencias que resumir, y es por diseño: el filtro emite un evento por cámara y persona y calla 15 s mientras siga a la vista, así
que la ventana de 40 s tuvo 0, 0 y 2 `DETECTION` (a c = 12 las dos latencias son de 311 y 357 ms: dos muestras no dan p50 ni p99). Con el mismo c = 12 y sin
filtro hubo 1 428 `DETECTION` en la ventana (35,70/s). En toda la corrida con filtro, las 12 cámaras procesaron 3 606 frames, 3 588 con rostro, y
produjeron 15 eventos. Lo que sí vale de esa tabla son los frames/s: el pipeline sostuvo los 3 fps por cámara en los tres puntos. Las filas
`filtro-2w` de `resumen.csv` salieron con 0 cámaras con datos, 0,00 frames/s y «saturado: sí», y de ellas sale la última línea de `barrido resumir`
(«punto de saturación: filtro-2w c = 3»). Es un error del resumen, ya anotado en el `LEEME.md` de la corrida, y no un resultado: al recalcular con
`con-filtro/metricas-N.csv` la misma fórmula da lo que muestra la tabla.

*Sin filtro (modo de prueba de D-15: cada rostro de cada frame muestreado es una `DETECTION`), 2 `AIWorker`:*

| c | frames/s por cámara (la más lenta) | descartados por la cola | p50 frame → commit | p99 frame → commit | detecciones/s | CPU %, instancias 1 / 2 / 3 / 4 | heap máx. MB, instancias 1 / 2 / 3 / 4 | saturado |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 3 | 3,00 (3,00) | 0 | 236 ms | 726 ms | 8,93 | 4 / 2 / 4 / – | 218 / 120 / 63 / – | no |
| 6 | 3,00 (3,00) | 0 | 226 ms | 369 ms | 17,87 | 8 / 3 / 4 / 6 | 223 / 126 / 57 / 92 | no |
| 12 | 3,00 (3,00) | 0 | 244 ms | 397 ms | 35,70 | 13 / 5 / 10 / 17 | 176 / 129 / 59 / 89 | no |
| 24 | 2,93 (2,63) | 90 | 587 ms | 2 359 ms | 70,45 | 34 / 11 / 21 / 39 | 221 / 123 / 56 / 90 | sí: p99 > 2 s |
| 48 | no corrido | no corrido | no corrido | no corrido | no corrido | no corrido | no corrido | no corrido |

Muestras de latencia por punto: 357, 715, 1 428 y 2 809. Los p50 y p99 recalculados de `sin-filtro/latencias-N.csv` coinciden con `resumen.csv` en los cuatro puntos.

- **Punto de saturación: c = 24 sin filtro.** Lo marca la p99 (2 359 ms, más de 2 s). En media los frames por cámara no bajan del 90 % del objetivo (2,93, el
  97,5 % de 3 fps), aunque la cámara más lenta quedó en 2,63 (87,5 %) y la cola descartó 90 frames en la ventana. Hasta c = 12 no hay descartes, se
  sostienen los 3,00 frames/s y la p99 no pasa de 0,73 s. Las detecciones crecen en proporción a c (2,98 por cámara y segundo hasta c = 12, 2,94 en
  c = 24): 70,45 `DETECTION`/s es una carga de decenas por segundo, muy por debajo de los miles de commits por segundo que sostuvo el banco de consenso
  (sección «Banco de pruebas de consenso (D-20)»), pero esta medición no separa cuánto de la latencia es del consenso y cuánto del reconocimiento.
- **Dónde se satura.** En la ventana de c = 24, 89 de los 90 descartes ocurrieron en la instancia 1 (la 4 tuvo uno; la 2 y la 3, ninguno), que también tiene la
  latencia más alta. p50 / p99 por instancia en esa ventana: 1: 1 283 / 2 817 ms; 2: 359 / 835 ms; 3: 698 / 1 960 ms; 4: 520 / 1 087 ms (recalculado de
  `sin-filtro/latencias-N.csv`). La instancia 1 comparte PC con el simulador, que sirve 24 cámaras a 10 fps; la instancia 3 quedó a 40 ms de los 2 s. Con estos
  datos no se puede separar cuánto del límite es del `MainServer` y cuánto del simulador: c = 24 es el límite **de esta configuración**, no una cota
  medida del diseño.
- **Dos detalles.** A c = 3 la p99 (726 ms) es mayor que a c = 6 y 12 (369 y 397 ms): sus cinco latencias más altas (726 a 969 ms) caen dentro de los primeros
  7 s de la ventana, con 357 muestras; no se investigó la causa. A c = 3 la instancia 4 no tiene cámaras (reparto por c mod 4): no escribe filas y aparece como «–».
- **CPU y RAM.** El `LEEME.md` de la corrida anota el CPU y la RAM de las instancias remotas como n/d. Para este barrido eso no es exacto: las cuatro instancias
  escribieron `cpuProceso` y `heapMB` en su `metricas-N.csv` (`CamarasNodo.escribirMetricas`), y por eso están medidos el CPU y el heap del proceso `MainServer`
  de las cuatro PC. Lo que sigue sin medirse (n/d) es el CPU y la RAM de los `AIWorker`, de los `AIController`, del simulador de cámaras y de la PC completa;
  D-31 los pedía por worker.
- **Lo que no se corrió.** c = 48 (estaba en la lista de D-31, pero el sistema ya se había saturado en c = 24), c = 24 con filtro, el barrido con 4 `AIWorker`
  (solo se midió con 2; D-31 pide ambos) y la falla a escala de D-31 (matar una instancia con el c más alto sin saturar, c = 12, y medir cuándo sus cámaras
  vuelven a procesar). La única medida de reasignación de cámaras es la prueba manual de `demo1` con 2 cámaras (ver «Despliegue y operación»).



# Detector de rostros

Responsable: Amir. Material: `detector-rust/ALGORITMO.md`, `docs/interfaces.md` §6, D-7, D-33, D-35.

- **Algoritmo.** Totalmente convolucional (D-7): la capa densa que sigue al `FLATTEN` se reescribe como una convolución, de modo que una pasada de la red sobre la imagen reducida puntúa todas las ventanas de 24×24 (`ALGORITMO.md` §1). Se arma una pirámide con caras desde `caraMínPx` = 40 px y ×1,25 por escala, lo que da 12 escalas en un frame de 640×480 (cálculo de §2), con reducción bilineal sin filtro antialias (§3). La puntuación de una celda es la probabilidad (softmax) de la clase "cara"; es candidata si alcanza la puntuación mínima, el paso total es de 4 px y la caja es la ventana detectada (§4). La supresión de no máximos es voraz sobre las candidatas de todas las escalas juntas, por puntuación descendente, y elimina las de IoU > 0,3 (§5). De cada caja final sale un recorte cuadrado de 1,2 veces su lado, con los bordes replicados, reducido a 64×64 en gris: es lo que recibe la red de embeddings (§6). Hilos: cada llamada reparte las bandas de todas las escalas entre el hilo que llama y hasta `min(4, núcleos) − 1` auxiliares creados con `std::thread::scope` (la variable `DETECTOR_HILOS` cambia el tope); no hay candados porque los hilos solo comparten datos de lectura, y el resultado no depende del número de hilos (§11, `src/detector.rs`). Sin dependencias: solo la biblioteca estándar de Rust (`Cargo.toml`).
- **Interfaz C y JNI, y verificación.** Interfaz C (`include/detector.h`, `docs/interfaces.md` §6): `det_crear(pesos, n)` devuelve un handle o `NULL`, `det_detectar(…)` devuelve el número de cajas o un código negativo (`-1` argumentos, `-2` handle, `-3` error interno; ningún pánico cruza la frontera) y `det_destruir` lo libera. Java la llama por JNI con `mainserver.detector.DetectorNativo`; dos hilos no usan el mismo handle a la vez, cada cámara crea el suyo. Verificación con `detector-rust/compilar.sh test`, corrida el 17 dic de 2026 en Linux (17,7 s en total): 29 pruebas de Rust (`api` 9, `equivalencia` 4, `formato` 7, `imagen_nms` 9), todas bien; 7 casos golden generados por la referencia Java (`referencia/`), con diferencia máxima de 0 px en las cajas, 2,4·10⁻⁷ en la puntuación y 0 en los píxeles del recorte (tolerancias del contrato: ±1 px, 1·10⁻⁴ y ±1); la prueba de la API C (`pruebas/c/prueba_api.c`, compilada con `-Werror`), bien; y `PruebaJni` bajo `-Xcheck:jni`, con los 7 casos golden pasando por JNI, bien. Los casos golden usan modelos pequeños, no los pesos del modelo oficial.
- **Datos y entrenamiento (D-33).** Se entrena con WIDER FACE (train; solo investigación, no se redistribuye) y con el mismo preprocesado que tendrá al detectar: el gris con la luma de `MainServer`, `(77·R + 150·G + 29·B + 128) >> 8`, y el recorte y la reducción bilineal de `ALGORITMO.md` §3 y §6 (§10). `entrenamiento/compilar.sh preparar` parte las imágenes 90 % / 10 % (entrenamiento y validación) con semilla 42 y escribe `det-entrenamiento.cubs` y `det-validacion.cubs`: los positivos son caras de al menos 24 px de alto sin desenfoque fuerte, oclusión fuerte ni marca de inválida, en recorte cuadrado de 1,2 veces la caja reducido a 24×24 (hasta 30 000), y los negativos son ventanas al azar de las mismas imágenes con IoU < 0,3 con toda cara, 3 por positivo. `entrenamiento/ronda-completa.sh` corre la ronda 1 (30 épocas, semilla 1, SGD con momento 0,9, decaimiento 5·10⁻⁴, lote 128, 8 hilos), la minería de falsos positivos (el detector de la ronda 1 recorre las imágenes de entrenamiento y sus falsos positivos pasan a ser negativos, hasta 12 por imagen y 40 000 en total), la ronda 2 (30 épocas, 4 negativos por positivo) y la evaluación de ambas rondas. Se reproduce con `./compilar.sh preparar …` y luego `./ronda-completa.sh <carpeta de datos externa> <carpeta de salida>`. Los fondos de nuestras cámaras que prevé D-33 no se usaron: el script solo usa imágenes de WIDER FACE.
- **Calidad de detección.** Tal como lo dejan los documentos, el modelo del detector es el entrenado el 13 dic de 2026, SHA-256 `44c80e6af1f08ad9481707dda601fd891e7115a64dda5083e7a2366070799cca` (165 592 B, 41 346 parámetros, arquitectura `c16k3,p2,c32k4,p2,f,l64,l2`): es el único con archivo de pesos en el repositorio (`mainserver-java/modelos/`) y con el que se midió D-35. La puntuación mínima de operación es de 0,85 a 0,9, acordada por el equipo (D-35, `docs/arquitectura.md` §11); el valor por omisión de `detector.umbral` en el código y en `config/cluster.properties` es 0,86. Un "modelo del 8 dic" que citaban versiones anteriores no tiene archivo ni respaldo (`ALGORITMO.md` §9) y no se usa. Las cifras de la tabla están en `mainserver-java/modelos/LEEME.md`, `ALGORITMO.md` §9 y D-35; el repositorio no guarda el registro de la evaluación, que sale de `entrenamiento/compilar.sh evaluar`, por lo que no se pudieron recalcular desde un archivo de corrida.

Evaluación en 500 imágenes de validación de WIDER FACE escaladas a 640×480, con 1 a 5 caras cada una; un acierto es una caja con IoU ≥ 0,5. Las puntuaciones medidas son 0,80, 0,877, 0,90 y 0,95; la de 0,86 (el valor por omisión) no tiene cifra en el repositorio y no se interpola.

| Modelo | Cómo se entrenó | Con qué se evaluó | Puntuación mínima | Caras halladas | Falsos positivos por imagen |
| --- | --- | --- | --- | --- | --- |
| `44c80e6a…` (13 dic) | WIDER FACE train, semilla 42; dos rondas de 30 épocas con una minería de falsos positivos (`ronda-completa.sh`) | 500 imágenes de validación de WIDER FACE, 640×480, 1 a 5 caras | 0,80 | 73,1 % | 0,41 |
| `44c80e6a…` | ídem | ídem | 0,877 | 69,2 % | 0,20 |
| `44c80e6a…` | ídem | ídem | 0,90 | 67,6 % | 0,16 |
| `44c80e6a…` | ídem | ídem | 0,95 | 62,4 % | 0,08 |

La precisión (cajas correctas entre cajas dadas) es de 73,6 % con 0,80, 86,6 % con 0,90 y 92,8 % con 0,95 (`LEEME.md`). Para 0,86, el valor que usa `config/cluster.properties`, no hay medición propia: la tabla trae 0,80, 0,90 y 0,95.

- **Coste por frame.** El repositorio trae el medidor (`./compilar.sh medir [ancho alto repeticiones]`, `examples/medir.rs`; con `DETECTOR_HILOS` se cambian los hilos), que usa la arquitectura de `ALGORITMO.md` §9 con pesos aleatorios porque el coste depende de la arquitectura y no de los pesos. No hay en el repositorio ninguna corrida en las PCs de la demo, así que no se da ninguna cifra de milisegundos. 
- **Con nuestras cámaras.** No medido: todas las cifras de arriba son de WIDER FACE, no de las cámaras ni del fondo de la demo (D-35: "falta corroborarla con video real"). 
- **Windows.** No probado: `compilar.bat` existe (`cargo build --release --offline` y las pruebas de Rust y de JNI), pero el detector no se ha compilado como `detector.dll` ni se han corrido sus pruebas en Windows. 

# Cliente Android y cliente web

## Android (vigilante, registros y alta)

Responsable: Amir. Material: D-30; `cliente-android/` (`./build.sh test`, `./build.sh integracion`).

- **Qué hace.** Son dos capas, solo con el JDK y el SDK de Android (sin AndroidX): `nucleo`, Java puro (tramas, sesión del vigilante, modelo de la tabla, clientes de registros y de alta), que se prueba en una JVM corriente, y `app`, las pantallas; el APK pide solo el permiso `INTERNET`. Cubre los tres criterios de D-30. (1) Tabla en vivo (`PantallaVigilante`): una fila por detección confirmada, con miniatura del rostro, nombre o "desconocido", cámara, fecha y hora. (2) Al tocar una fila se abre el frame ampliado con la caja del rostro marcada, con zoom (`PantallaDetalle`, `VistaFrame`). (3) El cambio de instancia, de la sección siguiente. Además, registros manuales (`PantallaRegistros`, `ClienteRegistros`): `MANUAL_ENTRY` uno por uno o en lote; y alta (`PantallaAlta`, `ClienteAlta`): nombre y de 3 a 10 fotos tomadas con la cámara del celular por el intent del sistema (`MediaStore.ACTION_IMAGE_CAPTURE`, sin permiso `CAMERA`), con una cámara del sistema (`GET /shot.jpg` escrito a mano sobre un socket, D-28) o de archivos; la app endereza la foto según EXIF, la reduce a 640 px y la comprime hasta 262 144 B, y envía `FILE_PUT` y `ENROLL`. Ninguna de estas pantallas se ha visto funcionando en un celular ni en un emulador (ver "En un celular real"). 
- **Cambio de instancia sin perder filas.** Un hilo de sesión (`vigia-sesion`) conecta, lee y es el único que escribe en el modelo de la tabla; dos hilos de reloj (`vigia-reloj`) envían `PING` cada 2 s (`plazos.latido`) y, si no llegan eventos en 5 s (`plazos.sondeo`), preguntan a otra instancia hasta qué índice confirmó. Cambia de instancia cuando cae la conexión, cuando no llega nada en 6 s (`plazos.silencio`) aunque el socket siga abierto, cuando faltan índices, o cuando la instancia contesta pero no entrega entradas que otra ya había confirmado. Al reconectar repite `SUBSCRIBE` desde el último índice aplicado y el modelo aplica las entradas en orden y sin huecos, así que no pierde ni repite filas (`SesionVigilante`, `ModeloVigilante`, `Plazos`). Medido con `./build.sh integracion` el 17 dic de 2026, con 4 procesos de MainServer en `127.0.0.1` por algoritmo (VR, Tendermint, Narwhal y HotStuff): al matar la instancia conectada durante una ráfaga de 3 000 registros, el cliente sigue en otra y la tabla queda con 3 056 a 3 060 índices seguidos, sin pérdida ni repetición; con una instancia congelada (`SIGSTOP`, el socket no se cierra) sigue con otra a los 1,77 a 2,01 s, pero con los plazos acortados para la prueba (latido 0,5 s, silencio 2 s y sondeo 1,5 s; los de la app son 2, 6 y 5 s, que no se midieron); con el líder muerto, 40 registros se confirman en 63 a 612 ms, y en Tendermint, Narwhal y HotStuff sin `REDIRECT`. Es loopback en una sola PC: no hay medición en la LAN ni en el WiFi.
- **Pruebas.** Núcleo, `./build.sh test`: 50 casos, todos bien (17 dic de 2026, Linux); incluyen los ejemplos en hexadecimal de `interfaces.md` §2.7 y corren contra un servidor de desarrollo en memoria, no contra el real. Contra MainServer real, `./build.sh integracion` (unos 4 min): 15 de 15 casos con cada uno de los cuatro algoritmos, VR, Tendermint, Narwhal y HotStuff, más 1 caso contra el servidor de desarrollo, 61 casos en total, 0 fallidos (17 dic de 2026). Los casos incluyen el registro, el catálogo, el historial y la suscripción; el cambio de instancia (matar, congelar, matar al líder, sin quórum); alta y baja de cámaras; `FILE_PUT` y `FILE_GET` en las 4 instancias; una brecha de más de 10 000 entradas, que se contesta con `ERROR 13` y se recupera por `HISTORY_REQ`; y los errores del alta (`ERROR 99` sin modelo de detector activo, `31` con 2 fotos y `22` con una foto que nadie subió), que llegan al usuario con una explicación. Todo con entradas `DETECTION` sintéticas: no hay prueba con detecciones reales.
- **En un celular real.** Limitación: la app nunca se ejecutó en un celular. Falta ver la tabla, el detalle y el alta de punta a punta con detecciones reales, lo que además exige `libdetector`, un modelo de detector activo y uno de embeddings. 
- **Dónde está el APK.** `./build.sh apk` lo deja en `cliente-android/app/build/outputs/apk/debug/app-debug.apk`, una carpeta `build/` que el zip excluye. El que hay hoy en disco pesa 110 091 B y es del 8 dic, anterior a los cambios del alta con cámara del sistema y 10 fotos. 

## Cliente web (vigilante por la pasarela)

Responsable: Jarem. Material: D-30; `cliente-web/`.

- **Qué hace y cómo se conecta.** JavaScript del navegador, sin bibliotecas, sin npm, sin paso de compilación y sin WebSocket (`cliente-web/LEEME.md`). Habla el protocolo binario de `docs/interfaces.md` §2 a través de la pasarela web de `mainserver-java` (`mainserver.pasarela.Main`), que está escrita a mano sobre `java.net.ServerSocket` y `Socket`: sirve la carpeta del cliente como archivos estáticos y hace de túnel hacia los puertos de clientes y de archivos de los nodos, con SSE de bajada y POST de subida (`/api/config`, `/api/conectar`, `/api/tunel/<id>`). Muestra la misma tabla en vivo que Android (D-30): una fila por rostro, con la miniatura recortada en el navegador, el nombre o "desconocido", la cámara, la fecha y la hora; al hacer clic en una fila se abre el frame ampliado con la caja marcada; y si la instancia deja de responder sigue con otra sin perder ni repetir filas (`js/sesion.js`; deduplicación por índice y detección de brechas en `js/modelo.js`). Los frames del almacén se verifican con un SHA-256 escrito a mano (`js/sha256.js`). Trae además un panel de administración (`CAMERA_ADD`, `CAMERA_REMOVE` y `MODEL_ACTIVATE`) y una lista aparte de registros manuales. 
- **Pruebas.** `cd cliente-web && node --test`: 91 pruebas, 91 bien, 0 fallidas (17 dic de 2026, Linux, Node v26.15.0; el LEEME pide Node 22 o más nuevo). Cubren la codificación y decodificación con los ejemplos hexadecimales de `interfaces.md` §2.7 y las entradas del kit de `maquina-estados.md` §7, el modelo de la tabla, el recorte de la miniatura, el SHA-256, el cliente del túnel con un `fetch` falso y la sesión con un clúster falso en memoria (failover, brecha, `ERROR 13`, instancia congelada o atrasada). `node pruebas/integracion.mjs` contra clústeres reales de cuatro nodos y la pasarela pasó con VR, Tendermint, Narwhal y HotStuff (17 dic de 2026, Linux).

# Consenso

Responsable: Jarem. Material: `docs/arquitectura.md` §3 a §5, `docs/maquina-estados.md`, `docs/narwhal.md`, `docs/hotstuff.md`, D-3, D-5, D-12, D-22; `mainserver-java/` (motores).

Los cuatro algoritmos (VR, Tendermint, Narwhal con el orden de Bullshark, HotStuff) están detrás de la misma interfaz `ConsensusEngine`. Raft se retiró (D-5).

`ConsensusEngine` (`mainserver-java/src/main/java/mainserver/consensus/ConsensusEngine.java`) es lo único que el núcleo del nodo conoce de un algoritmo; se elige al
arrancar con `--algorithm`. Su contrato dice que las entradas son bytes opacos; que `onCommit(i, entrada)` se llama en orden de índice, sin huecos y desde un solo
hilo; que tras un reinicio el motor reentrega lo confirmado desde el índice 1 (WAL, D-34); y que los hilos de red solo encolan mientras un solo hilo escribe el WAL.
El ciclo de vida es `start` (relee el WAL y reentrega, sin plazos), `activate` (arrancan los plazos), `propose`, `state` y `onPeerFrame`. Como la máquina de estados es
determinista (misma lista de entradas en el mismo orden da el mismo estado, `docs/maquina-estados.md`) y el motor solo decide ese orden, el log se aplica igual con
cualquier algoritmo: lo que cambia entre ellos es cómo se llega al orden y cuánto cuesta, no lo que significa el log. Por eso lo único que se consensúa es el orden
de las entradas (D-3); los frames, el trabajo de las redes y los pesos de los modelos no pasan por el consenso.

## VR

VR (*Viewstamped Replication*, Liskov y Cowling, 2012) es el motor de Dog Messenger reutilizado (D-25), con `REENVIO` añadido. Cada vista tiene un primario fijo,
`primary(v) = ids[v mod n]`, y el quórum es de 3 de 4. El primario escribe la entrada en su WAL (`fsync`) y manda a los respaldos un `PREPARE` con un lote de entradas; cada
respaldo hace su propio `fsync` y contesta `PREPARE_OK` («tengo todo hasta `op`»). Con el primario y 2 acuses la entrada se confirma y se contesta `SUBMIT_OK`. Un `COMMIT`
cada 100 ms (`vr.heartbeat`) mantiene informados a los respaldos y hace de latido. Un lote cuesta 6 tramas con n = 4 (3 `PREPARE` y 3 `PREPARE_OK`), sean cuantas sean las
entradas que lleva (`docs/narwhal.md` §14). Si el primario calla 1 500 ms (`vr.viewchange.timeout`, fijo y sin aleatoriedad) los nodos pasan a la vista siguiente
(`START_VIEW_CHANGE`, `DO_VIEW_CHANGE`, `START_VIEW`), cuyo primario es `ids[(v + 1) mod n]`, y este recoge el mejor log con `GET_STATE`. Tolera la caída de un nodo de 4, reinicios
desde el WAL y tramas perdidas; no tolera nodos bizantinos. `REENVIO` permite que un respaldo entregue al primario las entradas que él mismo propone (`DETECTION`, `INSTANCE_DOWN`).
Fuentes: `mainserver-java/.../vr/VrEngine.java` (valores por omisión comprobados en el código) y los diagramas de abajo.

![Protocolo VR](/docs/diagramas/protocolo-vr.svg)

![VR con una falla](/docs/diagramas/protocolo-vr-falla.svg)

## Tendermint

Tendermint (Buchman, Kwon y Milosevic, 2018, algoritmo 1) es también un motor de Dog Messenger reutilizado (D-25). No tiene líder fijo: el proponente rota con
`proposer(h, r) = ids[(h + r) mod n]`, donde `h` es la altura y `r` la ronda. Cada altura decide un bloque en tres pasos: la propuesta (`PROPOSAL`, 3 tramas) y dos
votaciones de todos con todos, `PREVOTE` y `PRECOMMIT` (12 tramas cada una). Con 3 `PRECOMMIT` iguales (quórum q = 3 de 4) el bloque se agrega al log y se aplica: son 27 tramas
por bloque con n = 4, más 3 tramas `TX` por entrada, porque cualquier nodo acepta un `SUBMIT` y lo reparte a los demás (no hay `REDIRECT`). Si el proponente calla 1 000 ms
(más 500 ms por cada ronda, `tendermint.timeout.propose` y su `.delta`) se vota `nil` y se pasa a la ronda siguiente con otro proponente; cada vez que le toca proponer al
nodo caído (una de cada cuatro alturas) se pierde al menos un plazo de propuesta. Los votos y los bloqueos llegan al WAL antes de enviarse. El diseño es el de un protocolo
bizantino, pero aquí los mensajes no llevan firmas (D-22): un nodo que mintiera no podría partir el log, porque dos quórums de 3 de 4 comparten al menos un nodo honesto
(seguridad), pero no se garantiza la vivacidad frente a votos selectivos, y en el repositorio no hay prueba con un nodo bizantino. Fuentes: `mainserver-java/.../tendermint/TendermintEngine.java`
(valores por omisión y fórmula del proponente comprobados en el código) y los diagramas de abajo.

![Protocolo Tendermint](/docs/diagramas/protocolo-tendermint.svg)

![Tendermint con una falla](/docs/diagramas/protocolo-tendermint-falla.svg)

## Narwhal

Narwhal (Danezis et al., 2022) con la regla de orden de Bullshark (Spiegelman et al., 2022) se escribió para este proyecto (`docs/narwhal.md`, borrador del responsable). Separa
dos trabajos: *difundir* y *ordenar*. Para difundir, en cada ronda cada nodo publica un vértice con sus entradas y referencias a al menos q = 3 vértices de la ronda anterior:
12 tramas `VERTEX` por ronda con n = 4, sin acuses. Para ordenar, una regla local sobre el grafo (el DAG) que no manda ningún mensaje más. Cada ronda par a partir de la 2 tiene un
*ancla*, el vértice de un autor que rota (`ids[(c/2 − 1) mod n]`); cuando f + 1 = 2 vértices de la ronda siguiente la referencian queda confirmada y su historia causal pasa al
log en orden (ronda, autor). Sin entradas por ordenar no hay rondas. No hay moneda aleatoria, ni firmas, ni certificados (D-5, D-22): el WAL de cada receptor y el pedido
`FETCH` mantienen disponibles los vértices. Si el autor del ancla está caído, los otros tres esperan `narwhal.anchor.timeout` (1 000 ms) y siguen sin ella; el ancla siguiente ordena
su historia y, tras `narwhal.suspect.rounds` (4) rondas sin vértices suyos, ya no se le espera (`docs/narwhal.md` §11). Tolera la caída de 1 nodo de 4 con reinicio desde el WAL; no tolera
nodos bizantinos.

![Protocolo Narwhal](/docs/diagramas/protocolo-narwhal.svg)

![Narwhal con una falla](/docs/diagramas/protocolo-narwhal-falla.svg)

## HotStuff

HotStuff (Yin, Malkhi, Reiter, Gueta y Abraham, 2019, algoritmo 2) se escribió también para este proyecto (`docs/hotstuff.md`, borrador del responsable) y es el HotStuff
*básico*, no el encadenado: un bloque con un lote de entradas por vista y tres fases de voto (*prepare*, *pre-commit* y *commit*). Un certificado de quórum (QC) es la lista de
los q = 3 nodos que votaron una fase. El líder rota con cada decisión y con cada plazo vencido: `líder(v) = ids[v mod n]`. Una réplica solo vota un bloque si extiende su bloqueo
o si su QC es más nuevo (`safeNode`), y los QC llegan al WAL antes del voto. Si el líder calla 1 000 ms (`hotstuff.timeout.view`, más 500 ms por cada plazo vencido seguido) todos pasan a
la vista v + 1 y mandan `NEW_VIEW` con su `prepareQC` más alto, y el líder nuevo lo extiende. Con n = 4 son 24 tramas por bloque y 4 viajes de ida y vuelta (Tendermint: 2), más 3 `TX` por
entrada (`docs/hotstuff.md` §12). Sin firmas un QC no se puede verificar, así que solo se garantiza con caídas de nodos (1 de 4), no con nodos bizantinos (D-22).

![Protocolo HotStuff](/docs/diagramas/protocolo-hotstuff.svg)

![HotStuff con una falla](/docs/diagramas/protocolo-hotstuff-falla.svg)

## Comparación

| | VR | Tendermint | Narwhal | HotStuff |
| ------------------------- | ------------ | ---------------- | ------------ | ------------ |
| Origen del motor | Dog Messenger, con `REENVIO` | Dog Messenger | nuevo, para este proyecto | nuevo, para este proyecto |
| Líneas de código del motor | 613 (1,00×) | 649 (1,06×) | 767 (1,25×) | 888 (1,45×) |
| Mensajes por commit con n = 4 (medidos, carga de 1 000 000, WiFi) | 0,26 | 3,12 | 0,10 | 3,09 |
| Fallas que tolera | 1 caída de 4; no bizantinas | diseñado para bizantinas pero sin firmas (D-22): seguridad ante un nodo que miente, vivacidad no garantizada; no probado | 1 caída de 4 | 1 caída de 4 |
| Tiempo de recuperación tras matar al líder (silencio máximo entre dos commits, ms) | 1 613 | 1 755 | 1 150 | 3 757 |

Fuentes: líneas de código, `bench/resultados/2026-12-17-wifi/consenso/lineas-codigo.csv`; recalculadas el 17 dic con `java -cp bench/consenso/build consenso.LineasCodigo --fuente
mainserver-java/src/main/java/mainserver` (da lo mismo: 613, 649, 767 y 888; las líneas totales de esos archivos, con blancos y comentarios, son 722, 759, 978 y 1 068). La cuenta incluye el paquete del motor y su archivo de tipos de trama (VR 2 archivos,
Tendermint 2, Narwhal 4, HotStuff 5), sin blancos ni comentarios, y no incluye el núcleo común (nodo, WAL, máquina de estados, red) ni las pruebas. Mensajes por commit y silencio:
`.../consenso/resultados.csv`, medidos el 17 dic en WiFi (ver «Banco de pruebas de consenso (D-20)», donde están las condiciones y las salvedades). Los mensajes por commit son tramas
entre nodos enviadas por todas las instancias, con latidos incluidos, y las unidades no son equivalentes: VR y Narwhal agrupan muchas entradas por mensaje. El silencio es el de la
corrida de 200 000 con el líder muerto a los 5 s; el repositorio no guarda cuál nodo se mató en cada algoritmo, y los 1 150 ms de Narwhal no se distinguen de los 1 126 ms de silencio máximo
que se vieron sin ninguna falla en su corrida de 1 000 000. Como VR y Tendermint son código de clase y Narwhal y HotStuff se escribieron para este proyecto, la razón de líneas mezcla complejidad del
algoritmo con reutilización de código ya depurado.

## Máquina de estados y verificación

La máquina de estados (`docs/maquina-estados.md`, congelada en v1) es determinista. Toda entrada es un sobre `tipoEntrada | origen | seq | cuerpo`; `origen + seq` es la clave de
idempotencia (una repetición responde `DUPLICADO` y no cambia nada) y una entrada con resultado distinto de 0 no tiene efecto sobre el estado. Dos hashes resumen lo que se aplicó.
`hashHistorial` es la cadena `h_i = SHA-256(h_(i-1) ‖ u64 i ‖ bytes de la entrada i)` sobre todas las entradas, también las rechazadas; es el que devuelve `STATE_RESP` y el que compara el
verificador del banco de pruebas: mismo índice y mismo hash significa la misma historia. `hashEstado` es el SHA-256 de la forma canónica del estado (personas y galería, cámaras, instancias
vivas, versiones de detector y embeddings, trabajos, número de detecciones e idempotencia, §4 del documento) y sirve para comparar el estado y no solo la historia.

La verificación tiene cuatro capas:

1. **Bytes.** Los ejemplos en hexadecimal de los documentos (tramas, registros del WAL, bloques, vértices, certificados, mensajes de cliente) están copiados a las pruebas del núcleo
   y de cada motor, porque las pruebas no pueden leer `docs/`.
2. **Máquina de estados.** El kit de 26 entradas de `maquina-estados.md` §7: el resultado de cada una, el `hashHistorial` final (`e5dd8bbb…`), el estado final (persona 1 «Ana»,
   detector versión 1, embeddings versión 2, trabajo 14, 3 detecciones) y que dos máquinas alimentadas con lo mismo coinciden.
3. **Motor.** Narwhal, 14 pruebas: la secuencia no depende del orden de llegada (200 órdenes topológicos al azar), el ancla con f + 1 votos se confirma, un ancla omitida se ordena con la
   siguiente o nunca, 4 motores en memoria ordenan igual, reinicio desde el WAL y el autor del ancla caído que se reincorpora. HotStuff, 7: un nodo bloqueado rechaza una propuesta en
   conflicto salvo que el QC sea más nuevo, una propuesta que extiende el bloqueo se vota, el cambio de vista extiende el `highQC` y el reinicio conserva el bloqueo. VR (2) y Tendermint (3)
   solo tienen aquí vectores de tramas y de WAL, porque son motores de Dog Messenger (D-25) y sus pruebas de comportamiento están en ese proyecto, no en este repositorio.
4. **Procesos.** `ClusterSmoke` lanza 4 procesos `MainServer` en 127.0.0.1: los 4 pasan a activos, 5 entradas se confirman y llegan como `EVENT` a un cliente conectado a otro nodo,
   se confirma una `CAMERA_ADD`, se sube un blob de 204 800 B por un nodo y se lee por otro, se mata al nodo con `rol 2`, siguen confirmándose entradas, se relanza y los 4 terminan con el
   mismo `hashHistorial` de `STATE_REQ`.

Resultados, corridos el 17 dic en una PC (Linux, 127.0.0.1), sobre el código del commit `64001a1` y sin archivo de corrida guardado en el repositorio (se reproducen con los comandos): las
pruebas comunes `mainserver.AllTests`, 9 de 9; `mainserver.nodo.NodoTests`, 38 de 38 (10 del núcleo y del kit, 2 de VR, 3 de Tendermint, 14 de Narwhal, 7 de HotStuff y 2 del puerto de
archivos); `mainserver.nodo.ClusterSmoke`, `OK` con `vr`, con `tendermint`, con `narwhal` y con `hotstuff` (a los 14 índices confirmados, los 4 nodos con el mismo hash). Comandos, desde
`mainserver-java`: `./build.sh test` (todas las suites) o `./build.sh run mainserver.nodo.NodoTests` y `./build.sh run mainserver.nodo.ClusterSmoke <algoritmo>`. No hay corridas en Windows registradas. El
`hashEstado` final del kit (`7f63cecf4532b64f…`) lo calculó la propia implementación de referencia (`mainserver-java`, 7 dic) y las pruebas comprueban que la implementación lo reproduce; eso
no es una verificación independiente.

[[RELLENAR · Jarem · recálculo independiente de hashEstado, que maquina-estados.md §7 pide al revisor; si no se hizo, decirlo]]

## Banco de pruebas de consenso (D-20)

Método (D-20): una `DETECTION` sintética de tamaño fijo, propuesta, confirmada y aplicada, sin pasar por la IA; cargas de 1 000, 10 000, 100 000 y 1 000 000; lo
que pase de 10 minutos se corta y se reporta el throughput parcial y la proyección, marcada como estimada. Escenarios: LAN por cable sin cámaras, WiFi, con cámaras
activas y con cámaras activas sin filtro (D-15).

**Qué se midió y en qué condiciones.** El equipo midió el 17 dic 2026 (12:31 a 13:02) con `bench/consenso`, y las tablas de abajo salen de su CSV, `bench/resultados/2026-12-17-wifi/consenso/resultados.csv`
(23 corridas, una por celda más las de prueba y las de falla), recalculadas de las filas crudas (el `throughput_cps` coincide con `confirmadas ÷ segundos` en todas, con diferencias de menos de 0,4 % por el redondeo de los segundos
en las corridas cortas). **Solo WiFi** (router de casa, 192.168.1.0/24; `red = wifi` en todas las filas): las redes no se mezclan (D-18). Cuatro `MainServer` en cuatro PCs, con los valores de
omisión de los motores (`config/demo/cluster-acecom.properties` no los cambia): nodo 1 en PC1 (Fedora, 8 núcleos), nodo 2 en PC2 (Fedora, 16), nodo 3 en PC3 (CachyOS, 16) y nodo 4 en **acecom**
(Ubuntu 26.04, 8 núcleos), una PC de reemplazo y más lenta, porque la PC de Windows prevista no tenía SSH a tiempo. **El generador de carga corrió en la PC1**, la misma del nodo 1, y comparten CPU.
La transacción es una `DETECTION` sintética de 108 B, con 8 conexiones × ventana de 64 solicitudes en vuelo (512 a la vez) y 200 transacciones de calentamiento sin medir (`LEEME.md` de la corrida). Cada celda es una sola
corrida: no hay repeticiones ni dispersión. Ninguna llegó al corte de 10 minutos (la más larga, HotStuff con 1 000 000, duró 332 s), así que **no hay throughput parcial ni proyecciones: todo es medido.**
Las 16 corridas normales y las 3 de prueba de VR terminaron con `verificador OK`, es decir, el mismo `hashHistorial` en los 4 nodos.

Throughput (commits por segundo, `throughput_cps`, redondeado):

| Carga | VR | Tendermint | Narwhal | HotStuff |
| --- | --- | --- | --- | --- |
| 1 000 | 5 879 | 3 853 | 3 376 | 2 327 |
| 10 000 | 8 374 | 5 660 | 3 761 | 3 109 |
| 100 000 | 13 905 | 5 498 | 3 992 | 3 026 |
| 1 000 000 | 14 501 (69 s) | 5 007 (200 s) | 3 836 (261 s) | 3 009 (332 s) |

Latencia p50 / p99 en ms (de la primera escritura del `SUBMIT` a su `SUBMIT_OK`, `p50_ms` y `p99_ms`, redondeadas):

| Carga | VR | Tendermint | Narwhal | HotStuff |
| --- | --- | --- | --- | --- |
| 1 000 | 70 / 99 | 112 / 148 | 122 / 240 | 158 / 234 |
| 10 000 | 53 / 159 | 82 / 137 | 127 / 272 | 151 / 250 |
| 100 000 | 36 / 65 | 86 / 203 | 118 / 275 | 162 / 302 |
| 1 000 000 | 33 / 72 | 94 / 239 | 122 / 298 | 158 / 350 |

Mensajes por commit (`msgs_por_commit`: tramas entre nodos enviadas por todas las instancias entre dos `STATE_REQ`, divididas entre el avance del índice confirmado; incluyen latidos):

| Carga | VR | Tendermint | Narwhal | HotStuff |
| --- | --- | --- | --- | --- |
| 1 000 | 0,16 | 3,21 | 0,21 | 3,17 |
| 10 000 | 0,19 | 3,12 | 0,11 | 3,10 |
| 100 000 | 0,26 | 3,11 | 0,10 | 3,09 |
| 1 000 000 | 0,26 | 3,12 | 0,10 | 3,09 |

**Lo que D-20 prometía y no se midió.**

- **LAN por cable:** no medida. D-20 pide LAN y WiFi en tablas separadas; solo hay WiFi (el `LEEME.md` de la corrida lo declara) y las dos redes no se mezclan (D-18). Por eso no hay tabla de LAN.
- **Bytes por commit:** `n/d` (la columna `bytes_por_commit` es siempre `n/d`). `STATE_RESP` lleva contadores de tramas por tipo, no de bytes, y no cuenta el tráfico de los clientes; medirlos exige un contador de bytes en `mainserver-java`
  (`Counters` y `Conn`) que no está hecho (`bench/consenso/LEEME.md`). Solo hay mensajes por commit.
- **CPU y RAM de las instancias:** `n/d` (`cpu_pct`, `ram_mb`). La herramienta solo las mide con instancias locales o con `--pids`; aquí eran remotas. (El CPU y el heap del `MainServer` sí están medidos en el barrido de cámaras, sección «Escalabilidad en el número de cámaras c (D-31)».)
- **Con cámaras activas y con cámaras sin filtro** como escenarios del banco de consenso: no se corrieron. El recorrido de punta a punta (frame, detección, commit) se midió aparte en esa misma sección, sin separar cuánto es del consenso.
- **Matar a un nodo que no es el líder** y **repeticiones** de cada celda: no se hicieron; solo se mató al líder y cada celda es una corrida.

**Lectura de los resultados.** Son observaciones de esta medición (WiFi, un nodo lento, el generador comparte PC con el nodo 1, una corrida por celda); no se midió dónde se va el tiempo (CPU, disco, red), así que las causas
que se mencionan son las que apoyan el código o los documentos, y se dice cuando solo son coherentes con los datos.

- *Orden.* VR rinde más que los otros tres con las cuatro cargas, y el orden VR, Tendermint, Narwhal, HotStuff se repite en cada fila. Con 1 000 000, VR da 14 501 commits/s: 2,9 veces Tendermint, 3,8 veces Narwhal y 4,8 veces
  HotStuff (cálculo nuestro sobre la tabla), y tarda 69 s contra 332 s de HotStuff, que es el más lento. El orden es coherente con los viajes de ida y vuelta por decisión de cada diseño (VR, 1; Tendermint, 2; HotStuff, 4;
  `docs/hotstuff.md` §12), pero no es una prueba: Narwhal envía los menos mensajes por commit y rinde menos que Tendermint (3 836 frente a 5 007 con 1 000 000).
- *Con la carga.* VR sube de 5 879 a 14 501 commits/s al pasar de 1 000 a 1 000 000 transacciones; con 1 000 se mide también el arranque en frío de la JVM (nota del JIT en `bench/consenso/LEEME.md`). Los otros tres se estabilizan desde 10 000
  (Tendermint entre 5 660 y 5 007, Narwhal entre 3 761 y 3 992, HotStuff entre 3 109 y 3 009): no hay caída hasta 1 000 000.
- *Latencia.* Con 512 solicitudes siempre en vuelo la latencia incluye la espera en la cola del servidor, es la del sistema saturado (`bench/consenso/LEEME.md`), y no el tiempo de un commit aislado. Se ve en que, con 1 000 000, el p50 es entre 0,92 y 0,93 veces
  512 ÷ throughput en los cuatro (cálculo nuestro: 35 ms frente a un p50 de 33 en VR, 102 frente a 94, 134 frente a 122 y 170 frente a 158). El p99 con 1 000 000 va de 72 ms (VR) a 350 ms (HotStuff).
- *Mensajes por commit.* Tendermint (3,1) y HotStuff (3,1) están en torno a 3: el reparto `TX` de cada entrada a los otros 3 nodos, más el bloque, que se reparte entre muchas entradas (el diseño da `24 / B + 3` para HotStuff con `B` entradas por bloque,
  `docs/hotstuff.md` §12, y 27 por bloque más 3 `TX` para Tendermint). VR (0,26) y Narwhal (0,10) agrupan muchas entradas por mensaje y quedan muy por debajo de 1. Las unidades no son comparables (lote, bloque, ronda) y son tramas, no bytes. En VR el
  valor sube con la carga (0,16 con 1 000 y 0,26 desde 100 000) en vez de bajar; no se investigó.
- *Silencio sin falla.* El mayor hueco entre dos commits en la corrida de 1 000 000 sin falla fue de 81 ms en VR y de 921, 1 126 y 984 ms en Tendermint, Narwhal y HotStuff (`silencio_max_ms`); no se investigó la causa.
- *Corrida previa de VR.* Las tres primeras filas de VR del CSV (12:31) son una corrida de prueba anterior en los mismos nodos: dieron 9 745 commits/s con 1 000 y 20 036 y 22 243 con 10 000 (dos corridas), contra 5 879 y 8 374 de la segunda (12:32 a 12:34).
  La tabla usa la segunda, y esa segunda reutilizó el WAL de la primera (mismo nombre de corrida; `LEEME.md` de la corrida). La diferencia (1,7 veces con 1 000 y de 2,4 a 2,7 veces con 10 000) no está explicada; por eso los valores de VR con 1 000 y 10 000 son los menos firmes de la tabla.
  Con 100 000 y 1 000 000 no hay corrida previa con la que comparar.

**Recuperación tras matar al líder.** Se corrió una vez por algoritmo con carga de 200 000 (8 × 64) y `kill -9` al líder a los 5 s de empezar, con el sello de la falla pasado al banco con `--evento-falla` (`LEEME.md` de la corrida); el nodo muerto no se relanzó.
El repositorio no guarda cuál nodo se mató en cada algoritmo ni el comando exacto; en Narwhal, que no tiene líder fijo, el `LEEME.md` no precisa qué nodo era el «líder». Fuente: las cuatro filas de 200 000 de `resultados.csv`.

| | VR | Tendermint | Narwhal | HotStuff |
| ------------------------------------ | -------------- | ---------- | ---------- | ---------- |
| Silencio máximo entre dos commits, con el líder muerto (ms) | 1 613 | 1 755 | 1 150 | 3 757 |
| Silencio máximo sin falla, carga de 1 000 000 (ms) | 81 | 921 | 1 126 | 984 |
| `recuperacion_ms`: hasta el primer commit de una transacción enviada tras el sello de la falla | 34,0 | 42,5 | 1 248,2 | 227,2 |
| Duración de los 200 000 commits (s) | 30,9 | 299,0 | 64,8 | 270,5 |
| Throughput de esa corrida (commits/s) | 6 475 | 669 | 3 087 | 740 |
| Throughput sin falla, cargas de 100 000 y de 1 000 000 (commits/s) | 13 905 y 14 501 | 5 498 y 5 007 | 3 992 y 3 836 | 3 026 y 3 009 |
| Reintentos / reconexiones del generador | 6 848 / 204 | 128 / 2 | 128 / 2 | 128 / 2 |
| p50 / p99 (ms) | 67 / 257 | 119 / 1 748 | 163 / 311 | 286 / 1 324 |
| `verificador` | `sin-converger` | `sin-converger` | `sin-converger` | `sin-converger` |

- *Verificador.* Las cuatro filas dicen `sin-converger`. `Verificador.evaluar` responde `FALLA` antes que `sin-converger` si dos nodos con el mismo índice confirmado tienen hashes distintos, así que no hubo divergencia entre los que respondieron; pero esperaba
  4 respuestas y el nodo muerto no contesta, y la etiqueta sola no distingue «los 3 vivos coinciden» de «los índices no se igualaron». El `LEEME.md` de la corrida afirma que los 3 vivos coinciden; el CSV no lo prueba porque guarda solo la etiqueta (el detalle por nodo salió por pantalla).
- *Caída.* Se mide con el silencio máximo. En VR (1 613 ms) encaja con el plazo de cambio de vista, `vr.viewchange.timeout` = 1 500 ms, más la elección. En Tendermint (1 755 ms) y en HotStuff (3 757 ms) la cifra supera el primer plazo (1 000 ms, más 500 ms por
  vencimiento seguido): puede haber vencido más de uno o haber otros retrasos, y no se puede decir cuál porque la línea de tiempo `acks.csv` de esas corridas no se subió al repositorio. Para HotStuff, `docs/hotstuff.md` §10 esperaba una recuperación máxima de
  ≈ un plazo (`hotstuff.timeout.view`, 1 s) más 4 fases, y lo medido (3 757 ms) es casi cuatro veces eso. La de Narwhal (1 150 ms) no se distingue de los 1 126 ms que ya se vieron sin falla.
- *`recuperacion_ms`.* Con VR (34,0 ms) y Tendermint (42,5 ms) es mucho menor que el silencio de la misma corrida. En Tendermint el `LEEME.md` del banco lo espera (sin líder fijo, los otros siguen confirmando); en VR no puede ser el tiempo sin servicio, porque con primario fijo no se confirma
  nada mientras no hay primario. Una explicación posible es que el sello de la falla no coincida con la muerte real del líder (el sello se le pasa al banco desde fuera con `--evento-falla` y el `kill` se hace en otra PC, con relojes sincronizados a mano o con NTP local, D-19), pero los datos no permiten comprobarlo. Por eso la
  comparación de «Comparación» usa el silencio y esta fila se da solo por completitud.
- *Costo sostenido.* Con el líder muerto, el throughput de la corrida respecto del de 1 000 000 sin falla es del 45 % en VR, 13 % en Tendermint, 80 % en Narwhal y 25 % en HotStuff (cálculo nuestro; con 100 000 como referencia: 47 %, 12 %, 77 % y 24 %; las cargas son distintas, 200 000 frente a esas). Con líder rotativo
  (Tendermint, HotStuff) le toca proponer al nodo muerto una vez cada cuatro alturas o vistas, y cada vez se pierde al menos un plazo (`docs/hotstuff.md` §10, punto 5); Narwhal deja de esperar al autor caído tras 4 rondas sin vértices suyos (`docs/narwhal.md` §11); en VR hay un solo cambio de vista y el primario
  nuevo está vivo. El orden de la degradación (Narwhal la menor, Tendermint y HotStuff la mayor) es coherente con esas descripciones, pero no hay serie por segundo con la que comprobarlo. En VR, 200 000 commits a 14 501 por segundo habrían tardado 13,8 s (cálculo nuestro) y tardaron 30,9 s: el hueco de 1,6 s no explica la diferencia, y los 6 848
  reintentos y 204 reconexiones del generador (contra 128 y 2 en los otros tres, que cuadran con las 2 conexiones del nodo muerto y sus 2 × 64 solicitudes en vuelo) no bastan para atribuirla.
- *Prueba manual (VR).* La prueba funcional `demo1` (4 PCs, cámaras reales) incluyó una caída manual del líder (nodo 1, `kill -9`): según su `LEEME.md`, el nodo 2 es líder en menos de 1,8 s, se propone `INSTANCE_DOWN 1` y, al relanzarlo, el nodo 1 se reconstruye desde su WAL y los 4 terminan con el mismo hash. Es una observación manual y
  los CSV de `demo1` no tienen columnas de elección de líder.

# Subsistema de IA

Responsable: Jose. Material: `docs/arquitectura.md` §2.3, §10, §11; `docs/interfaces.md` §3, §4, §7, §8; D-8, D-9, D-11, D-32; `aicontroller-go/`, `aiworker-cpp/`, `bench/ia/`.

- **Dos controllers y n workers.** El `AIController` (Go) es el plano de control: recibe los `EMBED` de los `MainServer`, los despacha de forma asíncrona a un `AIWorker` con crédito libre, correlaciona la respuesta con un id interno (dos `MainServer` pueden usar el mismo `reqId`) y se libera; con las colas llenas contesta `BUSY` (D-9). Hay dos controllers activos a la vez, A y B: los workers se registran en los dos y el `MainServer` reintenta en el otro si uno no responde. Lo duradero (modelos, datasets, checkpoints) es inmutable y se identifica por su SHA-256, así que replicar entre controllers es pedir al otro los blobs que faltan (`C_HAVE`, `C_WANT`, `C_BLOB_PART`), sin consenso. Entrena el A; el B sigue los `C_JOB` cada 5 s y, si el A calla 20 s, adopta el trabajo desde el último checkpoint (`docs/interfaces.md` §8). Un `AIWorker` (C++) tiene la red completa cargada y calcula embeddings o gradientes, sin estado duradero. En el entrenamiento distribuido de prueba se mató un worker en la época 12: siguió con tres y lo reincorporó al volver, sin perder el trabajo (`aicontroller-go/modelos/entrega/RESUMEN.md`).
- **Modelos versionados.** Cada `EMBED` pide explícitamente una versión del modelo; el controller no tiene una versión global y atiende cualquiera que sus workers tengan cargada (D-11). El cambio de versión ocurre en el log y no detiene las cámaras: al terminar un entrenamiento (`MODEL_READY`) los workers cargan la versión nueva junto a la vieja (`W_LOAD`), el `MainServer` recalcula la galería pidiendo `EMBED` de los recortes de alta guardados con la versión nueva (los embeddings de una versión no sirven en otra) y propone una sola entrada `MODEL_ACTIVE(versión, galería recalculada)`. Mientras tanto la inferencia sigue con la versión vigente. Un modelo ya importado en el almacén se activa con `MODEL_ACTIVATE`, que `despliegue/Admin.java modelo <detector|embeddings> <sha>` envía.
- **Redes escritas por nosotros.** El `AIWorker` trae su propia biblioteca de redes en C++, sin dependencias (`aiworker-cpp/red/`): capas lineal, convolución, max-pool y aplanado (`capas.cpp`), operaciones de matrices con el mismo orden de suma que Java (`ops.cpp`), el modelo con softmax y entropía cruzada y el SGD (`modelo.cpp`) y la lectura de pesos CUBW (`pesos.cpp`). Son ports de `cc4p1.nn` y `cc4p1.train` de `open-ai-cubes`; el reparto por hilos usa el mismo patrón `forEachRange` que Java (`hilos.hpp`). Comprobación: el gradiente se compara con un golden generado por el framework Java (`herramientas/GenGradGolden.java` y `pruebaGoldenGradientes` en `pruebas/pruebas.cpp`); el 17 dic `pruebas_nodo` pasó 6 casos y `pruebas_red` pasó 11 con 2 omitidos por falta de archivos golden (Anexo A). Según `RESUMEN.md`, el AIWorker y PyTorch dan los mismos vectores con diferencia máxima de 5e-7, pero la entrega no trae el registro de esa comparación. El cargador de pesos del controller (`aicontroller-go/cubw`) valida que las formas de las capas encadenen y que no sobren bytes; cargó los dos modelos oficiales.
- **Formatos.** **CUBW v2** (pesos) extiende CUBW v1 de `open-ai-cubes`: magic `CUBW`, versión 2, tipo de modelo (1 detector, 2 embeddings), canales, alto y ancho, normalización, `salidaNormalizada`, `capaSalida` y las capas (LINEAR, CONV, FLATTEN y MAXPOOL con su activación), con enteros `int32` y flotantes `float32` en big-endian; el mismo archivo sirve para entrenar y para inferir. **CUBS v1** (muestras de entrenamiento): magic `CUBS`, versión 1, tipo de modelo, alto, ancho, número de clases y de muestras, y por muestra una etiqueta `int32` y los píxeles `u8`. Ejemplo de `docs/interfaces.md` §7.4, un CUBW v2 de embeddings con entrada 1×2×2, `FLATTEN` y una `LINEAR` 4→2:

  ```
  43 55 42 57 00 00 00 02 00 00 00 02 00 00 00 01
  00 00 00 02 00 00 00 02 00 00 00 00 00 00 00 01
  00 00 00 01 00 00 00 02 00 00 00 02 00 00 00 00
  00 00 00 03 00 00 00 04 00 00 00 02 3f 80 00 00
  00 00 00 00 00 00 00 00 3f 80 00 00 00 00 00 00
  00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00
  00 00 00 00
  ```

## Red de embeddings

La arquitectura `emb-v1` tiene 4 bloques de convolución 3×3 con maxpool (16, 32, 64 y 128 filtros), una capa densa de 128 sin ReLU que es el embedding y una capa de
clasificación; con 1 000 identidades suma 488 424 parámetros (`aicontroller-go/cubw/arquitecturas.go`).

**Qué pesos se entregan y cómo se entrenaron (D-38, 17 dic).** El modelo oficial es `emb-v1-ampliado-5000`, entrenado **con PyTorch en GPU** (RTX 4070 Ti, PyTorch 2.15) y exportado a CUBW v2; no sale del entrenamiento distribuido del sistema (D-38 cambia lo previsto en D-23, que reservaba PyTorch para la validación). El archivo tiene 1 004 424 parámetros porque su cabeza de clasificación es de 5 000 clases; esa cabeza no se usa al inferir, así que la red que corre es la misma. Receta (`modelos/*.cubw.json` y `registros/final-*.log` de `aicontroller-go/modelos/entrega/detalles.zip`): 5 000 identidades de CelebA (réplica `flwrlabs/celeba`) × 20 fotos = 100 000 recortes de 64×64 en gris, los que entrega el detector (D-33); 60 épocas en 172 s; SGD con momento 0,9 (Nesterov), lote 128, tasa máxima 0,05 (OneCycle), decaimiento 2·10⁻³, semilla 42 y los aumentos de D-33; softmax con margen coseno (margen 0,3, escala 15) en lugar de la softmax simple de D-10; BatchNorm solo al entrenar, fundido en los pesos al exportar. Los integrantes no entran al entrenamiento: se dan de alta (`ENROLL`) en el momento. Se comprobó que el `AIWorker` en C++ y PyTorch dan los mismos vectores (diferencia máxima 5·10⁻⁷; cifra de D-38 y de `RESUMEN.md`, sin archivo de resultados en la entrega: la comparación la hace `pytorch/comparar.py` de `detalles.zip`).

| Pesos (CUBW v2) | Cómo se entrenaron | Exactitud en pares | EER |
| --- | --- | --- | --- |
| `emb-v1-ampliado-5000` (**oficial**, D-38) | PyTorch, GPU: 5 000 identidades × 20 fotos, 60 épocas, 172 s | 87,5 % | 12,6 % |
| `emb-v1-d33-1000` (referencia) | PyTorch, GPU: 1 000 identidades × 20 fotos, 80 épocas, 45 s | 84,4 % | 16,1 % |
| `emb-v1-distribuido-cpu` (prueba del flujo, no para producción) | el sistema: 1 `AIController` y 4 `AIWorker` en CPU, 1 000 identidades × 20 fotos, 25 épocas, lote 32 | 76,3 % | 24,3 % |

Fuente de la tabla: `evaluacion/<modelo>/resumen.txt` y `corrida.properties` de `detalles.zip` (`bench/exactitud-n`: 200 identidades que, según `RESUMEN.md` y D-38, ninguna red vio, 10 fotos cada una, 3 000 pares de la misma persona y 3 000 de personas distintas, vectores calculados por el `AIWorker`; la exactitud es la del umbral que la maximiza, calibrado con los mismos pares, así que es algo optimista). SHA-256 de cada archivo:

- `emb-v1-ampliado-5000.cubw`: `0e020603229bcd636e39174f3ffb5255a1ef2e15716727502e70ea811fe05f37`
- `emb-v1-d33-1000.cubw`: `5edd481b67249d7212f89e2c395674544b48d8d66dfde8f94a2f9b4737c40287`
- `emb-v1-distribuido-cpu.cubw`: `c28e558b084510a676214d82b5e8b8d40b351f3ea0a3bfe919d2352a0afbda56`

El modelo entrenado por el propio sistema (76,3 %) **se decidió que es una prueba del flujo, no para producción** (D-38): demuestra que el controller y los workers entrenan de punta a punta, y la sección siguiente mide cuánto tarda.

## Entrenamiento: secuencial frente a distribuido (D-32)

Método (D-32): mismo modelo, pesos iniciales, dataset y tamaño de lote global en todas las filas; LAN por cable y WiFi en tablas separadas.

Medido en **una sola PC** (red `loopback`, 16 dic), lote global 128, 2 épocas por modo; las filas de 2 y 4 PCs no están medidas (marca de la fila «Distribuido»). Fuente: `cpu-tiempos/entrenamiento.csv` y `cpu-tiempos/local/<modo>/metricas/*.csv` de `aicontroller-go/modelos/entrega/detalles.zip`.

| Configuración | Workers | PCs | s por época | Aceleración | Eficiencia | Espera en la barrera por paso | Bytes de gradientes por paso | Exactitud final |
| ---------- | ---------- | --- | ----- | ------- | ------- | ------- | -------- | ----------- |
| Secuencial | 1 worker, 1 hilo | 1 | 273,9 | 1,00 | 1,00 | 0 ms | 1 953 696 | 0,10 % |
| Paralelo en una PC | 1 worker, 24 hilos | 1 | 46,2 | 5,93 | 0,25 | 0 ms | 1 953 696 | 0,15 % |
| Paralelo en una PC | 2 workers × 12 hilos | 1 | 49,6 | 5,52 | 0,23 | 8,2 ms | 3 907 392 | 0,20 % |
| Paralelo en una PC | 4 workers × 6 hilos | 1 | 49,1 | 5,58 | 0,23 | 25,8 ms | 7 814 784 | 0,15 % |
| Distribuido | 1 worker por PC | 2 y 4 | sin medir | — | — | — | — | — |
| Corrida completa, 25 épocas, lote 32 | 4 workers × 6 hilos | 1 | 60,4 | n/d | n/d | 13,5 ms | 7 814 784 | 27,9 % (validación) |



Cómo se leen las filas de una PC (CPU i7-13700, 24 hilos; todo recalculado desde los CSV y coincide con `RESUMEN.md`):

- **Qué se corrió.** `bancoia local-entrenar`: el controller y los workers en la misma máquina, por eso la red es `loopback` (columna `red` del CSV; D-18: no se mezcla con LAN ni WiFi). Una corrida por modo, sin repeticiones: `emb-v1` (488 424 parámetros), 18 000 muestras de entrenamiento y 2 000 de validación (1 000 identidades de CelebA × 20 fotos), lote global 128, tasa 0,01 y momento 0,9 (valores por omisión de `bancoia`), 141 pasos por época. Los hilos suman 24 en todas las filas salvo la secuencial (1 hilo). **No hay ninguna medición de entrenamiento en LAN ni en WiFi.**
- **Cómo se calcula.** «s por época» es la época 2, con validación y checkpoint incluidos (la época 1 no entra en la media porque el controller aún no conoce la velocidad de cada worker; es la definición de `bancoia`). Aceleración = s por época del secuencial ÷ s por época del modo. Eficiencia = aceleración ÷ hilos en total (24; 1 en el secuencial), como la imprime `bancoia`. Con la media de las dos épocas la aceleración sale 5,75 y 5,58 en las filas de 2 y 4 workers y 6,26 en la de 1 worker. La espera en la barrera es lo que cada worker esperó al más lento, en media por paso; los bytes de gradientes son los de todos los workers en un paso (1 953 696 B por worker = 488 424 parámetros × 4 B; los pesos que el controller envía pesan casi lo mismo: 1 954 099 B por worker y paso).
- **Lectura.** Un worker con 24 hilos tarda 46,2 s por época frente a 273,9 s con un hilo: 5,93 veces, con eficiencia 0,25. **Más workers en una sola PC no aceleran**: 2 y 4 workers (49,6 y 49,1 s) quedan 7 % y 6 % por detrás de ese único worker, porque comparten los mismos núcleos, y cuestan más: la espera en la barrera sube de 0 a 8,2 y a 25,8 ms por paso (2,6 % y 8,2 % de los 318 y 315 ms de cada paso) y los bytes por paso crecen con el número de workers. La ganancia entre PCs queda por medir en LAN y en WiFi (D-32).
- **Exactitud final.** Con lote 128 y tasa 0,01 la red aún no aprende tras 2 épocas: la pérdida es 6,9077 a 6,9078 (= ln 1 000, adivinar entre 1 000 clases) y la exactitud de validación es la del azar (0,10 % a 0,20 %; 1 000 clases). Entre las cuatro filas la pérdida de la época 2 difiere como máximo 1,0·10⁻⁴ (6,90770 a 6,90780) y la de la época 1 en 4·10⁻⁵ (6,91116 a 6,91120), coherente con que solo cambie el orden de la suma en coma flotante. Eso no basta para afirmar que la exactitud final sea equivalente, porque ninguna fila llegó a aprender. La equivalencia la sustenta la prueba del controller con workers simulados, uno que muere y otro que deja de responder (`TestEntrenamientoDistribuidoIgualAlSecuencial`, `aicontroller-go/control/entrenamiento_test.go`: pesos iguales a los del secuencial con tolerancia de 10⁻⁴), no una medición de exactitud.
- **Corrida completa (última fila).** 4 workers × 6 hilos en la misma PC, 25 épocas, lote 32 y tasa 0,01: 1 509 s en total (25,2 min; 60,4 s por época con la misma definición, que incluye validación y checkpoint). La pérdida baja de 6,91 a 1,93 y la exactitud de validación (clasificación entre las 1 000 identidades, con 2 000 fotos apartadas) llega a 27,9 % en la época 25 (máximo 30,2 % en la 24). En la época 12 se mató un worker: la época siguió con 3 workers (59,7 s) y se completó, y el worker se reincorporó al volver, sin perder el trabajo (`sistema/controller.log` y `sistema/A/metricas/*.csv`). Ese entrenamiento produjo `emb-v1-distribuido-cpu`, con 76,3 % de exactitud en pares: la prueba del flujo que D-38 deja como demostración y no como fuente de los pesos. Aceleración y eficiencia son «n/d» porque no hay corrida secuencial con lote 32 con la que compararla, y los 25 min no son comparables con los 273,9 s de la fila secuencial (otro lote, 563 pasos por época en vez de 141). Las columnas de 25 y 80 épocas de `RESUMEN.md` son proyecciones (s por época × épocas) y no se usan aquí.

## Inferencia (D-20)

Medido el 17 dic en la red **WiFi** de casa (192.168.1.0/24, 4 PCs). Fuente: `bench/resultados/2026-12-17-wifi/inferencia/inferencia.csv` (6 filas, columna `red = wifi`) y su `LEEME.md` §2.

| Modo | Montaje | Lote y en vuelo | recortes/s | p50 (ms) | p99 (ms) |
| ---------- | --------------------- | ------ | -------- | ------ | ------ |
| Secuencial | 1 worker, 1 hilo | — | sin medir | — | — |
| Paralelo | 1 worker, todos sus núcleos (PC2, 16) | 1 y 16 | 504 | 29 | 125 |
| Paralelo | 1 worker, todos sus núcleos (PC2, 16) | 8 y 32 | 909 | 280 | 301 |
| Datos | 2 workers (PC2 y PC3, 16 + 16) | 1 y 16 | 575 | 26 | 52 |
| Datos | 2 workers (PC2 y PC3, 16 + 16) | 8 y 32 | 1 489 | 169 | 204 |
| Datos | 3 workers (+ PC1, 8 núcleos) | 1 y 16 | 581 | 26 | 54 |
| Datos | 3 workers (+ PC1, 8 núcleos) | 8 y 32 | 1 995 | 124 | 203 |
| Datos | 4 workers | — | sin medir | — | — |
| Tensor (solo comparación, D-8) | filtros repartidos entre nodos | — | sin medir | — | — |



Condiciones, tal como las fija el `LEEME.md` de la corrida: `bancoia inferencia` contra el controller A (en la PC2) con el modelo de 5 000 identidades (D-38); workers con **todos sus núcleos** (16, 16 y 8), de modo que 1 worker es la PC2, 2 son PC2 y PC3, y 3 añaden la PC1 (que también aloja el `MainServer` 1 y el generador de carga). Lazo cerrado: cada hilo pide el siguiente `EMBED` al recibir el anterior; 20 s por punto, una corrida por punto, sin repeticiones. Los recortes son bytes aleatorios de 64×64 (código de `bench/ia/inferencia.go`): sirven para medir tiempos, no exactitud. p50 y p99 son la latencia de un `EMBED` de 1 u 8 recortes. Sin `BUSY` ni fallas en las 6 corridas. Solo hay WiFi: falta la corrida en LAN por cable (D-20). El modo de datos se midió con 1, 2 y 3 workers en PCs distintas; los modos secuencial y tensor y la fila de 4 workers no se han medido.

Lectura (cifras recalculadas desde el CSV):

- **Con lote 1 el límite no son los workers.** De 1 a 2 workers el rendimiento sube de 504 a 575 recortes/s (×1,14) y de 2 a 3 solo a 581 (×1,01), con el p50 estable en 26 ms. Con 16 en vuelo y 26 ms por petición el techo es 16 ÷ 0,026 ≈ 615 recortes/s (ley de Little), y se miden 575 y 581: lo que limita es la latencia de cada petición, que el `LEEME.md` atribuye a la ida y vuelta por WiFi. No se midió esa ida y vuelta por separado, así que es una lectura, no una medida.
- **Con lote 8 sí se ve el escalado.** Con 32 EMBED en vuelo (256 recortes), el rendimiento va de 909 a 1 489 y a 1 995 recortes/s (×1,64 con 2 workers y ×2,19 con 3) y el p50 baja de 280 a 169 y a 124 ms. El tercer worker es la PC1, de 8 núcleos y compartida con el generador de carga, así que no son tres workers iguales.
- **Lote 1 frente a lote 8 no se compara limpio**, porque cambian a la vez el lote y los EMBED en vuelo (16 frente a 32): con 3 workers, 581 frente a 1 995 recortes/s.

# Exactitud del reconocimiento

Responsable: Amir. Material: D-10, D-33, D-35; `bench/exactitud-n/` (`./compilar.sh medir`, `./compilar.sh graficar`).

- **Método.** n es el tamaño de la galería: cuántas personas hay dadas de alta (D-10). La validación son 200 identidades de CelebA que ninguna red vio en el entrenamiento, con 10 fotos cada una (D-33); según D-33, cada foto pasa por el detector de producción y se usa su recorte de 64×64 en gris, el mismo que recibe la red de las cámaras. En cada repetición, 50 identidades (la cuarta parte) quedan fuera como desconocidas y las otras 150 entran a la galería en orden aleatorio; las galerías están anidadas (la de n = 5 está contenida en la de n = 10). Cada persona de la galería tiene un prototipo, el promedio normalizado de los embeddings de k = 5 fotos de alta; sus otras 5 fotos son las sondas conocidas (5n sondas) y las 10 fotos de cada identidad desconocida son las sondas desconocidas (500 sondas). Una sonda se acepta como la persona más parecida de la galería si la similitud coseno es mayor o igual que tau; si no, queda como "desconocido".
- **Columnas.** IC (identificación correcta): sondas conocidas aceptadas como su propia identidad. CONF (confusión): aceptadas como otra identidad. FR (falso rechazo): rechazadas como desconocidas (IC + CONF + FR = 100 %). FA (falsa aceptación): sondas desconocidas aceptadas como alguien de la galería. Rank-1: sondas conocidas cuya persona más parecida es la correcta, sin mirar tau. Balanceada: (IC + (100 % − FA)) / 2. Cada celda es la media ± la desviación estándar muestral entre 30 repeticiones; cada repetición usa su propia semilla para elegir las identidades desconocidas, el orden de entrada y cuáles 5 fotos son de alta. Con n = 2 solo hay 10 sondas conocidas, por eso la desviación es grande.
- **Cómo se fija tau.** Antes de armar las galerías, con pares de fotos de las mismas 200 identidades: 3 000 pares de la misma persona y 3 000 de personas distintas; se toma el tau de mayor exactitud, tau = 0,1931 (`--criterio exactitud`). Ese tau compara una foto contra otra foto, no contra una galería (ver "Umbral").
- **Quién midió y en qué condiciones.** Cifras **reportadas por el equipo de IA, no reproducidas** por Amir, responsable de esta sección: la curva la corrió el integrante de IA con `bench/exactitud-n` (`exactitudn.Principal`) contra el `AIController` real (un controller en `127.0.0.1:7601`, es decir, en loopback, con sus `AIWorker`), el 17 dic de 2026 a las 02:18 UTC, en Linux con Java 21.0.13.1. Los archivos de la corrida (`corrida.properties`, `metricas_por_n.csv`, `barrido_tau.csv`, `calibracion.csv`, `repeticiones.csv` y `resumen.txt`) están en `aicontroller-go/modelos/entrega/detalles.zip`, carpeta `evaluacion/`. Al preparar este informe se comprobó que el SHA-256 de cada archivo coincide con el de `corrida.properties` y se recalcularon las medias y desviaciones de `metricas_por_n.csv` a partir de `repeticiones.csv` (diferencia máxima 5·10⁻⁷); es un recálculo desde los CSV, no una nueva medición.
- **Qué se mide.** Modelo `emb-v1-ampliado-5000`, el oficial (D-38), SHA-256 `0e020603229bcd636e39174f3ffb5255a1ef2e15716727502e70ea811fe05f37`: arquitectura `emb-v1`, 5 000 identidades de CelebA, entrenado en GPU con PyTorch y exportado a CUBW v2 (no con el entrenamiento distribuido del sistema); el `AIWorker` y PyTorch dan los mismos vectores (diferencia máxima 5·10⁻⁷, `aicontroller-go/modelos/entrega/RESUMEN.md`). Dataset de validación `emb-validacion.cubs`, SHA-256 `472bd63e09a6fc2e1d6d58b0a6c1c18dd9511fb6bde3b83925c3d0fee4c07e16` (2 000 fotos, 200 identidades; semilla 1). No está en el repositorio ni en el zip, porque la licencia de CelebA (solo investigación no comercial) no permite redistribuirlo; viene de la réplica `flwrlabs/celeba`, cuyos números de identidad no coinciden con los del original (`RESUMEN.md`, punto 5).

Resultados con tau = 0,1931, el de pares (porcentaje de sondas, media ± desviación entre 30 repeticiones; k = 5 fotos de alta; 200 identidades, 50 de ellas desconocidas; red: loopback). Fuente: `evaluacion/ampliado-5000/metricas_por_n.csv` de `aicontroller-go/modelos/entrega/detalles.zip`, igual a la tabla de su `resumen.txt`.

| n | IC | CONF | FR | FA | rank-1 | balanceada |
| --- | --- | --- | --- | --- | --- | --- |
| 2 | 96,0 ± 7,2 | 1,3 ± 4,3 | 2,7 ± 5,8 | 21,3 ± 4,2 | 97,7 ± 5,7 | 87,3 ± 4,0 |
| 5 | 94,7 ± 5,2 | 3,3 ± 4,1 | 2,0 ± 2,9 | 43,9 ± 4,9 | 95,7 ± 3,9 | 75,4 ± 4,0 |
| 10 | 91,9 ± 4,2 | 6,3 ± 4,0 | 1,7 ± 1,6 | 68,8 ± 4,4 | 92,7 ± 3,9 | 61,6 ± 3,1 |
| 20 | 89,1 ± 3,3 | 10,2 ± 3,2 | 0,7 ± 0,8 | 89,4 ± 2,8 | 89,2 ± 3,3 | 49,8 ± 1,8 |
| 50 | 84,3 ± 2,3 | 15,7 ± 2,2 | 0,0 ± 0,1 | 99,3 ± 0,6 | 84,3 ± 2,3 | 42,5 ± 1,1 |
| 100 | 79,3 ± 1,7 | 20,7 ± 1,7 | 0,0 ± 0,0 | 100,0 ± 0,1 | 79,3 ± 1,7 | 39,7 ± 0,8 |
| 150 | 76,5 ± 1,6 | 23,5 ± 1,6 | 0,0 ± 0,0 | 100,0 ± 0,0 | 76,5 ± 1,6 | 38,3 ± 0,8 |

**Lectura, y una advertencia.** Con este tau la identificación correcta baja despacio (de 96,0 % con n = 2 a 76,5 % con n = 150) y el rank-1, que no depende de tau, también (92,7 % con n = 10). Pero la falsa aceptación sube con n: con n = 10 acepta como alguien de la galería al 68,8 % de los desconocidos, y desde n = 50 a casi todos (99,3 %). **Ese tau no sirve para una galería**: se calibró comparando una foto contra otra foto, y en una galería cada sonda compite contra n prototipos, así que hay n oportunidades de pasar el umbral. Con n ≥ 50 el falso rechazo es casi cero, por eso IC y rank-1 coinciden.

![Exactitud contra n con tau = 0,1931 (identificación correcta, rank-1, balanceada y balanceada con el mejor tau de cada n, optimista). Figura de `exactitudn.Graficas` sobre `evaluacion/ampliado-5000`; corrida del equipo de IA.](/entrega/figuras/exactitud-n.svg)

![Errores contra n con tau = 0,1931: la falsa aceptación sube hasta casi el 100 %. Misma corrida y misma herramienta.](/entrega/figuras/errores-n.svg)

- **Umbral.** Hay dos umbrales distintos. El de pares (tau = 0,1931) dice si dos fotos son de la misma persona y no sirve contra una galería, como muestra la tabla de arriba. El que se usa es `reconocimiento.umbral` = **0,40** (D-38), que fija `config/cluster.properties`; el valor por omisión del código (`Node.java`, `mainserver-java/ejemplo.properties`) sigue siendo 0,5. Se eligió con el barrido de tau de la tabla siguiente: 0,40 es el tau de mayor exactitud balanceada para n = 10, una galería de unas 10 personas con 5 fotos de alta cada una, y con él n = 10 identifica bien al 79,5 % y acepta al 9,1 % de los desconocidos. Un tau fijo solo conviene a un tamaño de galería: con 0,40 la falsa aceptación sube a 15,6 % con n = 20 y a 60,4 % con n = 150, y el mejor tau crece con n (de 0,31 con n = 2 a 0,53 con n = 150). Estos umbrales se eligieron con los mismos datos con que se miden (el de pares, con las mismas fotos): **las cifras son algo optimistas**. Los hiperparámetros del entrenamiento sí se eligieron con otras 200 identidades, distintas de las de entrenamiento y de validación (`RESUMEN.md`).

Barrido de tau (porcentaje de sondas, media ± desviación entre 30 repeticiones). "Mejor tau" es el de mayor exactitud balanceada media para cada n, elegido a posteriori con esos mismos datos, y la columna "0,40" es el umbral oficial aplicado a todos los n. Fuente: `evaluacion/ampliado-5000/barrido_tau.csv` (paso de 0,01; recalculado y igual a la sección "Barrido" de `resumen.txt`).

| n | mejor tau para ese n | IC con ese tau | FA con ese tau | balanceada con ese tau | IC con tau = 0,40 | FA con tau = 0,40 |
| --- | --- | --- | --- | --- | --- | --- |
| 2 | 0,31 | 90,3 ± 10,0 | 6,3 ± 2,6 | 92,0 ± 5,1 | 78,3 ± 18,4 | 1,9 ± 1,4 |
| 5 | 0,35 | 86,1 ± 8,2 | 8,4 ± 2,7 | 88,8 ± 4,4 | 79,2 ± 9,9 | 4,3 ± 1,9 |
| 10 | 0,40 | 79,5 ± 5,6 | 9,1 ± 2,4 | 85,2 ± 3,3 | 79,5 ± 5,6 | 9,1 ± 2,4 |
| 20 | 0,42 | 75,4 ± 4,2 | 12,0 ± 2,2 | 81,7 ± 2,4 | 78,4 ± 3,4 | 15,6 ± 2,5 |
| 50 | 0,48 | 65,8 ± 3,9 | 10,8 ± 2,3 | 77,5 ± 2,2 | 77,1 ± 2,9 | 33,1 ± 3,1 |
| 100 | 0,51 | 59,9 ± 2,2 | 11,2 ± 2,0 | 74,4 ± 1,5 | 74,8 ± 1,8 | 49,5 ± 2,4 |
| 150 | 0,53 | 56,3 ± 1,9 | 11,2 ± 1,9 | 72,5 ± 1,4 | 73,3 ± 1,8 | 60,4 ± 2,7 |

- **Otros pesos.** Con el mismo dataset, el mismo protocolo y cada modelo con su tau de pares, el equipo de IA midió también los pesos de referencia `emb-v1-d33-1000` (1 000 identidades, D-33) y `emb-v1-distribuido-cpu` (entrenado desde cero por el `AIController` con 4 `AIWorker`, 25 épocas en CPU: prueba del flujo, no para producción). Las métricas de pares salen de `calibracion.csv` y `corrida.properties`; la última columna, del barrido de cada uno para n = 10. Fuente: `evaluacion/<modelo>/` de `detalles.zip`.

| Modelo | Exactitud en pares | EER | AUC | TAR con FAR ≤ 1 % | tau de pares | n = 10 con el mejor tau: IC / FA |
| --- | --- | --- | --- | --- | --- | --- |
| `ampliado-5000` (oficial, D-38) | 87,5 % | 12,6 % | 0,9415 | 57,3 % | 0,1931 | 79,5 % / 9,1 % (tau 0,40) |
| `d33-1000` (referencia) | 84,4 % | 16,1 % | 0,9166 | 49,1 % | 0,1588 | 71,5 % / 8,7 % (tau 0,40) |
| `distribuido-cpu` (prueba del flujo) | 76,3 % | 24,3 % | 0,8440 | 29,0 % | 0,1873 | 51,3 % / 14,2 % (tau 0,45) |

![Exactitud balanceada contra n de los tres modelos, cada uno con su tau de pares (0,19; 0,16; 0,19). Figura de `exactitudn.Graficas` sobre las tres carpetas de `evaluacion/`.](/entrega/figuras/comparacion-modelos.svg)

- **Con nuestras cámaras.** Todo lo anterior es con fotos de CelebA recortadas por el detector, no con las cámaras ni la iluminación de la demo. D-38 menciona una primera prueba informal con una cámara web, pero sin archivo de corrida: no se cuenta como medición. Es la medición que más falta: 0,40 se eligió con CelebA.

# Despliegue y operación

Responsable: Aaron. Material: `despliegue/`, `config/`, D-17, D-18, D-21; `docs/pendientes.md`, sección "Operación y entrega".

- **Cómo se arranca el sistema.** Procedimiento de `config/LEEME.md` (ahí la corrida se llama `demo1`), desde la raíz
  del repositorio y con la misma `config/cluster.properties` en las cuatro PC (las mediciones del 17 dic usaron la variante `cluster-acecom.properties`, igual
  salvo la IP del nodo 4 y las líneas de la consola). Se compila antes en cada PC lo que corre (`mainserver-java/build.sh`,
  `detector-rust/compilar.sh`, `aiworker-cpp/compilar.sh`, `aicontroller-go/compilar.sh`, `camara-web-cpp/compilar.sh`) y se abren los puertos 7001 a
  7208 y 7601 a 7603 (más 8080 y 8081 en la PC1) en el firewall. Se comprueba la red con `despliegue/PruebaRed.java escuchar` y `probar` en las
  cuatro a la vez. Orden de arranque: (1) `despliegue/arrancar.sh mainserver vr demo1 --config config/cluster.properties` en las cuatro PC (el
  id sale de la IP; el algoritmo y la corrida son iguales en todas, porque el WAL de una corrida es de un solo algoritmo); (2) `AIController` A en la
  PC2, tras importar en su almacén el modelo de embeddings oficial (D-38) y el del detector, y B en la PC3; (3) `AIWorker` en las PC con worker;
  (4) la cámara web en la PC1 (`camara-web-cpp`); (5) la pasarela web en la PC1. Con el detector y el modelo cableados: `arrancar.sh` pone
  `detector-rust/target/release` en `java.library.path`, y la configuración fija `detector.modelos=mainserver-java/modelos`,
  `detector.umbral=0.86` y `reconocimiento.umbral=0.40` (D-38). Después, con el panel «Administración» del cliente web o con
  `despliegue/Admin.java`, se activan los dos modelos (`MODEL_ACTIVATE`), se registra la cámara (`CAMERA_ADD`) y se da de alta a cada persona
  (`ENROLL`) con fotos variadas frente a la cámara. Para relanzar un nodo caído se repite el mismo comando: reabre su WAL.
- **Linux y Windows.** La PC con Windows prevista es la PC4 (la de Estalin, 192.168.1.151, `config/LEEME.md`). El 17 dic no tenía SSH a tiempo y su
  lugar lo tomó `acecom` (Ubuntu 26.04), de modo que **las cuatro PC de las mediciones corrieron Linux** (Fedora en la PC1 y la PC2, CachyOS en la PC3 y Ubuntu en
  la PC4): ninguna medición de este informe se hizo en Windows. Fuente: `bench/resultados/2026-12-17-wifi/LEEME.md`.
  [[RELLENAR · Aaron · resultado de compilar y correr cada módulo en la PC con Windows (compilar.bat de cada uno) y toolchains de cada lenguaje instalados antes de quedarse sin internet · prueba en esa PC]]
- **Red.** Las mediciones del 17 dic se hicieron en el router WiFi de una casa, red 192.168.1.0/24, con las IP de la tabla de más abajo; no se mezcló con LAN por
  cable y falta la corrida en LAN (D-18, `bench/resultados/2026-12-17-wifi/LEEME.md`). No se usó nube ni Tailscale (D-18). Cada instancia escribe sus CSV en su
  PC y el resumen del barrido los corta con las ventanas de tiempo que anotó la PC1, así que da por buenos los relojes de las cuatro PC; en los archivos de la
  corrida no hay registro del desfase entre ellos (D-19 pide documentarlo).
  [[RELLENAR · Aaron · router propio de la demo, reservas DHCP, ruta y IP de las cámaras del profesor y cómo se sincronizaron los relojes sin NTP de internet · decisión del equipo (docs/pendientes.md, Operación y entrega)]]
- **Datos personales (D-21).** Las secuencias de rostros que alimentan el barrido se grabaron con las cámaras web de tres integrantes del equipo, con su
  consentimiento (`LEEME.md` de la corrida). Ni esas secuencias ni las fotos de alta están en `bench/resultados/`, y nada se envía a servicios externos
  (D-18 y D-21).
  [[RELLENAR · Aaron · cómo se registró el consentimiento (de las tres personas de las secuencias y de quienes se dieron de alta) y confirmar el borrado de secuencias y fotos al terminar, como pide D-21 · acuerdo del equipo]]

**Las cuatro PC de las mediciones del 17 dic (WiFi).** Fuente: `bench/resultados/2026-12-17-wifi/LEEME.md` y `config/demo/cluster-acecom.properties`.

| PC | Quién | IP | SO, núcleos | Corrió |
| --- | --- | --- | --- | --- |
| PC1 | Jarem | 192.168.1.187 | Fedora, 8 | `MainServer` 1, generador de carga de los bancos, simulador de cámaras (`camara-sim`) |
| PC2 | Aaron | 192.168.1.210 | Fedora, 16 | `MainServer` 2, `AIController` A, `AIWorker` |
| PC3 | Amir | 192.168.1.162 | CachyOS, 16 | `MainServer` 3, `AIController` B, `AIWorker` |
| PC4 | `acecom` (reemplazo de la PC de Estalin) | 192.168.1.116 | Ubuntu 26.04, 8 | `MainServer` 4 |

`acecom` es más lenta que las otras y tenía el firewall cerrado salvo los puertos del `MainServer`: por eso solo corre el `MainServer` 4 y el simulador de
cámaras se quedó en la PC1, donde comparte CPU con el `MainServer` 1 (D-31 pide otra PC).

**Prueba funcional `demo1`.** Corrida `demo1` con VR y cámaras web reales (cámara 1 en la PC1, cámara 2 en la PC3) y altas desde Android. Fuente: `bench/resultados/2026-12-17-wifi/demo1/` (los
`metricas-N.csv` y `latencias-N.csv` de los nodos 1 a 3; el del nodo 3 solo tiene la cabecera, porque no le tocó ninguna cámara) y `LEEME.md` §4. La prueba de
caída es **manual**: se mata al líder (nodo 1) con `kill -9` y, según el `LEEME.md`, (1) el nodo 2 es líder en menos de 1,8 s; (2) se propone `INSTANCE_DOWN 1` y la
cámara 1 vuelve a procesarse en el nodo 2 unos 3,5 s después de la caída; (3) al relanzar el nodo 1, este se reconstruye desde su WAL, propone `INSTANCE_UP` y recupera su
cámara en 2 s, con el mismo `hashHistorial` en los cuatro nodos. Esas cuatro cifras vienen del `LEEME.md`; los CSV no registran el instante de la caída ni el hash. Lo
que sí muestran los CSV de la cámara 1, en filas cada 5 s (horas UTC):

| Tramo | Instancia | Primera y última fila | Frames procesados al final del tramo |
| --- | --- | --- | --- |
| 1 | nodo 1 | 16:24:03 a 16:34:33 | 1 896 |
| 2 | nodo 2 | 16:34:41 a 16:34:56 | 56 |
| 3 | nodo 1 | 16:35:02 a 16:35:12 | 41 |
| 4 | nodo 2 | 16:35:21 a 16:35:36 | 50 |
| 5 | nodo 1 | 16:35:44 a 16:36:44 | 191 |
| 6 | nodo 2 | 16:36:51 a 16:46:36 | 1 735 (en la última fila, `FUERA_DE_LINEA`) |

La cámara 1 pasó tres veces del nodo 1 al nodo 2 (entre tramos hay entre 6,3 y 8,7 s sin filas de ella) y dos veces volvió al nodo 1; el `LEEME.md` describe un solo
ciclo de caída y relanzamiento, y los CSV no registran la causa de cada cambio. El último tramo en el nodo 2 llega hasta el final de la corrida (22 min 33 s desde la primera fila).
La cámara 2 (su dueño es el nodo 2, por 2 mod 4) procesó 2 556 frames y 95 eventos; las latencias frame → commit de toda la corrida, con el filtro activo, son p50 126 ms, p99
308 ms y máximo 1 243 ms con 253 muestras (`latencias-1.csv` y `latencias-2.csv`, recalculadas). Es una corrida de humo manual con 2 cámaras, no una medición de escala.

**Cómo se operó la corrida.** Con `despliegue/arrancar.sh` y el procedimiento de arriba; el generador de carga de los bancos corrió en la PC1 (`LEEME.md` de la
corrida). El barrido es `barrido correr`, que agrega las cámaras con `CAMERA_ADD`, espera el calentamiento y anota cada ventana en `puntos.csv`, seguido de
`barrido resumir`, que cruza esas ventanas con los CSV que cada instancia escribió en su PC y que hubo que copiar a una carpeta. Los dos modos (con y sin filtro)
se fijan al arrancar el clúster, por lo que cada barrido se hizo con el clúster arrancado en su modo. La consola de despliegue (D-17) es una herramienta aparte y no
entra en la entrega.

# Problemas encontrados y decisiones

| Problema | Causa | Qué se decidió | Quién |
| --- | --- | --- | --- |
| Raft en el enunciado | El enunciado lo menciona en el servidor de testeo, pero el profesor no lo quiere y corregirá el enunciado | Cuatro algoritmos: VR, Tendermint, Narwhal con el orden de Bullshark y HotStuff. El código de Raft heredado de Dog se eliminó; el número de algoritmo 1 y el rango `0x40–0x4F` quedan reservados (D-5) | Equipo; Jarem implementó los dos algoritmos nuevos |
| Cifras del detector sin respaldo | `detector-rust/ALGORITMO.md` citaba un «modelo del 8 dic» del que no hay archivo en el repositorio | Se respaldó D-35 con la evaluación del modelo entrenado el 13 dic (`entrenamiento/ronda-completa.sh`, 500 imágenes de validación de WIDER FACE a 640×480) y se corrigió `ALGORITMO.md` §9. Ese modelo es el del repositorio (`mainserver-java/modelos/`) y el de la configuración de la demo; con puntuación mínima 0,877 halla el 69 % de las caras con 0,20 falsos positivos por imagen | Amir |
| Recorte de CelebA distinto del que da el detector | El cuadrado fijo de 128×128 no coincide con el recorte del detector: la medición del encuadre (`bench/encuadre`, 500 fotos, umbral 0,86) dio un lado mediano 1,14 veces mayor (p90 1,45, con saltos del 25 % por la multiescala) y unos 8 px más abajo | Los embeddings se entrenan con el recorte del detector de producción, de 64×64 en gris, el mismo que reciben de las cámaras (D-33, 13 dic) | Aaron |
| El umbral calibrado con pares no sirve contra una galería | Ese umbral compara foto contra foto. Contra una galería de 10 personas acepta como alguien de la galería al 82 % de los desconocidos con el modelo de 1 000 identidades (umbral 0,159, `RESUMEN.md`) y al 68,8 % con el oficial (umbral 0,193, `evaluacion/ampliado-5000/resumen.txt` de `detalles.zip`) | Umbral 0,40 para una galería de unas 10 personas: identifica bien al 79,5 % y acepta al 9,1 % de los desconocidos (D-38). Se eligió con los mismos datos con que se mide, así que es algo optimista; falta medirlo con las cámaras | Jose y Amir |
| El entrenamiento distribuido del sistema no alcanza a PyTorch | Desde cero en CPU (25 épocas, lote 32) llegó al 76,3 % de exactitud en pares; PyTorch en GPU, con 5 000 identidades y margen coseno, al 87,5 %. Una receta equivalente a la del sistema se estancó en GPU con lote 32 y tasa 0,02 o mayor | Los pesos oficiales salen de PyTorch (D-38, que cambia D-23). El entrenamiento distribuido queda como demostración del flujo. El `AIWorker` da los mismos vectores que PyTorch (diferencia máxima 5e-7) | Jose; ratificado por el equipo el 17 dic |
| CelebA: réplica y licencia | El Drive oficial agotó su cuota y se usó la réplica `flwrlabs/celeba` (202 599 fotos, 10 177 identidades), con otros números de identidad: el CUBS no sale igual byte a byte que con el original. La licencia es solo de investigación no comercial | No se redistribuyen imágenes ni datasets, solo los pesos para uso académico; los SHA-256 de los CUBS quedan anotados | Jose |
| Nodo 4 sin SSH y simulador de cámaras en la PC1 | La PC de Windows prevista para el nodo 4 no tenía SSH a tiempo. D-31 pide el simulador en otra PC, pero acecom tenía el firewall cerrado salvo los puertos de `MainServer` | Se midió con acecom, una PC de reemplazo más lenta (`config/cluster.properties` con `node.4` en acecom, que queda como línea comentada), y con el simulador en la PC1, compartiendo CPU con el nodo 1; ambas condiciones se anotan junto a cada resultado | Equipo |
| La inferencia con lote 1 por WiFi se limita por la red | Con 16 recortes en vuelo y 26 ms de ida y vuelta salen unos 615 por segundo, y con 1, 2 y 3 workers se midió 504, 575 y 581 | Se midió también con lote 8 y 32 en vuelo, donde se ve el escalado de los workers (2,2× con 3). Falta la corrida en LAN por cable | Jose |
| Resultados del 17 dic con salidas imperfectas | Las herramientas no miden bytes por commit (`STATE_RESP` cuenta tramas, no bytes) ni CPU y RAM de instancias remotas. En el `resumen.csv` de `barrido resumir`, las filas con filtro salen con 0 fps y «saturado», y su última línea marca mal «punto de saturación: filtro-2w c = 3» (mezcla las dos etiquetas). Las tres primeras filas de VR (12:31) son una corrida de prueba, y la segunda corrida reutilizó su WAL por llevar el mismo nombre | Esas medidas se informan como `n/d`, sin estimarlas. Los fps con filtro se toman de `metricas-<id>.csv` (3,00 por cámara hasta c = 12, recalculado de los CSV crudos) y se descarta esa línea. La tabla de VR usa la segunda corrida (12:32 a 12:34). En adelante, un nombre de corrida distinto para cada una (D-34) | Jarem y Aaron |
| `MODEL_ACTIVATE` no permitía reactivar un modelo | La clave de idempotencia de la activación dependía solo del SHA-256: un modelo ya activado no podía volver a activarse, porque el reintento se tomaba por repetido | v1.1 (17 dic): el origen pasa a `modelo-<sha16>-v<versión que tendrá>` y la activación comprueba que el modelo se consiga (`ERROR 10`, o `23` sin controllers). Las tramas y el kit no cambian (D-37) | Aaron |
| Fotos de alta casi iguales | Con 6 fotos de alta casi iguales solo reconocía la pose de las fotos (0,89; las demás de 0,17 a 0,39) | Fotos variadas (con 9 reconoció entre 0,64 y 0,68). La app Android toma 10 fotos de una cámara del sistema, una por segundo, mientras la persona gira la cabeza, y `Admin.java` toma 8, una cada 2 s | Amir y Aaron |
| Windows: el almacén del controller y el `AIWorker` | En Windows `os.Remove` falla si otro hilo tiene el archivo abierto, y el error se ignoraba: quedaban checkpoints huérfanos (lo mostró `TestElTrainDeBLoEntrenaA`). El `AIWorker` no compiló con el g++ de Strawberry Perl, al que le falta `WSAPoll` | El almacén cuenta los lectores abiertos, borra al cerrar el último y deja una marca `.borrar` que `Abrir` termina tras una caída. Para el `AIWorker` hace falta MinGW-w64 reciente o Linux | Jose |

La columna «Quién» sigue el reparto de `docs/plan.md`. Cada fila sale de `docs/decisiones.md`, de los `LEEME.md` de los módulos o de
`bench/resultados/2026-12-17-wifi/LEEME.md`.



# Limitaciones y trabajo futuro

Lo que no se midió o no se probó, con su causa y lo que haría falta para cerrarlo.

**Mediciones**

- **Una sola red y una sola corrida por punto.** Todo lo medido es del 17 de diciembre, en WiFi y con 4 PCs; falta la corrida en LAN por cable (D-18 pide no mezclar
  redes y D-20 pide las dos). Cada punto de consenso, de inferencia y de cámaras es una corrida, sin repeticiones ni desviación; en consenso, VR tiene además una
  corrida de prueba descartada (`bench/resultados/2026-12-17-wifi/LEEME.md`). Haría falta repetir el banco en LAN y repetir cada punto.
- **Consenso.** El banco no se corrió con cámaras activas (D-20): sus corridas (12:31 a 13:02) no coinciden en el tiempo con las de cámaras (13:08 a 13:21); con cámaras emuladas la
  carga sobre el log fue de 70,5 `DETECTION` por segundo con c = 24 sin filtro. Los bytes por commit y la CPU y RAM de las instancias remotas están como `n/d`: `STATE_RESP` cuenta tramas y no bytes, y medir bytes exige un contador por
  tipo en `Counters` y `Conn` y subir la versión de `STATE_RESP` (`bench/consenso/LEEME.md`). El tiempo de reaplicar el log desde la entrada 1 con 1 000 000 de entradas (sin
  snapshots, D-34) no figura entre los resultados. Los p50 y p99 son de un generador de lazo cerrado (8 conexiones, ventana de 64, siempre en vuelo), es decir, del
  sistema saturado y no de un commit aislado, y el generador corrió en la PC1 con el `MainServer` 1.
- **Cámaras (D-31).** Se midió c = 3, 6, 12 y 24 sin filtro, y c = 3, 6 y 12 con filtro, siempre con 2 `AIWorker`: faltan c = 48, c = 24 con filtro, los 4 `AIWorker` y la
  falla de una instancia con el c más alto sin saturar. El tiempo de reasignación de las cámaras de una instancia caída solo se midió a mano, con VR, en `demo1`. El simulador compartió CPU con el nodo 1 y el
  nodo 4 fue una PC de reemplazo más lenta.
- **Inferencia y entrenamiento (D-20, D-32).** `inferencia.csv` solo tiene el modo de datos con 1, 2 y 3 workers, con lote 1 y 8; no hay filas del modo secuencial de 1 hilo, de 4
  workers ni del modo tensor. El entrenamiento secuencial frente al distribuido se midió en una sola PC (2 épocas por modo): ahí más workers no aceleran, porque comparten los
  mismos núcleos. No hay filas con 2 y 4 PCs, ni en LAN ni en WiFi, y las columnas de 25 y 80 épocas son proyecciones (`aicontroller-go/modelos/entrega/RESUMEN.md`).
- **Exactitud y detector.** La exactitud del modelo la midió Jose con `bench/exactitud-n` y no la reprodujimos. Los umbrales por tamaño de galería se eligieron con los mismos datos con
  que se miden, así que son algo optimistas; la primera prueba con una cámara web fue de una persona (D-38, `aicontroller-go/modelos/LEEME.md`). No hay en el repositorio una medición de exactitud ni de falsos
  positivos del detector con las cámaras y el fondo de la demo (D-35 la deja pendiente); con puntuación mínima 0,877 el detector halla el 69 % de las caras de WIDER FACE
  con 0,20 falsos positivos por imagen. Haría falta medir con más personas, con las cámaras de la demo y con consentimiento (D-21).

**Pruebas y plataformas**

- **Windows.** Las mediciones del 17 de diciembre corrieron en Fedora, CachyOS y Ubuntu: la PC de Windows prevista para el nodo 4 no tenía SSH a tiempo. Consta que la consola se probó en
  Windows con Git Bash (`consola/LEEME.md`) y que se corrigió el almacén del controller para Windows; el `AIWorker` no compiló con el g++ de Strawberry Perl (le falta `WSAPoll`). No hay
  resultados en Windows del detector (`detector.dll`), de las pruebas de Java, de la pasarela, del cliente web ni de `camara-web-cpp` (Media Foundation y WIC). Haría falta compilar con
  MinGW-w64 y correr las pruebas de cada módulo en esa PC.
- **Android.** Las pruebas automáticas del cliente (núcleo e integración contra `MainServer` real) corren en la JVM de una PC, y la sección «Cliente Android y cliente web» registra que la app
  nunca se ejecutó en un celular. El `LEEME.md` de la corrida `demo1` del 17 de diciembre habla de «altas desde Android», y el repositorio no dice con qué dispositivo (celular, emulador) ni con qué
  versión de Android se hicieron; mientras eso no se aclare, no se afirma que la app se probó en un celular real. Haría falta una prueba en un celular con detecciones reales y el alta de punta a punta.
  [[RELLENAR · Amir · aclarar de qué dispositivo salieron las altas de demo1 (celular, emulador u otro) y su versión de Android, y según eso corregir esta viñeta y el apartado «En un celular real» de la sección Android · bench/resultados/2026-12-17-wifi/LEEME.md §4 y el dispositivo usado]]
- **Cámaras del profesor.** No hay pruebas con ellas: su ruta HTTP y su resolución siguen sin confirmar (`docs/pendientes.md`). Las pruebas usaron cámaras web de laptops con
  `camara-web-cpp` y el simulador `bench/camara-sim`.

**Diseño**

- **Sin firmas.** Narwhal y HotStuff toleran solo caídas (D-22). Tendermint tiene la forma de un protocolo bizantino, pero sin firmas, y no hay prueba bizantina en este repositorio.
  Las entradas del log tampoco van firmadas, así que un nodo bizantino podría inventar una (`docs/arquitectura.md` §3). D-22 declara que no se requiere; un nodo bizantino de prueba para
  Tendermint costaría del orden de 100 líneas.
- **Membresía fija y sin snapshots.** N es fijo por configuración (D-12) y un nodo que reinicia reaplica el log desde la entrada 1 (D-34).
- **Subsistema de IA.** El `AIController` entrena un trabajo por vez y `MainServer` no puede cancelarlo; los checkpoints se reemplazan y modelos y datasets no se borran. El rol de detector
  centralizado (D-6) no se implementó, porque el contrato v1 no tiene mensajes para esa tarea; por eso no hay comparación entre detector central y detector en el borde
  (`aicontroller-go/LEEME.md`).

**Trabajo futuro, en este orden:** repetir las mediciones en LAN por cable y con repeticiones; completar el barrido de c (c = 48, 4 `AIWorker`, falla de una instancia); medir el entrenamiento
distribuido entre 2 y 4 PCs; medir bytes por commit y los recursos de las instancias remotas; la prueba completa en Windows; la exactitud con las cámaras de la demo; y, si hiciera falta
tolerar nodos bizantinos, firmas en las entradas y en los votos.



# Conclusiones

**Lo que se logró.** Un sistema de punta a punta que corrió en 4 PCs con cámaras web reales (la cámara 1 en la PC1 y la 2 en la PC3), altas de personas y detecciones confirmadas en el log (corrida `demo1`
del 17 de diciembre, `bench/resultados/2026-12-17-wifi/LEEME.md` §4). Cuando el líder murió con VR, el nodo 2 pasó a ser líder en menos de 1,8 s y la cámara que atendía el nodo 1 volvió a procesarse en el nodo 2 unos 3,5 s después
de la caída; al relanzarlo, el nodo 1 se reconstruyó desde su WAL y recuperó su cámara en 2 s, con el mismo hash en los 4 nodos. Los cuatro algoritmos de consenso van detrás de
la misma interfaz `ConsensusEngine`, se eligen al arrancar y, en las corridas del banco sin caída, el verificador dio OK (el mismo `hashHistorial` en las 4 instancias); en las de matar al líder los 3 nodos vivos coinciden, y el
verificador marca `sin-converger` solo porque el nodo muerto no responde (`bench/resultados/2026-12-17-wifi/LEEME.md`). Con
1 000 000 de `DETECTION` sintéticas, en WiFi y sin llegar al corte de 10 minutos, VR confirmó 14 501 por segundo (p50 33 ms, p99 72 ms), Tendermint 5 007, Narwhal 3 836 y
HotStuff 3 009. Al matar al líder con una carga de 200 000, el mayor silencio entre commits fue de 1 613 ms en VR, 1 755 en Tendermint, 1 150 en Narwhal y 3 757 en
HotStuff (una corrida de cada uno). La inferencia escala con los workers cuando el lote tapa la latencia de la red: de 909 a 1 995 recortes por segundo con 3 `AIWorker` y
lote 8 (2,2×). Con c cámaras emuladas y un muestreo de 3 frames por segundo por cámara, el sistema sostiene c = 12 con p99 de 397 ms sin filtro y se satura en c = 24 sin filtro (p99 de 2 359 ms). El
modelo oficial de embeddings acierta el 87,5 % de los pares de personas que no vio en el entrenamiento y usa el umbral 0,40 contra una galería de unas 10 personas (79,5 % de
identificación y 9,1 % de desconocidos aceptados); esa medición es de Jose y no la reprodujimos.

**Lo que queda abierto.** No hay corrida en LAN por cable ni medición en Windows; el barrido de cámaras no llegó a c = 48 ni a 4 `AIWorker`; el entrenamiento distribuido entre
varias PCs no se midió, y los pesos oficiales salen de PyTorch y no del entrenamiento del sistema; no hay medición de exactitud con las cámaras de la demo; y el consenso no se midió
en bytes por commit ni con cámaras activas. El detalle y la causa de cada punto están en «Limitaciones y trabajo futuro». Las condiciones de las mediciones (el nodo 4 en una PC de
reemplazo más lenta y el simulador de cámaras compartiendo CPU con el nodo 1) están en «Problemas encontrados y decisiones».

**Lo que aprendimos.** El algoritmo más simple fue también el más rápido en esta red: el motor de VR tiene 613 líneas frente a 649 de Tendermint, 767 de Narwhal y 888 de HotStuff
(`bench/resultados/2026-12-17-wifi/consenso/lineas-codigo.csv`), y confirma más entradas por segundo que los otros tres. Ninguno de los cuatro tiene firmas ni prueba bizantina en esta
implementación (D-22). Los contratos congelados (D-37), con ejemplos en hexadecimal copiados a las pruebas de cada módulo, fueron la base común de Java, Rust, Go, C++ y JavaScript, y la
corrida de 4 PCs los ejercitó juntos. Y un resultado vale lo que vale su herramienta: el 17 de diciembre una herramienta de resumen marcó mal un punto de saturación, otra no mide bytes
por commit y una corrida reutilizó el WAL de otra; por eso las cifras de este resumen y de estas conclusiones se recalcularon de los CSV crudos, y lo que no se pudo medir se informa
como `n/d`.

# Fuentes

## Código y material de clase reutilizado (D-25)

| Origen | Qué se tomó | Dónde está |
| --- | --- | --- |
| `pc4-cocurrentes` (Dog Messenger), `LP1-java/.../dog/` | trama (`wire`), configuración, consenso (VR y Tendermint), nodo (WAL, red de pares, almacén de trozos, puerto de clientes), pasarela web, SDK de cliente, `build.sh` | `mainserver-java/` (p. ej. `mainserver/node/Main.java`, «adaptado del nodo Java de Dog Messenger»), `cliente-web/` (`js/transporte.js`, misma API que el SDK del navegador de Dog), `cliente-android/` (`CanalArchivos`, adaptado del `FileClient` de Dog) |
| `pc4-cocurrentes`, `despliegue/` y `bench/` | `arrancar.sh`, `PruebaRed.java`, `abrir-puertos.ps1`, `HumoUnaPc.java` y el banco de pruebas | `despliegue/`, `bench/` |
| `open-ai-cubes`, `src/cc4p1/nn` y `train` | framework de redes como referencia y para las pruebas golden: `Matriz`, `MatOps`, `Model`, `SoftmaxCrossEntropy`, `SGD`, formato CUBW | `aiworker-cpp/red/` (portado a C++: `matriz.hpp`, `ops.hpp`, `capas.hpp`, `modelo.hpp`, `pesos.hpp`) y `detector-rust/referencia/clase/cc4p1/nn/MatOps.java` (copia con cambios solo de velocidad) |
| `open-ai-cubes`, `nodo-cpp/` y `net/Protocol` | convoluciones en C++ con hilos (el patrón `forEachRange`) y la correlación por `reqId` | `aiworker-cpp/red/hilos.hpp`, `aicontroller-go/` y `aiworker-cpp/` |
| Nuevo en este proyecto | Narwhal con orden Bullshark y HotStuff básico, máquina de estados y su regla de dueño de cámara, módulo de cámaras y reconocimiento, detector de rostros en Rust (`detector-rust/`), `AIController` en Go, `camara-web-cpp/`, `bench/barrido`, `bench/ia`, `bench/exactitud-n`, `bench/encuadre`, `consola/`, cliente Android propio (visor, registros y altas) y panel de administración web | `docs/arquitectura.md` §2.2, columna «Origen» (`nuevo`), y `docs/plan.md` |

Las columnas de origen salen de `AGENTS.md` y de `docs/arquitectura.md` §2.2; la procedencia concreta en el código se verificó con las menciones en comentarios de `aiworker-cpp/red/`,
`detector-rust/referencia/clase/`, `cliente-android/nucleo/` y `mainserver-java/`. Los repositorios `pc4-cocurrentes` y `open-ai-cubes` no están en este repositorio, así que no se pudo medir qué
proporción de cada módulo es copia y qué proporción es nueva.



## Datos

Ningún dataset entra al repositorio ni al zip: la licencia de ambos es solo para investigación no comercial y cada integrante los descarga (D-33). En el repositorio van únicamente los
pesos derivados (`aicontroller-go/modelos/LEEME.md`) y los programas que preparan los datos.

- **CelebA (versión alineada, con identidades).** Liu, Z., Luo, P., Wang, X. y Tang, X., «Deep Learning Face Attributes in the Wild», ICCV 2015 (cita estándar del dataset; el repositorio solo
  registra el nombre, D-33). Se obtuvo de la réplica `flwrlabs/celeba`, con 202 599 fotos y 10 177 identidades, porque el Drive oficial agotó su cuota; los números de identidad de la réplica
  son otros, así que los CUBS no salen byte a byte iguales a los del original (`aicontroller-go/modelos/entrega/RESUMEN.md`). Se usó para la red de embeddings, así:
  - Cada foto alineada pasa por el detector de producción y se usa su recorte de 64×64 en gris, el mismo que la red recibe de las cámaras; las fotos sin cara detectada se descartan (D-33).
  - Entrenamiento del modelo oficial (D-38): 5 000 identidades × 20 fotos = 100 000 muestras, de un CelebA que el programa de preparación reporta como 9 777 identidades y 196 169 fotos
    (`detalles.zip`, `dataset-5000/resumen.txt`, del paquete de Jose); no se incluyen los integrantes del equipo (se dan de alta en la galería en el momento). SHA-256 del CUBS de entrenamiento:
    `96d1951bcd5037ddb65adea585765bbf07827dbe230b3215262634c30814d163`.
  - Entrenamiento del modelo de 1 000 identidades (D-33, comparación): 1 000 identidades × 20 fotos = 20 000 muestras; SHA-256 `147daca5336f932b5a332e0d937819cf0cb581f09049de29f17ec43ea2b2a48a`.
    `RESUMEN.md` cita este hash junto al modelo oficial, que se entrenó con el CUBS de 5 000 identidades; el de arriba es el correcto para el oficial.
  - Validación y umbral: 200 identidades distintas × 10 fotos (2 000 muestras), con 3 000 pares de la misma persona y 3 000 de personas distintas; SHA-256 del CUBS de validación
    `472bd63e09a6fc2e1d6d58b0a6c1c18dd9511fb6bde3b83925c3d0fee4c07e16`. Según `RESUMEN.md`, son «200 identidades que ninguna red vio»; lo asegura quien armó los conjuntos (Jose) y no lo comprobamos de nuevo.
- **WIDER FACE.** Yang, S., Luo, P., Loy, C. C. y Tang, X., «WIDER FACE: A Face Detection Benchmark», CVPR 2016 (cita estándar; el repositorio solo registra el nombre). Se usó el conjunto
  de entrenamiento para el detector, con las reglas de D-33: positivos de caras de al menos 24 px de alto sin desenfoque fuerte, oclusión fuerte ni marca de inválida, recortados como un
  cuadrado de 1,2 veces la caja y reducidos a 24×24 en gris (hasta 30 000, según D-33); negativos al azar de las mismas imágenes con IoU menor que 0,3 con toda cara (3 por positivo),
  fondos de nuestras cámaras sin personas y dos rondas de minería de falsos positivos (`detector-rust/ALGORITMO.md` §9 y §10). La evaluación del detector (0,877 → 69 % de las caras con 0,20
  falsos positivos por imagen) usa 500 imágenes del conjunto de validación escaladas a 640×480, con 1 a 5 caras. El repositorio no guarda cuántos positivos y negativos entraron en la
  corrida del 13 de diciembre. El repositorio no conserva la salida de esa corrida, así que no se citan los conteos de positivos, negativos y fondos propios ni la versión de WIDER FACE.
- **Secuencias de las cámaras.** Las secuencias de video para las cámaras emuladas se grabaron con cámaras web a personas del equipo, con su consentimiento (D-21); no se publican y no están
  en el repositorio. No se usan fotos de CelebA en las secuencias (D-33).

## Bibliografía de los algoritmos

Los autores, el año y el algoritmo que se sigue salen de `docs/narwhal.md`, `docs/hotstuff.md` y de los comentarios de `VrEngine.java` y `TendermintEngine.java`; los títulos y los lugares de
publicación completos son los de las referencias estándar y no constan en el repositorio.

1. Liskov, B. y Cowling, J. (2012). *Viewstamped Replication Revisited*. MIT-CSAIL-TR-2012-021. Motor `VrEngine`.
2. Buchman, E., Kwon, J. y Milosevic, Z. (2018). *The latest gossip on BFT consensus*. arXiv:1807.04938. Algoritmo 1; motor `TendermintEngine`, sin firmas.
3. Danezis, G., Kokoris-Kogias, L., Sonnino, A. y Spiegelman, A. (2022). *Narwhal and Tusk: A DAG-based Mempool and Efficient BFT Consensus*. EuroSys 2022. Capa de difusión de `NarwhalEngine`
   (`docs/narwhal.md` los cita como «Danezis et al.»); sin la moneda aleatoria de Tusk (D-5).
4. Spiegelman, A., Giridharan, N., Sonnino, A. y Kokoris-Kogias, L. (2022). *Bullshark: DAG BFT Protocols Made Practical*. ACM CCS 2022. Regla de orden de `NarwhalEngine`, solo el modo estable parcialmente síncrono
   (`docs/narwhal.md` §5.4).
5. Yin, M., Malkhi, D., Reiter, M. K., Gueta, G. G. y Abraham, I. (2019). *HotStuff: BFT Consensus in the Lens of Blockchain*, como lo titula `docs/hotstuff.md`; la versión de PODC 2019 se titula
   *HotStuff: BFT Consensus with Linearity and Responsiveness*. HotStuff básico, algoritmo 2; motor `HotStuffEngine`.

Los comentarios de `VrEngine.java` y de `TendermintEngine.java` remiten a `docs/vr.md` y `docs/tendermint.md`, que no están en `docs/` ni aparecen en el historial de git de este repositorio; la referencia de esos dos algoritmos
es, por tanto, la del propio código y la de los artículos de arriba.

[[RELLENAR · Jarem · confirmar los títulos y lugares de publicación de estas cinco referencias contra los artículos que usó, y de dónde salen docs/vr.md y docs/tendermint.md, que el código cita y no están en el repositorio · los artículos originales y la rama o carpeta donde estuvieron esos documentos]]

# Anexo A: cómo se compila y se prueba cada módulo

| Módulo | Comando | Verificado el 17 dic de 2026 |
| --- | --- | --- |
| `cliente-android/` | `./build.sh test` y `./build.sh integracion` | núcleo: 50 casos, todos bien; integración contra MainServer real: 15 de 15 casos con cada algoritmo, 61 casos en total (ver la sección Android) |
| `bench/exactitud-n/` | `./compilar.sh pruebas` | 59 pruebas, 0 fallidas |
| `aicontroller-go/` | `go vet ./...` y `go test ./...` | todos los paquetes en ok |
| `aiworker-cpp/` | `./compilar.sh pruebas` | `pruebas_nodo`: 6 aprobadas; `pruebas_red` en `double`: 11 aprobadas y 2 omitidas por falta de los archivos golden de `open-ai-cubes` (la de `float` no la anoté) |
| `mainserver-java/` | `./build.sh` compila con `javac --release 17`; `./build.sh test` corre las 7 suites (`DetectorTests` necesita `DETECTOR_LIB=<ruta de libdetector.so o detector.dll>`, con `detector-rust/` compilado antes). En Windows, el mismo `build.sh` en Git Bash (ya cambia el separador del classpath, pero no se ha corrido allí) y `correr.bat` para arrancar una instancia | Las 7 suites, todo bien: `AllTests` 9, `NodoTests` 38, `PasarelaTests` 19, `CamarasTests` 17, `DetectorTests` 6, `IaTests` 11 y `ReconocimientoTests` 10 (110 pruebas, 0 fallidas). Se corrieron con los mismos comandos `javac` y `java` de `build.sh test` pero con la salida en una carpeta temporal, para no pisar `build/` de otros procesos |
| `detector-rust/` | `./compilar.sh test` | 29 pruebas de Rust, 7 casos golden con 0 px de diferencia, prueba de la API C y `PruebaJni` bajo `-Xcheck:jni`, todo bien en Linux; en Windows no se ha corrido |
| `cliente-web/` | `cd cliente-web && node --test` (Node 22 o más nuevo, sin paquetes). Integración contra el clúster real, tras `cd mainserver-java && ./build.sh`: `node pruebas/integracion.mjs [--nodo-inicial 1] [--algoritmo vr]` (también `tendermint`) | `node --test` con Node 26.15: 91 pruebas, 91 bien. `node pruebas/integracion.mjs` con VR (4 nodos y pasarela, se mata la instancia del vigilante): «TODO CORRECTO», índices 1 a 17 aplicados cada uno una vez |
| `consola/` | `cd consola && ./compilar.sh test` (en Windows, `compilar.bat` o Git Bash); necesita Java 17 o más nuevo | 32 pruebas bien, 0 con falla |
| `bench/consenso/` | `./compilar.sh pruebas` (JDK 17; en Windows `compilar.bat`) | 41 pruebas bien, 0 mal |
| `bench/barrido/` | `./compilar.sh pruebas` (usa las clases de `mainserver-java/src/main/java` por `-sourcepath`; no necesita clúster) | 4 pasaron, 0 fallaron |
| `bench/ia/` | `./compilar.sh pruebas` (compila `build/bancoia`, corre `go vet .` y `go test .`, sin descargar nada) | `go vet` sin avisos; `go test`: `ok bancoia` |
| `bench/encuadre/` | `./compilar.sh pruebas` (usa las clases de `mainserver-java`; no necesita la biblioteca del detector) | `PruebasEncuadre: bien` (el programa no imprime cuántas pruebas son) |
| `bench/camara-sim/` | `./compilar.sh` (JDK 17; no tiene pruebas propias) | compila sin avisos |
| `camara-web-cpp/` | `./compilar.sh pruebas` (g++ con `-std=c++17`; Linux con V4L2; no necesita cámara). En Windows, `compilar.bat` o MSYS2/MinGW con Media Foundation y WIC | 8 pasaron, 0 fallaron |

Las filas de `mainserver-java/`, `cliente-web/`, `consola/`, `bench/` y `camara-web-cpp/` se corrieron el 17 de diciembre en la PC3 (CachyOS, Linux) y se copió el resultado tal como salió; ninguna se
corrió en Windows. Para correr en Windows hace falta Java 17 o más nuevo y Git Bash para los `.sh`; `compilar.bat` de cada módulo es el equivalente donde existe, y `mainserver-java/` no tiene `.bat` de
compilación (solo `correr.bat`).
