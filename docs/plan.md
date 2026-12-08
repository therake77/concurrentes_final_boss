# Plan de trabajo

Sin fechas todavía (`pendientes.md`). El orden está pensado para que nadie espere a otro: cada módulo arranca
contra un **simulador** del módulo vecino, construido a partir de `interfaces.md`.

## Fase 0: contratos y base (antes de escribir lógica)

1. Si se decide consultar, enviar el mensaje al profesor (`pendientes.md`) y anotar las respuestas en `decisiones.md`.
2. Resolver P-2, P-3, P-4 y P-6 en reunión de equipo; P-13 antes del benchmark de 1M.
3. Congelar, con códigos de tipo y ejemplos en hexadecimal:
   - `interfaces.md` §2 (`MainServer` ↔ `AIController`), §3 (`AIController` ↔ `AIWorker`), §5 (FFI del detector)
     y §6 (formato de pesos).
   - `maquina-estados.md` (nuevo): reglas de cada entrada del log, validaciones, forma canónica y kit con hash
     esperado, como en Dog.
4. Crear la estructura del repositorio (`AGENTS.md`), `config/` por entorno y los scripts de compilación de cada
   lenguaje en Linux y Windows.
5. Descargar el dataset y preparar recortes (P-11), con internet, antes de necesitarlo.
6. Validar las arquitecturas y un umbral de referencia en PyTorch, fuera del repo (D-23).
7. Asignar responsables (5 lenguajes, 4 personas).

## Fase 1: módulos en paralelo

| Módulo | Trabajo | Contra qué se prueba | Criterio de aceptación |
| --- | --- | --- | --- |
| `MainServer` núcleo | Partir del nodo Java de Dog; quitar chat, cifrado, grupos y emparejamiento; nueva máquina de estados; mantener Raft, VR, Tendermint, WAL, almacén, puerto de clientes y pasarela | Kit de `maquina-estados.md`; `HumoUnaPc` adaptado | 4 instancias en una PC, matar al líder, mismo hash de estado en las 4 |
| `MainServer` cámaras | Lectura MJPEG a mano, muestreo, decodificado, filtro temporal y modo de prueba sin filtro (D-15), comparación con la galería, propuesta de `DETECTION`; asignación por D-12 | Video grabado en lugar de cámara; detector y `AIController` simulados | Una cámara simulada produce una detección por persona y no repite |
| Monitor de video (obligatorio, D-29) | Muestra los frames de cada cámara de la instancia con las cajas y los nombres reconocidos | Cámaras simuladas; detecciones simuladas | Se ve el video de cada cámara con cajas y nombres, sin frenar el módulo de cámaras |
| Detector (Rust) | Inferencia totalmente convolucional, multiescala, NMS; API FFI | Golden contra la referencia Java | Mismas cajas que la referencia con tolerancia; `.so` y `.dll` |
| Entrenamiento del detector | Entrenar offline (puede hacerse primero con el framework Java existente para no esperar al worker C++) | Conjunto de validación | Pesos en formato de §6 |
| `AIController` (Go) | Despacho asíncrono, pendientes, créditos, roles, modelos versionados, trabajos de entrenamiento, sincronización entre controllers | Worker simulado; `MainServer` simulado | Reintenta tareas de un worker caído; dos controllers convergen en los mismos blobs |
| `AIWorker` (C++) | Forward completo, embeddings, backpropagation portada, hilos internos | Golden y diferencias finitas contra Java | Gradientes iguales a Java con tolerancia; embeddings iguales |
| Red de embeddings | Entrenamiento distribuido (paralelismo de datos) con muchas identidades; calibrar umbral | Pares de verificación | Exactitud de verificación documentada |
| Algoritmo DAG (Java) | Según P-2 detrás de `ConsensusEngine` | Kit de la máquina de estados | Mismas reglas de `HumoUnaPc` que Raft |
| Algoritmo extra (Java) | Según P-3 | Ídem | Ídem |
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
| Aaron | `MainServer`: núcleo (hecho: C4), máquina de estados y su kit (§4 + P-6), módulo de cámaras (hecho: lectura MJPEG, C2), filtro temporal y modo sin filtro, monitor de video (D-29), puente de cámara web (P-19). Emulador de cámaras y barrido de c (D-31). Integración de punta a punta (Fase 2) | Java | Jarem |
| Jarem | Algoritmo DAG (P-2) y algoritmo extra (P-3) detrás de `ConsensusEngine`. Banco de pruebas de consenso (D-20: cargas 1k–1M, throughput parcial y proyección). Consola y agentes de despliegue (D-17). Cliente web con el criterio D-30 (vigilante con clic, por la pasarela). Diagramas de protocolo de los 5 algoritmos | Java, JavaScript | Aaron |
| Jose | Subsistema de IA: `AIController` (cable §2 y §3, despacho, créditos, modelos versionados, D-9) y `AIWorker` (hecho: red y gradientes, C3; falta red de sockets, roles y embeddings). Entrenamiento distribuido de la red de embeddings y comparación secuencial frente a distribuido (D-32). Benchmark de inferencia contra workers. Video vertical (D-27) | Go, C++ | Amir |
| Amir | Detector en Rust (inferencia, multiescala, NMS, FFI por JNI, §5) y su entrenamiento. Formato de pesos (§6). Cliente Android con el criterio D-30 (vigilante con clic, registros, alta). Exactitud contra n | Rust, Java (Android) | Jose |

Compartido:

- Reunión para cerrar P-2, P-3, P-6 y P-19 y congelar `interfaces.md` §2, §3, §4, §5 y §6: todos, antes de seguir
  con lo que dependa de ellos.
- Fronteras entre responsables: §2 (`MainServer` ↔ `AIController`) Aaron y Jose; §5 (FFI del detector) Aaron y
  Amir; protocolo de clientes Aaron, Amir (Android) y Jarem (web); §3 (`AIController` ↔ `AIWorker`) Jose.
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
- [ ] Matar al líder (Raft), al primario (VR), al proponente (Tendermint) y ver que sigue
- [ ] Matar una instancia completa: sus cámaras pasan a otra; reiniciarla y ver que se pone al día
- [ ] Matar un worker y un controller: el reconocimiento sigue
- [ ] Alta de una persona del público desde el celular y reconocimiento en las cámaras
- [ ] Cambiar de algoritmo entre corridas (Raft, VR, Tendermint, DAG, extra)
- [ ] Mostrar la tabla comparativa y los gráficos, incluidos el barrido de c cámaras (D-31) y el entrenamiento
      secuencial frente a distribuido (D-32)
- [ ] Mostrar el sistema en LAN y en WiFi, en Linux y Windows
