# Plan de trabajo

Sin fechas todavía (`pendientes.md`). El orden está pensado para que nadie espere a otro: cada módulo arranca
contra un **simulador** del módulo vecino, construido a partir de `interfaces.md`.

## Fase 0: contratos y base (antes de escribir lógica)

1. Hecho (7 dic): decisiones técnicas cerradas (`pendientes.md`), contratos congelados (`interfaces.md` v1 y
   `maquina-estados.md` v1, D-37), datasets descargados (D-33), responsables asignados (abajo).
2. Preguntar al profesor la ruta HTTP y la resolución de sus cámaras (`pendientes.md`).
3. Preparar los datasets en formato CUBS (D-33: los de embeddings con `bench/encuadre`, con el recorte del
   detector) y validar arquitecturas y umbrales en PyTorch (D-23, D-35), fuera del repo.
4. Crear `config/` por entorno y los scripts de compilación de cada lenguaje en Linux y Windows.
5. Cada responsable copia los ejemplos en hexadecimal de su interfaz a sus pruebas unitarias.

## Fase 1: módulos en paralelo

| Módulo | Trabajo | Contra qué se prueba | Criterio de aceptación |
| --- | --- | --- | --- |
| `MainServer` núcleo | Partir del nodo Java de Dog; quitar chat, cifrado, grupos y emparejamiento; nueva máquina de estados; mantener VR, Tendermint, WAL, almacén, puerto de clientes y pasarela | Kit de `maquina-estados.md`; `ClusterSmoke` | 4 instancias en una PC, matar al líder, mismo hash de estado en las 4; reproduce el kit de `maquina-estados.md` |
| `MainServer` cámaras | Lectura MJPEG a mano, muestreo, decodificado, filtro temporal y modo de prueba sin filtro (D-15), comparación con la galería, propuesta de `DETECTION`; asignación por D-12 | Video grabado en lugar de cámara; detector y `AIController` simulados | Una cámara simulada produce una detección por persona y no repite |
| Monitor de video (obligatorio, D-29) | Muestra los frames de cada cámara de la instancia con las cajas y los nombres reconocidos | Cámaras simuladas; detecciones simuladas | Se ve el video de cada cámara con cajas y nombres, sin frenar el módulo de cámaras |
| Detector (Rust) | Inferencia totalmente convolucional, multiescala, NMS; API FFI | Golden contra la referencia Java | Mismas cajas que la referencia con tolerancia; `.so` y `.dll` |
| Entrenamiento del detector | Entrenar offline (puede hacerse primero con el framework Java existente para no esperar al worker C++) | Conjunto de validación | Pesos en CUBW v2 (`interfaces.md` §7) |
| `AIController` (Go) | Despacho asíncrono, pendientes, créditos, roles, modelos versionados, trabajos de entrenamiento, sincronización entre controllers | Worker simulado; `MainServer` simulado | Reintenta tareas de un worker caído; dos controllers convergen en los mismos blobs |
| `AIWorker` (C++) | Forward completo, embeddings, backpropagation portada, hilos internos | Golden y diferencias finitas contra Java | Gradientes iguales a Java con tolerancia; embeddings iguales |
| Red de embeddings | Entrenamiento distribuido (paralelismo de datos) con muchas identidades; calibrar umbral | Pares de verificación | Exactitud de verificación documentada |
| Narwhal (Java) | DAG con ordenamiento de Bullshark (D-5) detrás de `ConsensusEngine`; `narwhal.md` | Kit de la máquina de estados; `ClusterSmoke` | `ClusterSmoke narwhal` pasa como VR y Tendermint |
| HotStuff (Java) | HotStuff básico (D-5); `hotstuff.md` | Ídem | `ClusterSmoke hotstuff` pasa |
| Cliente Android | Vigilante, registros manuales, alta con la cámara del celular; failover | `MainServer` de desarrollo en memoria (como `DevNode` de Dog) | Criterio D-30: tabla en vivo con miniatura, nombre, cámara, fecha y hora; clic en una fila abre el frame ampliado con la caja; failover sin perder filas. Alta completa |
| Cliente web | Vigilante por la pasarela | Ídem | Criterio D-30 (tabla en vivo, clic abre el frame ampliado con la caja, failover) |
| Consola y agentes | D-17 | Procesos ficticios | "Matar líder" en un clic; CSV de tiempos |
| Banco de pruebas | Generador de carga, recolección de métricas (D-20) | Clúster Java en una PC | Corre 1k–1M con corte de 10 min; en las cargas cortadas reporta throughput parcial y proyección del tiempo para la carga completa (D-20) |
| Emulador de cámaras | Secuencias grabadas, varias PCs con `bench/camara-sim`, script del barrido de c y recolección de métricas (D-31) | `MainServer` con detector y `AIController` simulados | Corre c = 3…48 y entrega la tabla con el punto de saturación |

Los dos algoritmos nuevos son lo más pesado: empezar en la fase 1, no al final.

## Reparto (7 dic)

Cada integrante es responsable de sus módulos de punta a punta: código, pruebas, compilación en Linux y Windows,
sus mediciones y su sección del informe. El revisor lee los cambios antes de unirlos a `main` y es el reemplazo si
el responsable se atrasa. Las decisiones pendientes las cierra el equipo, no el responsable solo.

| Integrante | Responsable de | Lenguajes | Revisa a |
| --- | --- | --- | --- |
| Aaron | `MainServer`: núcleo (hecho), máquina de estados (hecha: pasa el kit de `maquina-estados.md`), protocolo de clientes (`interfaces.md` §2: hecho, con `ENROLL` y `MODEL_ACTIVATE` atendidos por `Altas` y `Activaciones`; `ERROR 23` solo si ningún `AIController` responde), módulo de cámaras (hecho: MJPEG y JPEG por HTTP), asignación de cámaras (D-12) y propuesta de `INSTANCE_DOWN`/`INSTANCE_UP`, pipeline de detección (detector por JNI, `EMBED`, galería, `DETECTION`), filtro temporal y modo sin filtro, monitores (D-36), `camara-web-cpp` (D-28). Emulador de cámaras y barrido de c (D-31). Medición del encuadre y dataset de embeddings con el recorte del detector (D-33, desde el 13 dic). Integración de punta a punta (Fase 2) | Java | Jarem |
| Jarem | Narwhal y HotStuff detrás de `ConsensusEngine`, con `narwhal.md` y `hotstuff.md` (hechos; el nodo los arranca con `--algorithm narwhal` y `--algorithm hotstuff`). Banco de pruebas de consenso (D-20: cargas 1k–1M, throughput parcial y proyección; hecho, falta medir). Consola y agentes de despliegue (D-17; hechos). Cliente web con el criterio D-30 (vigilante con clic, por la pasarela; hecho). Diagramas de protocolo de los 4 algoritmos (hechos) | Java, JavaScript | Aaron |
| Jose | Subsistema de IA: `AIController` (`interfaces.md` §3, §4 y §8, despacho, créditos, modelos versionados, D-9) y `AIWorker` (hecho: red, gradientes, lector CUBW v2, red de sockets, embeddings y modo tensor; el `AIController` está hecho con despacho por créditos, entrenamiento distribuido y sincronización entre controllers, unido a `main` el 14 dic). Validación en PyTorch, entrenamiento distribuido de la red de embeddings y comparación secuencial frente a distribuido (D-32). Benchmark de inferencia contra workers. Video vertical (D-27) | Go, C++ | Amir |
| Amir | Detector en Rust (inferencia, multiescala, NMS, FFI por JNI, `interfaces.md` §6), su dataset (D-33), su validación en PyTorch y su entrenamiento. Formato de pesos CUBW v2 y CUBS (§7). Cliente Android con el criterio D-30 (vigilante con clic, registros, alta). Exactitud contra n | Rust, Java (Android) | Jose |

Compartido:

- Contratos congelados (D-37). Un cambio se acuerda entre los dos lados de la interfaz y sube la versión.
- Fronteras entre responsables (`interfaces.md`): §2 clientes, Aaron con Amir (Android) y Jarem (web); §3
  `MainServer` ↔ `AIController`, Aaron y Jose; §4 `AIController` ↔ `AIWorker`, Jose; §6 FFI del detector, Aaron y
  Amir; §7 pesos, Amir y Jose.
- Informe y presentación: cada uno su parte; Aaron integra. Video vertical (D-27): Jose.
- Pruebas en Windows: cada uno en su módulo; falta definir de quién es la PC con Windows (`pendientes.md`).

## Fase 2: integración

1. Extremo a extremo con video grabado: frame → detección → embedding → galería → log → cliente.
2. Con cámaras web de las laptops y luego con las cámaras IP del profesor (D-28), en la LAN y luego en WiFi.
3. Alta de una persona desde el celular y reconocimiento posterior.
4. Entrenamiento distribuido completo y cambio de versión de modelo (D-11) con cámaras activas.
5. Fallas: matar el líder, una instancia completa, solo su módulo de cámaras, un worker, un controller; reiniciar
   y verificar que se ponen al día y que las cámaras se reasignan.
6. Pruebas en ambos SO para los 5 lenguajes.

## Fase 3: mediciones y entrega

1. Benchmark de consenso (D-20) en LAN por cable sin cámaras, en WiFi y con cámaras, y con cámaras en modo de prueba sin
   filtro (D-15).
2. Benchmark de inferencia: modos secuencial, paralelo, tensor y datos contra número de workers.
3. Escalabilidad en c cámaras con el emulador (D-31): barrido de c hasta saturar, con y sin filtro, con 2 y 4
   workers; falla de una instancia al c más alto.
4. Entrenamiento secuencial frente a distribuido según el despliegue (D-32), en LAN y en WiFi.
5. Exactitud contra n (tamaño de la galería).
6. Informe, presentación, diagramas de arquitectura y de protocolo de cada algoritmo. El video vertical se trabaja aparte (D-27).
7. Zip según `AGENTS.md`.

## Lista de la demostración

- [ ] Arranque ordenado desde la consola; las instancias con el mismo hash de estado
- [ ] Personas frente a 3 cámaras; detecciones en Android y web a la vez
- [ ] Monitor de video con cajas y nombres en cada instancia (D-29)
- [ ] Clic en una detección del vigilante (Android y web): frame ampliado con la caja (D-30)
- [ ] Registro manual desde un cliente, visible en los monitores de las instancias
- [ ] Matar al primario (VR), al proponente (Tendermint), al autor del ancla (Narwhal) y al líder (HotStuff) y ver
      que sigue
- [ ] Matar una instancia completa: sus cámaras pasan a otra; reiniciarla y ver que se pone al día
- [ ] Matar un worker y un controller: el reconocimiento sigue
- [ ] Alta de una persona del público desde el celular y reconocimiento en las cámaras
- [ ] Cambiar de algoritmo entre corridas (VR, Tendermint, Narwhal, HotStuff)
- [ ] Mostrar la tabla comparativa y los gráficos, incluidos el barrido de c cámaras (D-31) y el entrenamiento
      secuencial frente a distribuido (D-32)
- [ ] Mostrar el sistema en LAN y en WiFi, en Linux y Windows
