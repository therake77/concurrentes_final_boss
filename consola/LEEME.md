# Consola y agentes de despliegue (D-17)

Herramienta de despliegue y medición. **No es parte del sistema** ni entra al zip (`AGENTS.md`). Java 17+, solo
biblioteca estándar del JDK, sockets nativos. El sistema no depende de ella: los scripts manuales siguen sirviendo.

- **Agente** (uno por PC): se conecta a la consola, se presenta con `AG_HELLO` y lanza, mata y mide los procesos de
  los roles de su **lista blanca**.
- **Consola** (en una PC de la LAN, por omisión PC1): acepta a los agentes, muestra la tabla de procesos y el estado
  de los MainServer (`STATE_REQ`), hace el arranque ordenado, "matar líder" y escribe la línea de tiempo en CSV.
  Tiene GUI (Swing) y modo línea de comandos (benchmarks desatendidos).

Contrato entre ambos: `docs/interfaces.md` §9 (`0xC0–0xC9`). Los detalles que §9 no fija están en "Decisiones propias".

## Compilar y probar

```
cd consola
./compilar.sh          # compila a build/classes            (Windows: compilar.bat, o Git Bash)
./compilar.sh test     # compila y corre las pruebas unitarias (32 pruebas, sin JUnit)
```

Antes, compilar MainServer (los roles `mainserver-N` y `pasarela` usan sus clases): `cd mainserver-java && ./build.sh`.
Para el rol `camara-sim`: `cd bench/camara-sim && ./compilar.sh`. Para los roles de IA:
`cd aicontroller-go && ./compilar.sh` (deja `build/aicontroller`, en Windows `build/aicontroller.exe`; `compilar.bat`)
y `cd aiworker-cpp && ./compilar.sh` (deja `build/aiworker`, en Windows `build/aiworker.exe`; `compilar.bat`, g++ de MinGW-w64).

## Uso rápido: 4 MainServers en una PC

Terminal 1 (agente), desde `consola/`:

```
./agente.sh                      # usa config/agente-local.properties   (Windows: agente.bat)
```

Terminal 2 (consola en modo línea de comandos):

```
./consola.sh cli arrancar config/despliegue-local.properties [--algoritmo vr|tendermint] [--corrida nombre]
./consola.sh cli proponer 20                 # genera confirmaciones (MANUAL_ENTRY por SUBMIT)
./consola.sh cli estado --verificar          # tabla de nodos; código 3 si alguno cae o los hashes divergen
./consola.sh cli matar-lider --relanzar      # mata al líder, mide la recuperación, relanza al muerto
./consola.sh cli detener-todo
```

Cada invocación del CLI abre la consola en el puerto 7900, espera a que los agentes **reconecten** (los procesos
lanzados siguen vivos entre invocaciones), hace lo pedido y termina. `arrancar` guarda el despliegue ya resuelto
(corrida incluida) en `data/consola/despliegue-actual.properties`; los demás comandos lo reutilizan, o se les da
otro con `--despliegue f`. Sin comando, `consola cli` lee comandos de la entrada estándar (uno por línea, `salir`).

GUI: `./consola.sh gui --despliegue config/despliegue-local.properties` (botones Cargar, Arrancar, Matar líder,
Detener todo y, sobre el proceso elegido en la tabla, Iniciar, Detener, Matar y Ver logs; las tablas se refrescan
cada segundo). `gui --prueba-humo` abre la ventana, refresca y sale; `gui --prueba-humo-completa` además pulsa
Arrancar, Matar líder y Detener todo con `doClick` y comprueba la línea de tiempo (sirve donde no hay quien haga clic).

### Comandos del CLI

| Comando | Qué hace |
| --- | --- |
| `arrancar [despliegue] [--algoritmo a] [--corrida c]` | arranque por etapas; espera la condición de cada etapa antes de la siguiente |
| `estado [--verificar [--esperar s]]` | rol, época, líder, índice confirmado y `hashHistorial` de cada MainServer; con `--verificar` reintenta (10 s) hasta que todos estén activos y coincidan, y sale con 3 si no |
| `matar-lider [--sin-sonda] [--relanzar] [--timeout s]` | ver "Línea de tiempo" |
| `detener-todo` | `AG_STOP` de todos los roles, en orden inverso al de arranque |
| `proponer <n>` | `n` entradas `MANUAL_ENTRY` (para generar commits) |
| `procesos`, `agentes`, `logs <pc> <rol> [n]` | tabla de procesos (pid, activo, cpu, ram), agentes conectados, últimas líneas |
| `iniciar`, `detener`, `matar <pc> <rol>` | un solo rol |

Opciones antes del comando: `--despliegue f`, `--datos dir` (por omisión `data/consola`), `--puerto n`,
`--espera-agentes s` (30), `--csv archivo`.

## Archivos de configuración (`config/`)

| Archivo | Para qué |
| --- | --- |
| `agente-local.properties` + `cluster-local.properties` + `despliegue-local.properties` | una PC, 4 MainServers en 127.0.0.1 |
| `agente-local.properties` + `cluster-local.properties` + `despliegue-local-ia.properties` | una PC, 4 MainServers, AIController A y B y un AIWorker en 127.0.0.1 (B en los puertos 7611–7613 para no chocar con A) |
| `agente-pc1..pc4.properties` + `cluster-lan.properties` + `despliegue-base-4pc.properties` | despliegue base de `arquitectura.md` §10 (PC1 Windows con la consola; PC2–PC4 Linux) |

### Agente (`agente-*.properties`)

```
agente.id=pc1  agente.token=...  consola.host=192.168.50.11  consola.puerto=7900
agente.datos=data  agente.dir=.  agente.matar_al_salir=true  agente.logs.lineas=2000  agente.stop.timeout_ms=5000
var.<nombre>=valor                    marcadores {nombre}
rol.<nombre>.cmd=<plantilla>          LISTA BLANCA: solo estos roles pueden lanzarse
rol.<nombre>.dir=<directorio>         (opcional)
```

Rutas con `/` también en Windows (`.properties` interpreta `\`). La plantilla se parte en palabras (comillas dobles
para agrupar) y **no pasa por un intérprete de comandos**. Marcadores propios: `{java}` (el `java` del agente),
`{sep}`, `{rol}`, `{pc}`, `{algoritmo}`, `{corrida}`, `{datos}` (carpeta de datos del agente, absoluta) y los
`var.*`. El token `{args}` entero se reemplaza por los argumentos extra del despliegue (`args.<rol>` o
`args.<pc>.<rol>`); una plantilla **sin** `{args}` rechaza argumentos extra. Cada MainServer guarda su WAL en
`{datos}/{corrida}/` (`--data {datos} --run {corrida}`); los logs de cada rol van a `{datos}/{corrida}/logs/<rol>.log`.

Roles de IA (ya con su línea de comando real):

```
rol.aicontroller-a.cmd={aicontroller_bin} servir --id A --datos {datos}/aicontroller-A {args}
rol.aicontroller-b.cmd={aicontroller_bin} servir --id B --datos {datos}/aicontroller-B --par {ctrl_a_par} {args}
rol.aiworker.cmd={aiworker_bin} --id {pc}-w1 --controlador {ctrl_a_workers} --controlador {ctrl_b_workers} {args}
```

`--par` basta ponerlo en uno de los dos controllers (aquí en B, que se conecta al puerto 7603 de A); el AIWorker se
conecta a los dos (puerto 7602 de cada uno, `arquitectura.md` §10) y su `--id` debe ser único (`{pc}-w1`). El almacén
del controller va en `{datos}/aicontroller-<id>` y no por corrida, porque ahí viven los modelos y datasets importados
(`aicontroller importar --datos <esa carpeta> ...`). Los demás parámetros (`--hilos`, `--credito`, `--cola`, ...) se
pasan por `args.aiworker=...` / `args.aicontroller-a=...` en el despliegue. Las direcciones de `ctrl_*` son las de
`arquitectura.md` §10 (PC2 y PC4); la tabla de IPs definitiva sigue pendiente (`pendientes.md`).

Para agregar otro rol no hay que tocar código: se añade `rol.<nombre>.cmd=...` al agente de su PC y una etapa al
despliegue.

### Despliegue (`despliegue-*.properties`)

```
algoritmo=vr  corrida=auto  token=...  puerto=7900  cluster=config/cluster-lan.properties
mainserver.rol=mainserver-{id}        nombre del rol de cada MainServer (para saber qué PC corre qué nodo)
pc.pc1.host=192.168.50.11             para las esperas  puerto:pc1:8080
etapa.1.nombre=mainservers
etapa.1.roles=pc1:mainserver-1,pc2:mainserver-2,...     pc:rol, separados por coma
etapa.1.espera=mainservers-activos    ninguna | pausa:<s> | mainservers-activos | puerto:<pc|host>:<n>   (varias con ;)
etapa.1.timeout=60
args.<rol>=...   args.<pc>.<rol>=...
```

`cluster` es el mismo formato que lee MainServer (`node.<id>=host:clientes:consenso:archivos`); la consola usa los
puertos de clientes para `STATE_REQ`. Orden del enunciado: MainServer → AIController → AIWorker → cámaras → clientes.
`mainservers-activos` espera `STATE_RESP` con `estado 1` de todos los MainServer iniciados hasta esa etapa. Antes de
lanzar nada, `arrancar` comprueba que todos los agentes estén conectados y que cada rol esté en la lista blanca de su PC.

## Uso: una aplicación, dos modos

```
consola/consola.sh            (Windows: consola\consola.bat)
```

Abre una ventana: se elige el **archivo de red** (por omisión `config/cluster.properties`, el único archivo de
configuración del sistema) y el **modo**. La aplicación reconoce qué PC es por su IP y propone el modo.

- **Líder** (la PC de `consola.lider`): abre la consola (Arrancar, Matar líder, Detener todo, roles, logs) y corre su
  propio agente. Arrancar ejecuta las etapas: MainServer en todas → AIController A y B (PCs de `ai.controller.1/2`)
  → AIWorker → cámara web → pasarela en la líder.
- **Suplente** (las demás): corre el agente de su PC y muestra si está conectado a la líder, sus roles y lo que la
  líder le ordena. Reconecta solo si la líder se reinicia. Cerrar la ventana detiene sus procesos.

La líder no entra a las otras PCs: cada integrante abre la aplicación en la suya y su agente se conecta a la líder
por TCP 7900; todas las órdenes van por esa conexión. Sin clics: `consola.sh --modo lider` o
`consola.sh --modo suplente` (con `--sin-ventana` si la PC no tiene sesión gráfica).

El archivo de red es el `cluster.properties` de MainServer con `consola.lider=<id>` y `consola.token=<texto>`
(opcionales `consola.ventanas=false`, `consola.workers=1,2,3`, `consola.camaras=1,2,3`). La configuración de cada
agente y el despliegue por etapas se generan en `data/consola/red/` al iniciar (`consola.app.Red`); los archivos
`agente-*.properties` y `despliegue-*.properties` que se describen abajo ya no se escriben a mano.

## Línea de tiempo (CSV)

`data/consola/<corrida>/linea-de-tiempo.csv`, columnas `evento,timestamp_ms,nodo,detalle` (ms de época del reloj de
la consola; varias invocaciones del CLI sobre la misma corrida añaden filas). Eventos: `arranque`, `etapa_inicio`,
`rol_iniciado`, `nodos_activos`, `etapa_lista`, `etapa_fallo`, `kill_enviado`, `kill_lider`, `lider_nuevo`,
`primer_commit`, `recuperacion_lider_ms`, `recuperacion_commit_ms`, `nodo_relanzado`, `convergencia`, `detener_rol`,
`detener_todo`, `timeout`.

### Formato exacto del CSV (lo lee el banco de pruebas de consenso)

- Codificación UTF-8, sin BOM; fin de línea `\n`; primera línea = cabecera literal `evento,timestamp_ms,nodo,detalle`
  (se escribe una sola vez; las aperturas posteriores del mismo archivo solo añaden filas).
- 4 columnas siempre. `evento`: texto (nombre de la tabla). `timestamp_ms`: entero, milisegundos desde la época Unix
  (`System.currentTimeMillis()` de la consola); es un único reloj, así que restar filas da tiempos reales.
  `nodo`: id del MainServer (entero) o vacío si el evento no es de un nodo. `detalle`: texto libre `clave=valor`
  separados por espacios (en `etapa_*` y `detener_rol`, texto libre).
- RFC 4180: un campo con coma o comilla va entre comillas dobles y las comillas internas se duplican; los saltos de línea
  del detalle se cambian por espacios (una fila = una línea). Las filas se escriben en orden de registro, que no siempre
  es orden de `timestamp_ms` (la sonda anota `primer_commit` desde su hilo).

| `evento` | `nodo` | `detalle` |
| --- | --- | --- |
| `arranque` | vacío | `despliegue=… algoritmo=… corrida=…` |
| `etapa_inicio` / `etapa_lista` / `etapa_fallo` | vacío | `<n> <nombre>` (`etapa_lista` añade ` ms=<duración>`; `etapa_fallo` añade `: motivo`) |
| `rol_iniciado` / `detener_rol` | id si el rol es un MainServer | `<pc>:<rol>` |
| `nodos_activos` | vacío | `n=<cantidad>` |
| `kill_enviado` / `kill_lider` | id del líder muerto | `pc=… rol=… algoritmo=… epoca=… confirmado=<índice antes del kill>` |
| `lider_nuevo` | id del líder nuevo | `epoca=… ronda=… confirmado=…` |
| `primer_commit` | vacío | `indice=<índice del log> via=sonda` (o `via=estado`) |
| `recuperacion_lider_ms` | id del líder nuevo | `ms=<lider_nuevo − kill_lider>` |
| `recuperacion_commit_ms` | vacío | `ms=<primer_commit − kill_lider>` |
| `nodo_relanzado` | id | `pc=… rol=…` |
| `convergencia` | vacío | `confirmado=<índice> hash=<16 hex>` |
| `timeout` | id o vacío | motivo |
| `detener_todo` | vacío | `despliegue=…` |

Tiempo de recuperación de una caída = `timestamp_ms` de `primer_commit` menos el de `kill_lider` (o directamente el
`ms=` de `recuperacion_commit_ms`). Ejemplo real (VR, 4 nodos en una PC):

```
kill_lider,1797181096553,1,pc=pc1 rol=mainserver-1 algoritmo=vr epoca=0 confirmado=30
lider_nuevo,1797181097966,2,epoca=1 ronda=0 confirmado=30
primer_commit,1797181098056,,indice=31 via=sonda
recuperacion_commit_ms,1797181098081,,ms=1503
```

`matar-lider`: (1) consulta `STATE_REQ` y elige al líder (`rol 2`: primario de VR, proponente de Tendermint, autor del
ancla de Narwhal, líder de la vista de HotStuff; si nadie es `rol 2`, el que nombra la mayoría en `idLíder`);
(2) `AG_KILL` al agente que lo corre; `kill_lider` se anota al recibir el `AG_OK`, con el proceso ya muerto;
(3) cada 25 ms consulta a los sobrevivientes y anota `lider_nuevo` cuando uno distinto del muerto es `rol 2`
con `idLíder` propio, o cuando la mayoría nombra a un mismo sobreviviente (hace falta en Tendermint en reposo, donde
el proponente solo es `rol 2` durante una ronda); (4) una **sonda** (hilo `sonda`, un `MANUAL_ENTRY` por `SUBMIT`
que sigue `REDIRECT` y reintenta) anota `primer_commit` con su `SUBMIT_OK`: es el primer commit que ve un cliente
después de la caída. Con `--sin-sonda` (hay carga externa del banco de pruebas) el primer commit se detecta porque el
índice confirmado de los sobrevivientes supera al del instante del kill (puede contar un commit que ya iba en vuelo).
Recuperación (D-20) = `timestamp(lider_nuevo) − timestamp(kill_lider)` y `timestamp(primer_commit) − timestamp(kill_lider)`;
la consola las deja ya calculadas en `recuperacion_lider_ms` y `recuperacion_commit_ms`. En Tendermint el proponente
rota por altura, así que "líder nuevo" casi nunca es lo que importa: usar `recuperacion_commit_ms`.

## Seguridad

- Lista blanca: el rol se busca primero en `rol.*.cmd`; cualquier otro nombre (incluidos `bash`, rutas o nombres con
  espacios) se rechaza con `ERROR 41` y no se lanza nada. Los argumentos extra solo entran donde la plantilla tiene
  `{args}`; `corrida` y `algoritmo` se validan (`[A-Za-z0-9._-]`, sin `..`); no hay shell, así que `;`, `$()`, etc.
  llegan al proceso como texto.
- Token: el `AG_HELLO` lleva el token y la consola lo compara en tiempo constante; si no coincide responde `ERROR 42`
  y cierra. **Límite:** el token viaja en claro (red de laboratorio) y solo autentica al agente ante la consola;
  un agente que se conecta a una consola falsa obedecería. Quien llegue al puerto 7900 con el token controla los
  roles de la lista blanca, nada más. Cambiar `cc4p1-demo` en los archivos de ejemplo.
- Firewall: abrir TCP 7900 en la PC de la consola (en Windows, `despliegue/abrir-puertos.ps1`, que ya incluye el 7900).

## Medición de procesos y límites

- CPU: `ProcessHandle.Info.totalCpuDuration()` del proceso y sus descendientes, entre dos muestras de 1 s; es
  **porcentaje de un núcleo** (100 = un núcleo; con varios hilos pasa de 100). La primera muestra sale 0.
- RAM (suma del proceso y sus descendientes): Linux `/proc/<pid>/status` (`VmRSS`); Windows una llamada a
  `tasklist /FO CSV /NH` cada 3 s (columna "Mem Usage" = working set; cuesta 100–400 ms; solo se leen dígitos para
  no depender del separador de miles); otros: `ps -o rss=`. Si el SO no deja leer, sale 0.
- `AG_STOP` usa `Process.destroy()`: SIGTERM en Linux. **En Windows `destroy()` es igual de brusco que
  `destroyForcibly()`** (el JDK no puede enviar Ctrl+C a un proceso hijo), así que allí STOP y KILL no se distinguen;
  el código de salida de un proceso detenido es 1.
- El agente conserva los procesos si se cae la conexión; con `agente.matar_al_salir=true` (por omisión) los mata
  al cerrarse con Ctrl+C o al terminar normalmente (no si se le hace `kill -9`).

## Hilos y candados

| Hilo | Dónde | Qué hace | Candado / estructura |
| --- | --- | --- | --- |
| `agente-conexion` | `Agente` | conecta con reintento (0,5 s a 10 s), lee tramas | `conexion`: solo ese hilo lee; `Tramas.candadoEscritura` hace atómica cada trama escrita |
| `agente-cmd` (pool, demonios) | `Agente` | ejecuta cada comando (kill y stop pueden tardar) | ninguno propio: usa el del rol |
| `muestreador` | `GestorProcesos` | mide CPU y RAM cada 1 s | escribe campos `volatile` de `ProcesoRol`; no toma candados |
| `lector-<rol>` | `ProcesoRol` | copia stdout+stderr al búfer circular y al log | `anillo` protege el búfer de líneas |
| (llamadores) | `GestorProcesos` | iniciar, matar, detener, reiniciar | `candados[rol]` serializa operaciones del mismo rol; `procesos` es un `ConcurrentHashMap` |
| `consola-aceptar` | `Consola` | `accept` | — |
| `consola-agente-<pc>` | `Consola`/`ConexionAgente` | un lector por agente; completa los futuros | `registro` protege el mapa de agentes y es el monitor de `esperarAgentes`; `pendientes` es un `ConcurrentHashMap` |
| `sondeo` (pool) | `SondeoNodos` | un `STATE_REQ` por nodo, en paralelo | sin estado compartido |
| `sonda` | `Orquestador.matarLider` | propone una entrada tras el kill | `AtomicLong tCommit`; `LineaDeTiempo` es synchronized |
| `gui-operaciones`, `gui-refresco`, EDT | `VentanaConsola` | operaciones (una a la vez), refresco periódico, componentes Swing | `AtomicBoolean refrescando`; los componentes solo se tocan desde el EDT |
| principal | `Cli` | ejecuta los comandos | — |

`LineaDeTiempo` (`synchronized`): atomiza cada fila y protege el archivo; cada fila se vacía a disco al escribirla.

## Decisiones propias (no están en `docs/`; ratificar)

1. **Puerto 7900.** `arquitectura.md` §10 lo llama "Agente de despliegue", pero D-17 dice que los agentes se
   conectan a la consola: aquí **la consola escucha en 7900** (configurable) y los agentes son clientes.
2. **Bienvenida:** tras un `AG_HELLO` válido la consola responde `AG_OK` con `reqId 0` (§9 exige `reqId` distinto de 0
   en peticiones; aquí es una respuesta sin petición). El agente no acepta órdenes hasta recibirlo.
3. **Errores:** se usa `ERROR` (`0x01`) con códigos propios `41` rol fuera de la lista blanca, `42` token inválido,
   `43` el rol ya corre, `44` el rol no está en ejecución o nunca se inició, `45` no se pudo lanzar o murió al
   arrancar (el mensaje trae las últimas líneas de su salida); `1` y `99` como en §1.2.
4. **`AG_STATUS_RESP`** lista todos los roles iniciados alguna vez por ese agente; `pid 0` = ya no corre. Los roles
   de la lista blanca nunca iniciados no aparecen (la consola los conoce por el `AG_HELLO`). §9 no tiene campo de
   estado ni de código de salida.
5. `AG_START` rechaza argumentos extra si la plantilla no tiene `{args}`; `AG_RESTART` repite algoritmo, corrida y
   argumentos del último `AG_START`; `AG_KILL`/`AG_STOP` sobre un rol que no corre dan `ERROR 44`
   (la consola lo ignora en `detener-todo`).
6. `AG_START` responde cuando el proceso ya lanzó y no murió en 300 ms.
7. Token único compartido por todos los agentes, en el archivo del despliegue y en el de cada agente.
8. La consola es independiente del código de `mainserver-java` (su propio códec de tramas y su propio lector de
   `STATE_RESP`, que sigue §1.2); lo único que comparte con él es el formato del archivo de cluster.
9. Línea de tiempo: eventos y sus nombres (arriba), `kill_lider` anotado al recibir el `AG_OK` del kill.

## Pendiente o con límites

- `--sin-ventana` (D-36) existe en `mainserver.node.Main`: el monitor del log se imprime en la salida del proceso (el
  log del rol) en lugar de abrir una ventana Swing. Las plantillas de MainServer llevan `{args}` y los despliegues lo
  pasan con `args.mainserver-1=--sin-ventana` (una línea por MainServer; ya está en `despliegue-local.properties`,
  `despliegue-local-ia.properties` y `despliegue-base-4pc.properties`). Sin la bandera, y con entorno gráfico, cada
  MainServer abre su ventana.
- Los cuatro algoritmos corren en el nodo Java (`Main.ENGINES`: `VrEngine`, `TendermintEngine`, `NarwhalEngine`,
  `HotStuffEngine`), así que `algoritmo=vr|tendermint|narwhal|hotstuff` funciona en el despliegue y su `STATE_RESP` se
  interpreta igual (§1.2). Falta medir el CSV de la línea de tiempo con Narwhal y HotStuff: las pruebas de la consola
  usan nodos falsos, no los motores reales.
- Roles de IA: sus plantillas son reales (arriba). La consola no reintenta ni vigila el par de controllers: si B arranca
  antes que A, es el propio controller el que reintenta la conexión. En esta PC de desarrollo el AIWorker no se pudo
  compilar con el g++ de Strawberry Perl (le falta `WSAPoll`); hace falta MinGW-w64 reciente o Linux.
- No probado: el despliegue en varias PCs reales ni el agente en Linux (solo Windows con Git Bash en esta entrega);
  el código usa solo APIs portables del JDK y `/proc` para la RAM en Linux (probado con un archivo de ejemplo).
- La GUI se comprobó con `doClick` programático, no con clics de una persona.
