# Decisiones de diseño

Registro de lo acordado el 6 de dic de 2026 frente al enunciado (`Final262_cc4P1-v07.pdf`). Cada decisión tiene
un id estable (D-n) para citarla desde el código y otros documentos. Las decisiones abiertas están en
`pendientes.md`; una decisión marcada **provisional** puede cambiar cuando se resuelva el pendiente que cita.

## D-1. Dos subsistemas que interactúan y no se tocan

`Sistema = ConsensusSubsystem ↔ AISubsystem`. Sin estado compartido, sin archivos compartidos, una sola interfaz
de mensajes (`interfaces.md` §2). Clientes y cámaras solo hablan con `ConsensusSubsystem`.

- Por qué: cada subsistema se prueba por separado (el de IA con un cliente falso que envía recortes; el de
  consenso con un subsistema de IA simulado). Las caídas de uno no corrompen al otro.

## D-2. El servidor de testeo vive dentro de cada nodo de consenso (`MainServer`)

Cada `MainServer` es un nodo del módulo de consenso **y** atiende cámaras, procesa frames y propone las
detecciones. Corresponde al "nodo" de la figura de la página 4 del enunciado (módulo de consenso, log, máquina de
estados y "Trabajador").

- Descartado: testeo como cliente del clúster (A) y testeo como proceso separado por PC. Ambos funcionan, pero el
  enunciado pide Raft en el testeo "para garantizar si un nodo falla, los demás continúen", y con D-2 las propias
  réplicas se reparten las cámaras por consenso (D-12).
- El enunciado presenta el servidor de testeo como entidad aparte y la figura lo dibuja del lado de los clientes
  del módulo de consenso; esta fusión es una interpretación nuestra (`pendientes.md` P-4).

## D-3. Lo único que se consensúa es el orden del log

Ver `arquitectura.md` §3. Frames, cálculos de la CNN, imágenes y pesos no pasan por consenso: son efímeros, se
recalculan o se identifican por su hash y basta replicarlos en quórum. Coordinación que sí necesita consenso:
asignación de cámaras, versión de modelo vigente, catálogo y galería de personas, y el registro de detecciones
(una sola vez, en orden, duradero).

## D-4. Un lenguaje por módulo

| Módulo | Lenguaje |
| --- | --- |
| `MainServer` | Java 8 o superior (el detector se enlaza por JNI, D-6) |
| Detector (biblioteca dinámica) | Rust, solo `std` |
| `AIController` | Go, solo biblioteca estándar |
| `AIWorker` | C++, sin bibliotecas externas |
| Cliente web | JavaScript del navegador |
| Cliente Android | Java (SDK de Android) |

- Objetivo: no escribir el mismo módulo en varios lenguajes.
- Confirmado el 7 dic: es válido repartir los lenguajes a lo largo del sistema. No hace falta implementar un mismo
  nodo (por ejemplo, el de consenso) en varios lenguajes. Se descarta el plan B de usar los nodos Go, JS y Rust de
  Dog Messenger.
- El entrenamiento no está obligado a ser Java: el enunciado dice que "puede estar en el lenguaje de
  programación que decida".

## D-5. Algoritmos de consenso

El enunciado exige Raft para el testeo, un algoritmo de cada grupo (CFT: Multi-Paxos, Zab o VR; BFT: PBFT,
HotStuff o Tendermint; DAG: Hashgraph, Narwhal o Bullshark) y, por ser más de 3 integrantes, otro algoritmo de
la lista. Narwhal solo es una capa de difusión de datos: necesita un ordenador encima (Bullshark), por eso se
propone el par.

| Familia | Algoritmo | Estado |
| --- | --- | --- |
| Obligatorio | Raft | Reutilizado de Dog (Java) |
| CFT | Viewstamped Replication | Reutilizado de Dog (Java); aprobado por el profesor para Dog |
| BFT | Tendermint | Reutilizado de Dog (Java); aprobado por el profesor para Dog |
| DAG | `PENDIENTE` (P-2). Propuesta: Narwhal con ordenamiento tipo Bullshark simplificado | Nuevo, en Java |
| Extra (grupo de 4) | `PENDIENTE` (P-3). Propuesta: HotStuff, reutiliza piezas de Tendermint | Nuevo, en Java |

Todos detrás de `ConsensusEngine` (`start`, `propose`, `onCommit` en orden y sin huecos, `state`, `close`). El
algoritmo se elige al arrancar con `--algorithm` y es el mismo en todas las instancias de una corrida.

## D-6. Detección en el borde, dentro del proceso `MainServer`, por FFI

- El detector corre en cada `MainServer`, no en el subsistema de IA: al subsistema de IA solo viajan recortes de
  ~4 KB de frames con caras, en lugar de cada JPEG completo dos veces (ida al controller y del controller al
  worker). Reduce latencia y tráfico, sobre todo en WiFi.
- Se escribe una vez en Rust como `cdylib` y Java lo carga en proceso por **JNI** (funciona desde Java 8). Las
  funciones `Java_…` y los tipos de JNI se declaran a mano en Rust, sin crates.
- **Java decodifica el JPEG** (`javax.imageio`) y pasa píxeles en gris: Rust no necesita decodificador.
- El detector es un artefacto estático: `MainServer` lo obtiene del `AIController` al arrancar (`GET_MODEL`) y
  lo usa localmente.
- Riesgos aceptados: un fallo nativo tumba el proceso entero (consenso incluido); compilar `.so` y `.dll`.
  Mitigación: Rust seguro, sin `unsafe` fuera de la frontera FFI, y pruebas contra el golden de Java.
- Descartados: detector en el subsistema de IA (latencia y tráfico); dos procesos por PC unidos por loopback
  (era la opción recomendada por aislamiento, pero el equipo eligió un solo proceso).
- Modo de comparación opcional para el informe: detector centralizado en un worker frente a detector en el borde.

## D-7. Detector: CNN propia, totalmente convolucional

Clasificador cara/no cara sobre recortes chicos, convertido a totalmente convolucional (la capa densa pasa a ser
una convolución equivalente): una pasada sobre el frame da un mapa de puntuaciones; 2–3 escalas; NMS. Sin
regresión de cajas. Sin OpenCV.

## D-8. Distribución del cómputo: datos entre workers, hilos dentro, pipeline en el sistema

- Se reemplaza el paralelismo de tensor con barrera por capa del parcial: para video, la red pesa más que el
  cálculo (CNN chica), la barrera espera al nodo más lento y una falla frena la imagen en curso.
- Cada worker tiene la red completa. La unidad de trabajo es un recorte (inferencia) o un sublote
  (entrenamiento). Throughput casi lineal con más workers; la latencia por recorte no baja (medir ambas).
- Los micro chunks del parcial pasan a ser el paralelismo con hilos dentro del worker.
- El enunciado del final no menciona "Open AI Cubes", micro chunks, bloques ni capas: la estrategia es libre.
  Supuesto del equipo: no hay problema con distribuir por datos.
- Se conserva `--modo tensor` para la comparación del benchmark. Opcional: modo pipeline por capas.

## D-9. `AIController` con estado, replicado sin consenso

- Estado blando (se reconstruye): despachador asíncrono, tabla de pendientes con ids internos (dos `MainServer`
  pueden usar el mismo `reqId`), registro de workers con su rol y versión cargada.
- Estado duradero (disco): modelos versionados, trabajos de entrenamiento con checkpoint por época, dataset.
- Todo lo duradero es **inmutable y direccionado por SHA-256**: replicar entre los dos controllers es "pedir al
  otro los blobs que faltan". Sin consenso.
- Lo único mutable, la versión vigente, se ordena sin coordinar: el id de un trabajo de entrenamiento es el
  índice en el log de la entrada que lo pidió; duplicados se descartan; rige el id mayor.
- Dos controllers activos a la vez; los workers se registran en ambos; `MainServer` conoce los dos y reintenta
  en el otro si uno no responde.
- Asíncrono: recibe, despacha a un worker con crédito libre y se libera; reenvía la respuesta al llegar.
  Contrapresión con colas acotadas y respuesta `BUSY`.

## D-10. Reconocimiento por embeddings

- Se entrena un clasificador con softmax sobre un dataset de muchas identidades (cientos, varias fotos cada una;
  incluir a las personas del grupo). Luego se quita la capa softmax: la salida de la capa densa de 128 (sin
  ReLU, normalizada a longitud 1) es el embedding. No se usa el vector del flatten.
- Galería: un prototipo por persona (promedio normalizado de los embeddings de sus 5–10 fotos de alta).
  Variante si fallan los perfiles: guardar todos los vectores y comparar contra el más cercano.
- Reconocer = similitud coseno contra la galería; la mejor sobre el umbral gana; si no, desconocido.
- El umbral se calibra con pares de verificación de personas no vistas en el entrenamiento.
- Dar de alta a alguien no requiere reentrenar.
- Frente al enunciado: "entrenar con un grupo n de personas" es el entrenamiento distribuido de la red; "incluir
  más personas nuevas" es el alta. La n evaluada es el tamaño de la galería; medir exactitud contra n.
- Ubicación de la galería: `PENDIENTE` (P-6); recomendado en el log (`PERSON_ADD` con prototipo).

## D-11. Cambio de versión del modelo: atómico, en el log

Se descartó bloquear el controller hasta terminar de entrenar: entrenar tarda minutos y detendría todas las
cámaras. El cambio es atómico y **ocurre en el log**, no en el controller:

1. Cada `EMBED` indica **explícitamente** la versión de modelo que quiere: la vigente según la máquina de estados
   de quien pide. El `AIController` no tiene una "versión global": atiende cualquier versión que sus workers
   tengan cargada.
2. Mientras se entrena, la inferencia sigue con la versión vigente en los workers no reservados.
3. Al terminar (`MODEL_READY`), el controller ordena a los workers cargar la versión nueva junto a la vieja
   (`W_LOAD`).
4. `MainServer` recalcula la galería: pide `EMBED` de los recortes de alta guardados en el almacén, con la versión
   nueva (los embeddings de una versión no sirven en otra).
5. `MainServer` propone una sola entrada `MODEL_ACTIVE(versión, galería recalculada)`. Desde ese índice del log,
   todas las instancias piden la versión nueva y comparan con la galería nueva. Pausa nula.
6. El controller descarga la versión vieja (`W_UNLOAD`) cuando nadie la pidió durante un plazo.

Cada `DETECTION` registra la versión de modelo con la que se hizo. Con embeddings (D-10), el reentrenamiento es
ocasional: dar de alta a alguien no lo requiere.

## D-12. Asignación de cámaras: módulo N con vivas del log

`dueño(c) = primera instancia viva en c mod N, c+1 mod N, …`, con N = número de instancias configuradas en el
clúster (membresía fija). Un N mayor que las instancias reales concentra cámaras en una misma instancia. Vivas
según `INSTANCE_DOWN`/`INSTANCE_UP` en el log, nunca según la vista local. Se distingue la caída del nodo de la
caída de su módulo de cámaras (D-26).

## D-13. Backpropagation portada a C++

Los workers C++ calculan gradientes. Validación obligatoria contra el framework Java (`open-ai-cubes`): mismos
pesos y lote, comparar gradientes con tolerancia (Java usa `double`, el formato de pesos `float32`); diferencias
finitas como en `TestGradAccum`.

## D-14. Frames e imágenes

- Cámaras a 640×480 o menos; muestreo de 2 a 5 frames por segundo; cola corta que descarta frames viejos.
- Se guarda el JPEG del frame en el almacén; `DETECTION` lleva su hash y las cajas. Los clientes recortan la
  miniatura de cada cara.

## D-15. Filtro temporal e idempotencia

- Un evento por (cámara, persona); silencio durante T segundos mientras siga a la vista (T configurable).
- **Modo de prueba sin filtro** (7 dic): una opción de configuración desactiva el filtro temporal y la confirmación
  por varios frames, de modo que cada rostro detectado en cada frame muestreado produce una `DETECTION`. Sirve para
  el requisito "evaluar enfoque cámaras que constantemente estén identificando objetos, para evaluar desempeño del
  algoritmo de consenso": con el filtro normal la carga sobre el log es casi nula. Solo para mediciones; la demo y
  el uso normal van con el filtro activo. La idempotencia no cambia: cada `DETECTION` sigue llevando su clave.
- Cada `DETECTION` lleva una clave de idempotencia (instancia + secuencia creciente); la máquina de estados
  ignora repetidos, como `senderId + seq` en Dog.

## D-16. Clientes

Tres papeles: vigilante (lee), registros (escribe `MANUAL_ENTRY`, uno por uno o en masa), alta (sube fotos y
emite el alta). App Android en Java, por socket directo al puerto de clientes de `MainServer`, con la lista de
direcciones de las instancias y redirección (como Dog); alta con la cámara del celular por intent del sistema.
Cliente web por la pasarela. Sin AndroidX ni bibliotecas.

## D-17. Consola y agentes de despliegue: herramienta, no sistema

- Agente Java por PC que lanza solo roles de una lista blanca (`ProcessBuilder`); comandos `START`, `KILL`
  (abrupto: `destroyForcibly`), `STOP`, `RESTART`, `STATUS`, `LOGS`.
- Consola central: tabla de procesos, líder actual (`STATE_REQ`), "matar líder" en un clic, arranque ordenado,
  línea de tiempo en CSV (caída, nuevo líder, primer commit) para medir recuperación, modo línea de comandos para
  benchmarks desatendidos.
- Los agentes se conectan a la consola, que corre en una de las PCs de la LAN (por defecto PC1).
- El sistema no depende de la consola; los scripts manuales siguen sirviendo.
- No es parte del sistema: `consola/` no entra al zip.

## D-18. Sin nube ni Tailscale

Por ahora no se usan. Desarrollo, pruebas, demo y mediciones: en LAN y WiFi propias sin internet. Cada medición
anota la red; no mezclar redes en la tabla comparativa.

## D-19. Despliegue

Ver `arquitectura.md` §10. Casi todas las laptops tienen Linux; al menos una con Windows. Todos los lenguajes se
prueban en ambos SO. Relojes sincronizados con NTP local (PC1) o a mano, documentando el desfase.

## D-20. Benchmark

- Transacción: **una `DETECTION` sintética de tamaño fijo, propuesta, confirmada y aplicada** (pasada completa
  por el consenso). No pasa por la IA, para aislar el consenso. El recorrido de punta a punta (frame → detección →
  embedding → commit) se mide aparte.
- Cargas 1 000, 10 000, 100 000, 1 000 000; se corta lo que pase de 10 minutos y se documenta.
- Carga cortada (7 dic): se reporta el **throughput parcial** (transacciones confirmadas ÷ tiempo transcurrido
  hasta el corte) y la **proyección del tiempo para la carga completa** (carga total ÷ throughput parcial). En la
  tabla, la proyección se marca como estimada, no medida.
- Métricas: throughput, latencia p50 y p99, mensajes y bytes por commit, CPU y RAM, tiempo de recuperación tras
  matar al líder o a un nodo, líneas de código por algoritmo respecto de Raft.
- Escenarios: LAN por cable sin cámaras (aísla el consenso), WiFi, con cámaras activas y con cámaras activas en el
  modo de prueba sin filtro (D-15).
- Inferencia: frames por segundo y latencia contra número de workers, modos secuencial, paralelo, tensor y datos.

## D-21. Datos personales

Fotos de compañeros solo con su consentimiento; no se suben a servicios externos; se borran al terminar.

## D-22. Nodo bizantino: no se requiere

No es necesario. Si se quisiera, es barato: un flag que hace que un nodo envíe votos contradictorios a distintos
pares en Tendermint (del orden de 100 líneas), aislado del camino normal del código.

## D-23. Validación externa en PyTorch

Las arquitecturas de las dos redes y un umbral de referencia se validan con PyTorch. Es un experimento externo:
no es parte del sistema, no está en el repo ni en el zip. Como el sistema entrena con su propio código, el
umbral de PyTorch es solo una referencia; el umbral final se mide con los pesos del modelo real y unos pares de
verificación.

## D-24. Dataset e identidades

- La red de embeddings se entrena con un dataset público de caras (muchas identidades, para aprender a
  distinguir caras en general).
- La galería son las personas definidas por el equipo (los integrantes). Como dar de alta no cuesta, se suman
  compañeros para que la n evaluada sea mayor.

## D-25. Código de clase

"Tomar como base las explicaciones y el código de clase" se refiere a los entregables anteriores:
`open-ai-cubes` y `pc4-cocurrentes`.

## D-26. Fallas del módulo de cámaras

El módulo corre en el mismo proceso que el nodo. Tres casos:

1. Excepciones (cámara que corta la conexión, JPEG corrupto): `try`/`catch`, reconexión con espera creciente.
2. Bloqueos sin excepción (un `read()` que nunca vuelve): `setSoTimeout` en todos los sockets y un hilo vigilante
   que revisa la hora del último frame procesado por cámara y reinicia el hilo que se pase del plazo.
3. Caída del código nativo del detector: tumba el proceso entero. La detectan los otros nodos (sin latidos de
   consenso) y proponen `INSTANCE_DOWN`.

"La cámara no responde" (se marca la cámara fuera de línea) es distinto de "mi módulo falló".

## D-27. Video vertical

El video vertical de aproximadamente un minuto es un entregable aparte; no tiene que ver con el repositorio.

## D-28. Cámaras: las del profesor y las cámaras web de las laptops (7 dic)

- El profesor trae sus cámaras IP para la demostración.
- Además, el sistema debe poder usar las cámaras web de las laptops del equipo. Cuenta para el mínimo de 3 cámaras
  y para las pruebas sin las cámaras del profesor.
- Para `MainServer` toda cámara es una URL de video. Cómo se expone una cámara web como URL y qué protocolo usan
  las cámaras del profesor sigue abierto (`pendientes.md` P-19).

## D-29. Monitor de video obligatorio (7 dic)

El monitor de video (frames de cada cámara con las cajas y los nombres reconocidos, como en las figuras de las
págs. 3 y 4 del enunciado) es **obligatorio**: es parte del servidor de testeo, no un extra. Entra en la lista de
la demostración. Lo que muestra el monitor del log y si los monitores son locales o remotos sigue en P-16.

## D-30. Criterio de aceptación del cliente vigilante (7 dic)

Android y web, igual a la tabla de la pág. 3 del enunciado:

1. Una fila por detección confirmada, en vivo: miniatura del rostro, nombre (o "desconocido"), cámara, fecha y hora
   de la captura.
2. **Al hacer clic** en una fila se abre el frame completo ampliado con la caja del rostro marcada.
3. Si la instancia conectada deja de responder, el cliente sigue con otra sin perder ni repetir filas.

## D-31. Emulación de n cámaras y benchmark de escalabilidad en c (7 dic)

Responde al requisito "Escalabilidad, para un número 'c' de cámaras". No hay c cámaras físicas, así que se emulan.

- **Emulador:** `bench/camara-sim` (ya existe). Con `--camaras k` levanta k cámaras MJPEG en puertos consecutivos y
  sirve en bucle una secuencia de JPEG a los fps fijados. Varias PCs pueden correr un emulador cada una para
  sumar c = Σk.
- **Secuencias:** grabadas con la cámara web (D-28) a personas del equipo con su consentimiento (D-21), con 1 a 3
  rostros por frame y tramos sin nadie. Una secuencia por cámara emulada (se rotan) para que los frames no sean
  idénticos. No se usan fotos de CelebA en las secuencias (licencia, P-11).
- **Dónde corre:** el emulador en una PC distinta de las instancias medidas, o se anota que comparten CPU.
  El módulo de cámaras no distingue una cámara emulada de una real: es la misma URL (D-28).
- **Barrido:** c = 3, 6, 12, 24, 48 y luego duplicando hasta que el sistema se sature. Las cámaras se reparten
  entre las 4 instancias por D-12. Cada punto se corre con el filtro activo y en el modo sin filtro (D-15), y con
  2 y 4 `AIWorker`.
- **Métricas por punto:** frames procesados por segundo por cámara frente al muestreo objetivo (D-14), frames
  descartados por la cola, latencia frame → commit (p50 y p99), detecciones por segundo al log, CPU y RAM por
  instancia y por worker. **Punto de saturación:** primer c en el que los frames procesados por cámara caen por
  debajo del 90 % del muestreo objetivo o la p99 supera 2 s.
- **Fallas a escala:** con el c más alto sin saturar, matar una instancia y medir el tiempo hasta que sus cámaras
  vuelven a procesar frames en otra.

## D-32. Comparación del entrenamiento: secuencial frente a distribuido, según el despliegue (7 dic)

Responde a "secuencial y también en paralelo distribuido… para optimizar el proceso de entrenamiento".

| Configuración | Workers | PCs |
| --- | --- | --- |
| Secuencial | 1 worker, 1 hilo | 1 |
| Paralelo en una PC | 1 worker con todos los hilos; luego 2 y 4 workers | 1 |
| Distribuido | 1 worker por PC | 2 y 4 |
| Distribuido completo | todos los workers del despliegue base (§10 de `arquitectura.md`) | 4 |

- Mismo modelo, mismos pesos iniciales, mismo dataset y mismo tamaño de lote global en todas las filas.
- Métricas: tiempo por época, aceleración y eficiencia frente al secuencial, bytes de gradientes por paso,
  tiempo de espera de la barrera por paso, y exactitud de verificación al final (debe ser equivalente; si no lo
  es, se explica).
- Se repite en LAN por cable y en WiFi (D-18: no se mezclan redes en una tabla).
- La misma tabla de despliegues se usa para la inferencia (D-20: frames por segundo contra número de workers).
