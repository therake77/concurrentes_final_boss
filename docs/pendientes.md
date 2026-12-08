# Pendientes

Lo que **no** está decidido. Ningún agente implementa estos puntos como si estuvieran resueltos: si una tarea
depende de uno, se detiene y avisa, o aísla la parte pendiente detrás de una interfaz. Al resolverse un punto, se
mueve a `decisiones.md` y se borra de aquí.

Resueltos el 6 de dic (ver `decisiones.md`): P-1 (D-4), P-5 (D-8), P-7 JNI (D-6), P-8 cambio atómico (D-11),
P-9 transacción (D-20), P-10 arquitecturas (D-23), P-12 umbral (D-23), P-14 fallas del módulo de cámaras
(D-26), P-17 consola fuera del zip (D-17), P-18 bizantino no se requiere (D-22), A-1 video aparte (D-27),
A-5 código de clase (D-25). Se descartó Tailscale (D-18).

Resueltos el 7 dic: lenguajes repartidos por el sistema (D-4), monitor de video obligatorio (D-29, parte de P-16),
cámaras del profesor y cámaras web (D-28), criterio del cliente vigilante (D-30), throughput parcial y proyección
(D-20), modo de prueba sin filtro (D-15).

## Decisiones técnicas abiertas

| Id | Tema | Opciones / propuesta | Bloquea a |
| --- | --- | --- | --- |
| P-2 | Algoritmo DAG | Narwhal + ordenamiento tipo Bullshark simplificado (propuesta) o Hashgraph | Implementación del DAG, benchmark |
| P-3 | Algoritmo extra (grupo de 4) | HotStuff (propuesta: reutiliza rondas, quórum y plazos de Tendermint). Otras de la lista: Multi-Paxos, Zab, PBFT | Ídem |
| P-4 | Servidor de testeo dentro del nodo de consenso | Decidido D-2 como interpretación nuestra; el enunciado lo presenta como entidad aparte y la figura lo pone del lado de los clientes. Decidir si se asume aceptable o se consulta | Poco: el pipeline se movería de proceso |
| P-6 | Ubicación de la galería (lista de personas dadas de alta con su prototipo) | (a) en el log: `PERSON_ADD` lleva el prototipo y `MainServer` compara (recomendado); (b) en el `AIController`, que devuelve la persona directamente | Máquina de estados, `EMBED_RESULT` |
| P-11 | Dataset de caras | Cuál dataset público (licencia, descarga previa), cuántas identidades y fotos; negativos para el detector (fondos de las propias cámaras + minería de falsos positivos) | Entrenamiento |
| P-13 | Log sin snapshots | Ver explicación abajo. Propuesta: (a) sin snapshots, documentado | Benchmark de 1M |
| P-15 | Valores operativos | Ver tabla abajo | Ajuste fino |
| P-16 | Monitores | El de video es obligatorio (D-29). Falta: qué muestra el monitor del log de cada `MainServer` ("workers n"), y si los monitores son locales o remotos | Demo |
| P-19 | Fuentes de video | (a) Qué protocolo y formato sirven las cámaras del profesor: si es MJPEG o JPEG por HTTP, el lector actual sirve; si es RTSP/H.264, no se puede decodificar sin bibliotecas y hay que confirmar si permiten MJPEG. (b) Cómo se expone la cámara web de una laptop como URL: programa propio que captura con la API del SO (V4L2 en Linux, Media Foundation en Windows) y sirve MJPEG por un socket, o una herramienta externa fuera del sistema | Módulo de cámaras con cámaras reales; demo |

### P-13. Log sin snapshots

El log crece para siempre; un nodo que reinicia reaplica todo desde la entrada 1, y un nodo muy atrasado recibe
todo por la red. Con 1 000 000 de `DETECTION` de ~150 B, el WAL ronda los 150 MB.

En este sistema **un snapshot casi no reduce el tamaño**: el estado es la historia de detecciones (cada entrada
se conserva), a diferencia de un almacén clave-valor donde las escrituras se pisan.

- **(a) Sin snapshots, documentado como límite** (propuesta). Cada corrida del benchmark usa su propia carpeta de
  datos. Se mide el tiempo de reaplicación a 1M y se reporta.
- **(b) Snapshots**: ahorran CPU al reiniciar (se carga el estado directo), no espacio; exigen implementar la
  transferencia de snapshot en los 5 algoritmos.
- **(c) Archivado**: en memoria solo las últimas detecciones; el resto en disco con paginación para clientes.
  Ayuda a la RAM, no al consenso.

### P-15. Valores operativos (propuestas de partida)

| Valor | Propuesta | Criterio |
| --- | --- | --- |
| Muestreo | 3 frames/s por cámara | Una persona caminando está 1–3 s en cuadro; con menos de 2 se la puede perder. Costo = cámaras × fps × tiempo del detector |
| Filtro temporal T | 15 s | Una detección por (cámara, persona); el reloj se reinicia mientras siga a la vista: se vuelve a registrar solo si desaparece más de T |
| Modo de prueba sin filtro | Desactivado | D-15: activarlo solo para medir el consenso con cámaras |
| Confirmación | 2 de los últimos 3 frames | Evita falsos positivos de un solo frame |
| Desconocidos | Mismo filtro, agrupando por superposición de cajas en frames seguidos | No tienen id |
| Detector | Puntuación 0,5–0,8; NMS con superposición 0,3 | Calibrar con video real |
| Umbral de similitud | El de la calibración (D-23) | — |
| Créditos por worker | 2 | Uno calculando y otro en tránsito |
| Timeout de `EMBED` | 1 s; luego se reintenta en el otro controller | Perder algún frame antes que acumular retraso |
| Timeout para `INSTANCE_DOWN` | 3–5 s, mayor que el plazo de elección | Si es menor, las cámaras saltan de instancia sin motivo |
| N | Igual al número de instancias configuradas (4) | D-12 |

## Ambigüedades del enunciado que siguen abiertas

| Id | Frase | Lectura actual |
| --- | --- | --- |
| A-2 | "Poder ingresar cada cliente, los registros uno por uno, y visualizarlos en los monitores de los workers n" | Cliente de registros (`MANUAL_ENTRY`) y monitor del log en cada `MainServer` (P-16) |
| A-3 | "Workers n" | Los nodos de consenso (`MainServer`), por la figura de la página 4 ("Trabajador") |
| A-4 | "Objeto" y "rostro" usados como sinónimos | En el informe: "rostro (objeto)" una vez, luego "rostro" |
| A-6 | "Nodo" usado para servidores de entrenamiento, nodos de consenso y workers | Glosario: nodo de consenso (`MainServer`) frente a trabajador de IA (`AIWorker`) |

## Operación y entrega

- Fecha de entrega y de exposición.
- Cronograma con fechas. El reparto por persona está en `plan.md` (7 dic); C++ lo lleva Jose.
- Cuál es la máquina Windows; todos los toolchains en ambos SO (JDK, Go, Rust, compilador de C++, Node, SDK de
  Android) instalados antes de quedarse sin internet; APK compilado.
- Router propio para la demo; tabla de IPs y reservas DHCP.
- Sincronización de relojes sin NTP de internet.
- Consentimiento de las personas fotografiadas.
- Diagramas obligatorios: arquitectura y protocolo de cada algoritmo.

## Mensaje para el profesor (borrador, si se decide consultar)

> Profesor, para el final de CC4P1 queremos confirmar:
>
> 1. ¿Qué algoritmos nos asigna para el grupo DAG y para el algoritmo adicional por ser 4 integrantes?
>    Proponemos Narwhal/Bullshark y HotStuff.
> 2. ¿Qué modelo y protocolo de video tienen sus cámaras IP (MJPEG por HTTP, JPEG por HTTP o RTSP)? (P-19)
> 3. ¿El servidor de testeo puede ser el mismo nodo de consenso (cada nodo atiende cámaras y replica el registro),
>    o debe ser un cliente del módulo de consenso?
