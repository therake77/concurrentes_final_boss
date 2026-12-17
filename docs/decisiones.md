# Decisiones de diseño

Registro de lo acordado el 6 de dic de 2026 frente al enunciado (`Final262_cc4P1-v07.pdf`). Cada decisión tiene
un id estable (D-n) para citarla desde el código y otros documentos. Las decisiones abiertas están en
`pendientes.md`; una decisión marcada **provisional** puede cambiar cuando se resuelva el pendiente que cita.

## D-1. Dos subsistemas que interactúan y no se tocan

`Sistema = ConsensusSubsystem ↔ AISubsystem`. Sin estado compartido, sin archivos compartidos, una sola interfaz
de mensajes (`interfaces.md` §3). Clientes y cámaras solo hablan con `ConsensusSubsystem`.

- Por qué: cada subsistema se prueba por separado (el de IA con un cliente falso que envía recortes; el de
  consenso con un subsistema de IA simulado). Las caídas de uno no corrompen al otro.

## D-2. El servidor de testeo vive dentro de cada nodo de consenso (`MainServer`)

Cada `MainServer` es un nodo del módulo de consenso **y** atiende cámaras, procesa frames y propone las
detecciones. Corresponde al "nodo" de la figura de la página 4 del enunciado (módulo de consenso, log, máquina de
estados y "Trabajador").

- Descartado: testeo como cliente del clúster (A) y testeo como proceso separado por PC. Ambos funcionan, pero el
  enunciado pide consenso en el testeo "para garantizar si un nodo falla, los demás continúen", y con D-2 las propias
  réplicas se reparten las cámaras por consenso (D-12).
- El enunciado presenta el servidor de testeo como entidad aparte y la figura lo dibuja del lado de los clientes
  del módulo de consenso; esta fusión la **confirmó el profesor** el 7 dic: el servidor de testeo y el nodo de consenso son lo mismo.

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

Decisión del equipo (7 dic): **4 algoritmos, uno por integrante**: uno de cada grupo (CFT, BFT, DAG) y uno
más de la lista. **Raft queda fuera**: el profesor no lo quiere y corregirá el enunciado, que lo menciona por error en el
servidor de testeo. Su código heredado de Dog se eliminó; el número de algoritmo 1 y el rango `0x40–0x4F` quedan
reservados.

Narwhal es una capa de difusión: cada nodo publica por ronda un vértice con sus transacciones que referencia al
menos 2f+1 vértices de la ronda anterior, y así se forma un DAG. Para ordenar el DAG se usa la regla
determinista de Bullshark (versión parcialmente síncrona): cada dos rondas hay un ancla de un líder rotativo;
se confirma con f+1 referencias de la ronda siguiente y entonces se ordena su historia causal. No se implementa
la moneda aleatoria de Tusk (necesitaría firmas umbral). El diseño detallado y sus mensajes (`0xD0–0xDF`) van
en `narwhal.md`; los de HotStuff (`0xE0–0xEF`), en `hotstuff.md`. Los dos los escribe Jarem.

| Familia | Algoritmo | Estado |
| --- | --- | --- |
| CFT | Viewstamped Replication | Reutilizado de Dog (Java); aprobado por el profesor para Dog |
| BFT | Tendermint | Reutilizado de Dog (Java); aprobado por el profesor para Dog |
| DAG | Narwhal, con el ordenamiento determinista de Bullshark | Nuevo, en Java |
| Extra (grupo de 4) | HotStuff básico (tres fases con certificados de quórum, líder rotativo por vista); reutiliza rondas, quórums y plazos de Tendermint | Nuevo, en Java |

Todos detrás de `ConsensusEngine` (`start`, `propose`, `onCommit` en orden y sin huecos, `state`, `close`). El
algoritmo se elige al arrancar con `--algorithm` y es el mismo en todas las instancias de una corrida.

## D-6. Detección en el borde, dentro del proceso `MainServer`, por FFI

- El detector corre en cada `MainServer`, no en el subsistema de IA: al subsistema de IA solo viajan recortes de
  ~4 KB de frames con caras, en lugar de cada JPEG completo dos veces (ida al controller y del controller al
  worker). Reduce latencia y tráfico, sobre todo en WiFi.
- Se escribe una vez en Rust como `cdylib` y Java lo carga en proceso por **JNI** (funciona desde Java 8). Las
  funciones `Java_…` y los tipos de JNI se declaran a mano en Rust, sin crates.
- **Java decodifica el JPEG** (`javax.imageio`) y pasa píxeles en gris: Rust no necesita decodificador.
- El detector vigente lo fija el log (`MODEL_ACTIVE` de tipo 1, D-37): todas las instancias usan el mismo.
  `MainServer` lo descarga del `AIController` por su SHA-256 (`GET_MODEL`) y lo usa localmente.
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
- La versión vigente de cada modelo no la decide el controller: la fija el log con `MODEL_ACTIVE` (D-11). El id
  de un trabajo de entrenamiento es el índice en el log de su `TRAIN_REQUEST`; los duplicados se descartan.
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
- Galería en el log (P-6, 7 dic): `PERSON_ADD` lleva el prototipo y `MODEL_ACTIVE` la galería completa; cada
  `MainServer` compara los embeddings con su copia. El `AIController` solo devuelve vectores. Descartado: la
  galería en el controller, porque quedaría fuera del consenso (los dos controllers se replican sin él) y
  rompería el cambio atómico de D-11.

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
- Cada `DETECTION` lleva una clave de idempotencia (`origen = ms<id>-<arranqueMs>` + `seq` creciente, así un
  reinicio nunca repite una clave); la máquina de estados ignora repetidos (`maquina-estados.md` §1).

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
  matar al líder o a un nodo, líneas de código por algoritmo respecto de VR.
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

**Cambio (17 dic, D-38):** los pesos oficiales de embeddings salen de PyTorch, no del entrenamiento del sistema.
El resumen y los detalles (`aicontroller-go/modelos/entrega/`) están en el repo; el `.zip` con el código de PyTorch
no entra al zip de entrega.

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

- El profesor trae sus cámaras IP para la demostración. **Sirven JPEG por HTTP** (cada petición devuelve una
  imagen).
- Además, el sistema debe poder usar las cámaras web de las laptops del equipo. Cuenta para el mínimo de 3 cámaras
  y para las pruebas sin las cámaras del profesor.
- Para `MainServer` toda cámara es una URL. El lector mira el `Content-Type` de la respuesta:
  `multipart/x-mixed-replace` se lee como MJPEG continuo; `image/jpeg` se trata como instantánea y se vuelve a
  pedir a la frecuencia de muestreo (D-14). Los mismos plazos, reintentos y vigilante de D-26.
- Cámaras web de las laptops: programa propio `camara-web-cpp/` (C++, sin bibliotecas) que captura con la API
  del sistema operativo y sirve `/video` (MJPEG) y `/shot.jpg` por un socket. En Linux usa V4L2 pidiendo el
  formato MJPEG de la cámara (sin recomprimir). En Windows, Media Foundation para capturar y WIC para comprimir
  a JPEG; es la segunda prioridad: si se atrasa, las cámaras web se conectan a laptops con Linux. Ambas son APIs
  del sistema, no bibliotecas externas. Responsable: Aaron.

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

## D-33. Datasets y preparación (P-11, 7 dic)

**Red de embeddings: CelebA (versión alineada, con identidades).**
- Entrenamiento: 1 000 identidades con al menos 20 fotos, 20 fotos de cada una (20 000 muestras), más los
  integrantes del equipo con 20 fotos cada uno tomadas con la cámara web y pasadas por el detector (D-10).
  **Cambio (17 dic, D-38):** el modelo que se usa se entrenó con 5 000 identidades, y los integrantes no entran
  al entrenamiento: se dan de alta en la galería en el momento.
- Validación y umbral: 200 identidades distintas, 10 fotos cada una; 3 000 pares de la misma persona y 3 000 de
  personas distintas.
- Recorte: el que entrega el detector (13 dic). Cada foto alineada pasa por el detector de producción y se usa su
  recorte de 64×64 en gris (`interfaces.md` §6.3), el mismo que la red recibe de las cámaras; las fotos sin cara
  detectada se descartan. Reemplaza el cuadrado fijo de 128×128 (columnas 25 a 152, filas 50 a 177), porque la
  medición del encuadre (`bench/encuadre`, 500 fotos, umbral 0,86) mostró que el detector encuadra más amplio
  (lado mediano 1,14 veces el de 128 y p90 1,45, con saltos del 25 % por la multiescala) y unos 8 px más abajo.
  Aumentos al entrenar: espejo horizontal, desplazamiento de ±4 px, brillo ±15 %.

**Detector: WIDER FACE (train).**
- Positivos: caras de al menos 24 px de alto sin desenfoque fuerte, oclusión fuerte ni marca de inválida;
  recorte cuadrado de 1,2 veces la caja, reducido a 24×24 en gris. Hasta 30 000.
- Negativos: ventanas al azar de las mismas imágenes con superposición (IoU) < 0,3 con toda cara, 3 por
  positivo; más fondos de nuestras cámaras sin personas, y una ronda de minería de falsos positivos.

**Preparación:** cada dataset se escribe en formato CUBS (`interfaces.md` §7.5). El controller los importa y los
guarda por SHA-256. La validación en PyTorch (D-23) usa los mismos archivos.
- Embeddings (13 dic): `bench/encuadre` (`encuadre.PrepararEmbeddings`, Java con el detector de producción por
  JNI) elige las identidades con una semilla, corre el detector y escribe `emb-entrenamiento.cubs` (con las fotos
  del equipo, si se pasan) y `emb-validacion.cubs`. Los pares los arma `bench/exactitud-n`.
- Detector: sin cambios (`detector-rust/ALGORITMO.md` §10).

**Licencias:** CelebA es solo para investigación no comercial y no se redistribuye: cada integrante lo descarga;
no entra al repositorio ni al zip. Lo mismo con WIDER FACE.

## D-34. Sin snapshots (P-13, 7 dic)

El log no tiene snapshots: un nodo que reinicia reaplica desde la entrada 1 y uno atrasado recibe todo por la
red. Se documenta como límite y se mide el tiempo de reaplicación a 1M. Cada corrida del benchmark usa su propia
carpeta de datos.

## D-35. Valores operativos (P-15, 7 dic)

Se aceptan los valores de partida de la tabla de P-15 (ahora en `arquitectura.md` §11). Los que dependen de los
modelos se corroboran con PyTorch (D-23) sobre los datasets de D-33: arquitecturas, umbral de similitud,
puntuación mínima del detector y superposición del NMS. Los que dependen del video (muestreo, filtro temporal,
confirmación) se ajustan en la Fase 2 con las cámaras.

**Puntuación mínima del detector (13 dic):** 0,85–0,9, acordada por el equipo. Reemplaza el 0,5–0,8 de partida.
Medida con el modelo entrenado el 13 dic con `ronda-completa.sh` (arquitectura de partida de `ALGORITMO.md` §9,
dos rondas con minería de falsos positivos), sobre 500 imágenes de validación de WIDER FACE escaladas a 640×480
con 1 a 5 caras: con 0,877 encuentra el 69 % de las caras con 0,20 falsos positivos por imagen; con 0,9, el 68 %
con 0,16; con 0,8, el 73 % con 0,41 (`ALGORITMO.md` §9, que antes citaba un "modelo del 8 dic" sin respaldo).
Falta corroborarla con nuestras cámaras.

## D-36. Monitores (P-16, 7 dic)

Cada `MainServer` abre una ventana Swing (incluida en el JDK) con dos pestañas:

- **Log:** las entradas a medida que se aplican (índice, tipo, resumen y resultado) y el estado del nodo (rol,
  líder, índice confirmado, `hashHistorial`). Es el "monitor de los workers n" donde se ven los registros
  manuales.
- **Video (obligatorio, D-29):** los frames de cada cámara asignada con las cajas y los nombres.

El monitor lee copias (frames ya procesados, entradas ya aplicadas) y nunca frena el pipeline. Con
`--sin-ventana`, el monitor del log se imprime en la consola (para PCs sin entorno gráfico). Es local: no hay
monitor remoto.

## D-37. Contratos congelados (7 dic)

Se congela `interfaces.md` v1 (cliente, `MainServer` ↔ `AIController`, `AIController` ↔ `AIWorker`, FFI del
detector, pesos CUBW v2, muestras CUBS, `AIController` ↔ `AIController`, agente ↔ consola) y
`maquina-estados.md` v1. Puntos de fondo que fijan:

- Los modelos se identifican por SHA-256; la "versión" es la numeración que lleva el log. El detector también se
  activa por el log (`MODEL_ACTIVE` de tipo 1).
- Nueva entrada `TRAIN_REQUEST`: su índice es el `jobId` (D-9).
- `ENROLL` y `MODEL_ACTIVATE` hacen en el nodo el trabajo de alta y de cambio de modelo (D-11) y luego proponen la
  entrada.
- `SUBSCRIBE` con índice reemplaza la suscripción automática provisional del núcleo: el cliente no pierde ni
  repite filas al cambiar de instancia (D-30).
- El entrenamiento es síncrono: el controller promedia los gradientes y aplica SGD; los workers reciben los pesos
  completos en cada paso.
- El entrenamiento lo hace el controller `A`; `B` lo adopta desde el último checkpoint si `A` calla 20 s.

**v1.1 (17 dic):** `MODEL_ACTIVATE` comprueba que el modelo se consiga (`ERROR 10`, o `23` sin controllers) y su
origen pasa a `modelo-<sha16>-v<versión que tendrá>`, para poder volver a un modelo anterior
(`interfaces.md` §2.6, `maquina-estados.md` §1). Las tramas y el kit no cambian.

## D-38. Modelo de embeddings oficial (17 dic)

- **Modelo:** `emb-v1-ampliado-5000` (SHA-256 `0e020603229bcd636e39174f3ffb5255a1ef2e15716727502e70ea811fe05f37`):
  arquitectura `emb-v1`, 5 000 identidades de CelebA (réplica `flwrlabs/celeba`). Exactitud en pares de 200
  identidades no vistas: 87,5 % (EER 12,6 %, AUC 0,942), frente a 84,4 % del de 1 000 identidades de D-33
  (`emb-v1-d33-1000`, se conserva como referencia). Reemplaza el dataset de entrenamiento de D-33.
- **Pesos de PyTorch como oficiales** (cambia D-23): entrenado en GPU y exportado a CUBW v2; el `AIWorker` da los
  mismos vectores (diferencia máxima 5e-7). El entrenamiento distribuido del sistema queda como demostración del
  flujo (76,3 % con 25 épocas en CPU), no como fuente de los pesos.
- **Pérdida:** softmax con margen coseno (margen 0,3, escala 15) en vez de la softmax simple de D-10. BatchNorm
  solo al entrenar, fundido en los pesos al exportar. No cambia la arquitectura que corre en el sistema.
- **Umbral de similitud:** 0,40 (`reconocimiento.umbral`) para una galería de unas 10 personas: identifica bien al
  79,5 % y acepta al 9,1 % de los desconocidos. El de pares (0,159) no sirve contra una galería. Primera prueba con
  cámara web: con fotos de alta variadas reconoce entre 0,64 y 0,68. Falta medirlo con más personas.
- **Integrantes:** no se agregan al entrenamiento; se dan de alta (`ENROLL`) con fotos variadas en el momento.
- Detalles: `aicontroller-go/modelos/LEEME.md` y `aicontroller-go/modelos/entrega/RESUMEN.md`.
