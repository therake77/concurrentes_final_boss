# Instrucciones para agentes

Proyecto: examen final de CC4P1 (Programación Concurrente y Distribuida, 2026-II). Sistema distribuido de
reconocimiento de rostros: cámaras IP → reconocimiento con redes neuronales propias → registro replicado con
algoritmos de consenso → clientes vigilantes (Android y web).

Antes de tocar código, lee en este orden:

1. `docs/arquitectura.md`: entidades, subsistemas, fronteras y qué se consensúa.
2. `docs/decisiones.md`: qué se decidió y por qué (con las alternativas descartadas).
3. `docs/interfaces.md` y `docs/maquina-estados.md`: contratos entre módulos y lenguajes, y reglas del log
   (congelados, v1).
4. `docs/pendientes.md`: lo que aún NO está decidido. Si tu tarea depende de algo de ahí, detente y avisa.
5. `docs/glosario.md`: vocabulario. Usa estos nombres en código, mensajes y documentos.
6. `docs/plan.md`: fases, dependencias y orden de trabajo.

## Reglas para implementar

- **Los documentos de `docs/` son el contrato.** Implementa a partir de ellos. Si un documento es ambiguo,
  contradictorio o le falta algo, **detente y avisa al usuario**. No elijas tú una interpretación ni modifiques
  `docs/` por tu cuenta: los cambios se acuerdan en el equipo.
- **Nada que esté en `docs/pendientes.md` se implementa como si estuviera decidido.** Si es imprescindible avanzar,
  aísla la parte pendiente detrás de una interfaz y avisa.
- **Comunicación solo con sockets nativos de cada lenguaje** (`java.net`/`java.nio`, `net` de Go, sockets de
  C++/POSIX/Winsock, `std::net` de Rust, `net` de Node.js). Prohibido: WebSocket, Socket.IO, gRPC, HTTP de
  frameworks, RabbitMQ u otras colas, y cualquier biblioteca de comunicación. El HTTP que haga falta (cámaras
  MJPEG, pasarela web) se escribe a mano sobre sockets.
- **Solo biblioteca estándar de cada lenguaje.** Sin Maven/Gradle de dependencias (Android solo usa el SDK de
  Android, sin AndroidX), sin crates, sin módulos de Go de terceros, sin npm, sin bibliotecas de C++ externas
  (ni OpenCV, ni Eigen, ni stb). Las redes neuronales, el decodificado que no traiga el lenguaje y las primitivas
  criptográficas que falten se escriben a mano.
- **Hilos para concurrencia** donde el enunciado lo pide (evitar corrupción de registros, mejorar desempeño).
  Documenta en cada módulo qué hilos crea y qué protege cada candado.
- **Despliegue local sin internet.** Nada puede depender de servicios externos en tiempo de ejecución. No se usa
  nube ni Tailscale (`docs/decisiones.md` D-18).
- **El código no depende de contenedores.** Se pueden usar para pruebas, nunca como requisito para correr.
- **Cada lenguaje compila y corre en Linux y en Windows** (SO1 ≠ SO2 y todos los lenguajes en ambos).
- **Toca solo la carpeta del módulo de tu tarea** (ver estructura abajo). Si necesitas cambiar código o un
  contrato de otro módulo, avisa en lugar de cambiarlo.
- **Ejemplos binarios de los contratos:** cuando una interfaz entre lenguajes tenga ejemplos en hexadecimal en
  `docs/`, cópialos a las pruebas unitarias del módulo. Las pruebas no pueden leer archivos de `docs/`, que no
  van en el zip.
- **Nombres prohibidos:** ninguna carpeta o paquete de código puede llamarse `data`, `build`, `docs`, `target`,
  `temp`, `probador` ni `node_modules`, porque el zip los excluye por nombre en cualquier nivel. Los datos de
  ejecución van en carpetas `data/`.

## Estructura del repositorio (propuesta)

```
mainserver-java/   MainServer: nodo de consenso, cámaras, almacén, puerto de clientes, pasarela web (Java)
detector-rust/     detector de rostros como biblioteca dinámica cdylib con interfaz C (Rust, solo std)
aicontroller-go/   AIController: plano de control del subsistema de IA (Go, solo biblioteca estándar)
aiworker-cpp/      AIWorker: inferencia de embeddings y cálculo de gradientes (C++, sin bibliotecas)
cliente-android/   cliente vigilante, de registros y de alta de personas (Java, SDK de Android)
cliente-web/       cliente vigilante web (JavaScript del navegador, servido por la pasarela)
camara-web-cpp/    cámara web de una laptop servida como MJPEG o JPEG por HTTP (C++, APIs del SO)
consola/           herramienta de despliegue: agentes y consola central (no es parte del sistema)
bench/             generador de carga y mediciones
config/            configuración por red (lan, wifi)
despliegue/        scripts de arranque y prueba de red
docs/              especificaciones y decisiones; no se entrega
```

## Código que se reutiliza

El enunciado pide "tomar como base las explicaciones y el código de clase": son los entregables anteriores del
curso, `open-ai-cubes` (parcial) y `pc4-cocurrentes` (Dog Messenger) (D-25).

| Origen | Qué se toma | Dónde va |
| --- | --- | --- |
| `pc4-cocurrentes` (Dog Messenger) `LP1-java/.../dog/` | `wire`, `config`, `consensus`, `vr`, `tendermint`, `node` (WAL, red de pares, almacén de trozos, puerto de clientes), pasarela web, SDK de cliente | `mainserver-java/`, `cliente-android/`, `cliente-web/` |
| `pc4-cocurrentes` `despliegue/` | `arrancar.sh`, `PruebaRed.java`, `abrir-puertos.ps1`, `HumoUnaPc.java` | `despliegue/` |
| `pc4-cocurrentes` `bench/` | banco de pruebas | `bench/` |
| `open-ai-cubes` `src/cc4p1/nn`, `train` | framework de redes (referencia para portar a C++ y Rust; golden tests) | referencia; `aiworker-cpp/`, `detector-rust/` |
| `open-ai-cubes` `nodo-cpp/` | convoluciones en C++ con hilos | `aiworker-cpp/` |
| `open-ai-cubes` `net/Protocol` | correlación por `reqId` | `aicontroller-go/`, `aiworker-cpp/` |

## Regla para el zip de entrega

El zip lleva el código, la configuración y los dos PDF finales, `entrega/informe.pdf` y
`entrega/presentacion.pdf`. Se excluyen: `AGENTS.md`, `CLAUDE.md`, todo `*.md`, las carpetas `docs/`, `temp/`,
`probador/`, cualquier otro PDF, `*.docx`, `*.pptx`, `*.txt`, `*.zip` (p. ej. los detalles del entrenamiento en
PyTorch, D-38), `.git/`, y los temporales (`.idea/`, `.vscode/`,
`build/`, `.gradle/`, `target/`, `node_modules/`, `__pycache__/`, `data/`, `*.class`, `*.exe`, `*.o`, `*.so`,
`*.dll`, `*.log`, `*.wal`, `local.properties`) y la carpeta `consola/` (el hipervisor de despliegue no es parte
del sistema, D-17). El comando `bsdtar` y la verificación son los mismos de Dog Messenger, con estas
exclusiones.

## Fuera del repositorio

- Validaciones en PyTorch (arquitecturas, umbral): experimento externo, no es parte del sistema ni del repo (D-23).
- Video vertical de un minuto: entregable aparte (D-27).
