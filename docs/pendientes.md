# Pendientes

Lo que **no** está decidido. Ningún agente implementa estos puntos como si estuvieran resueltos: si una tarea
depende de uno, se detiene y avisa, o aísla la parte pendiente detrás de una interfaz. Al resolverse un punto, se
mueve a `decisiones.md` y se borra de aquí.

Resueltos el 6 dic: P-1 (D-4), P-5 (D-8), P-7 JNI (D-6), P-8 cambio atómico (D-11), P-9 transacción (D-20),
P-10 arquitecturas (D-23), P-12 umbral (D-23), P-14 fallas del módulo de cámaras (D-26), P-17 consola fuera del
zip (D-17), P-18 bizantino no se requiere (D-22), A-1 video aparte (D-27), A-5 código de clase (D-25). Se
descartó Tailscale (D-18).

Resueltos el 7 dic: lenguajes repartidos por el sistema (D-4), P-2 Narwhal y P-3 HotStuff, sin Raft (D-5), P-4
testeo dentro del nodo, confirmado por el profesor (D-2), P-6 galería en el log (D-10), P-11 datasets (D-33),
P-13 sin snapshots (D-34), P-15 valores operativos (D-35, tabla en `arquitectura.md` §11), P-16 monitores (D-36,
D-29), P-19 cámaras del profesor por JPEG y cámaras web (D-28), criterio del vigilante (D-30), throughput parcial
y proyección (D-20), modo de prueba sin filtro (D-15), emulación de n cámaras (D-31), entrenamiento según el
despliegue (D-32). Contratos congelados (D-37): `interfaces.md` v1 y `maquina-estados.md` v1.

## Decisiones técnicas abiertas

Ninguna. Quedan por escribir, a cargo de su responsable, los documentos de diseño de los algoritmos nuevos:
`narwhal.md` y `hotstuff.md` (Jarem), con sus mensajes en los rangos reservados.

## Riesgo por confirmar

| Id | Tema | Detalle |
| --- | --- | --- |
| R-1 | Raft fuera del alcance (D-5) | El enunciado dice "Uso del algoritmo Raft, para garantizar si un nodo falla, los demás continúen funcionando" en el servidor de testeo. Si el profesor lo exige, el motor Raft heredado de Dog ya funciona en `mainserver-java` y basta con incluirlo en las pruebas y la comparación |

## Ambigüedades del enunciado (se explican en el informe)

| Id | Frase | Lectura |
| --- | --- | --- |
| A-2 | "Poder ingresar cada cliente, los registros uno por uno, y visualizarlos en los monitores de los workers n" | Cliente de registros (`MANUAL_ENTRY`) y monitor del log en cada `MainServer` (D-36) |
| A-3 | "Workers n" | Los nodos de consenso (`MainServer`), por la figura de la página 4 ("Trabajador") |
| A-4 | "Objeto" y "rostro" usados como sinónimos | En el informe: "rostro (objeto)" una vez, luego "rostro" |
| A-6 | "Nodo" usado para servidores de entrenamiento, nodos de consenso y workers | Glosario: nodo de consenso (`MainServer`) frente a trabajador de IA (`AIWorker`) |

## Operación y entrega

- Fecha de entrega y de exposición; cronograma con fechas. El reparto por persona está en `plan.md`.
- Cuál es la máquina Windows; todos los toolchains en ambos SO (JDK, Go, Rust, compilador de C++, Node, SDK de
  Android) instalados antes de quedarse sin internet; APK compilado.
- Router propio para la demo; tabla de IPs y reservas DHCP; IP y ruta de las cámaras del profesor.
- Sincronización de relojes sin NTP de internet.
- Consentimiento de las personas fotografiadas y grabadas (D-21).
- Diagramas obligatorios: arquitectura y protocolo de cada algoritmo.

## Mensaje para el profesor (borrador)

> Profesor, para el final de CC4P1 queremos confirmar:
>
> 1. Implementamos 4 algoritmos (VR, Tendermint, Narwhal y HotStuff) y no Raft. ¿Es aceptable, o el servidor de
>    testeo debe usar Raft como dice el enunciado?
> 2. ¿Cuál es la ruta HTTP de sus cámaras para pedir la imagen JPEG (por ejemplo `/shot.jpg`), y su resolución?
