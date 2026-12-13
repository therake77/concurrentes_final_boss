# Banco de pruebas de consenso (D-20)

Mide el consenso de `MainServer` aislado de la IA: cada transacción es **una `DETECTION` sintética de tamaño fijo**
(`idInstancia 0`, cámara 0, una caja) que se propone, se confirma y se aplica. Solo JDK 17+, sin dependencias y
sin clases de `mainserver-java` en tiempo de compilación (`Cable.java` es propio, como en `exactitud-n`).

```
./compilar.sh pruebas          # Windows: compilar.bat pruebas   (compila y corre las 41 pruebas)
```

Para correr contra un clúster local, antes: `cd ../../mainserver-java && ./build.sh`.
Desde `bench/consenso`:

```
java -cp build consenso.Principal --ayuda
java -cp build consenso.Principal --algoritmo vr,tendermint --cargas 1000,10000
```

Las carpetas `data/` (resultados, CSV, datos de las corridas) y `build/` no entran al zip.

## Ejemplos

```
# Las cuatro cargas de D-20, con corte de 10 minutos (por omisión) y en una red etiquetada
java -cp build consenso.Principal --algoritmo vr --cargas 1000,10000,100k,1m

# Corte de demostración: a los 5 s se corta; se informa el throughput parcial y la proyección ESTIMADA
java -cp build consenso.Principal --algoritmo vr --cargas 1m --corte-seg 5

# Tiempo de recuperación: mata al líder (o al id dado) cuando se confirmó el 30 % de la carga
java -cp build consenso.Principal --algoritmo vr --cargas 100k --matar lider
java -cp build consenso.Principal --algoritmo tendermint --cargas 10000 --matar 2 --matar-en 0.5

# Clúster ya arrancado (LAN/WiFi): el mismo cluster.properties que reciben las instancias
java -cp build consenso.Principal --config cluster.properties --algoritmo hotstuff --red lan --cargas 1000,10000

# Líneas de código por algoritmo respecto de VR
java -cp build consenso.LineasCodigo --csv data/lineas-codigo.csv
```

`--algoritmo` se pasa sin cambios a `--algorithm` de las instancias: sirve para `vr`, `tendermint`, `narwhal` y
`hotstuff` en cuanto existan. Con un clúster local, cada corrida (algoritmo × carga × repetición) arranca 4
instancias nuevas en `data/corridas/<fecha>-<alg>-<carga>/` con su propia carpeta de WAL (D-34), que se borra al
terminar (`--conservar-datos` la deja); quedan `cluster.properties`, `nodo-N.log` y `acks.csv`.

## Qué hace una corrida

1. Abre `--conexiones` conexiones (8) repartidas entre las instancias, con `CLIENT_HELLO` papel 5
   (`bench-<8 hex>`), y cada una hace un **sondeo**: un `SUBMIT` más que sigue los `REDIRECT` hasta confirmarse,
   para que la conexión quede en el nodo que acepta propuestas antes de empezar a contar. Esas entradas (una por
   conexión) quedan en el log y no cuentan.
2. Empieza el reloj. Cada conexión mantiene `--ventana` (64) `SUBMIT` sin responder y reclama transacciones de un
   contador común hasta completar la carga. `origen = bench-<8 hex>-<arranqueMs>`, `seq` creciente por conexión
   (`interfaces.md` §2.1).
3. `REDIRECT` o conexión perdida: se pasa al nodo indicado (o al siguiente de la lista) y se **reenvían con la
   misma entrada** todas las que estaban sin responder; el nodo es idempotente. `ERROR 5`: se reintenta la misma
   entrada con espera creciente (25 ms hasta 500 ms). Otro `ERROR`: rechazada, no se reintenta (columna `rechazadas`).
4. Termina al confirmar toda la carga, o **corta** al llegar a `--corte-seg` (600). Si corta: `throughput` es el
   parcial (confirmadas ÷ tiempo transcurrido) y `proyeccion_estimada_s` = carga ÷ throughput parcial, **estimada,
   no medida**. También corta, marcada `estancada` y sin proyección, si pasan `--estancada-seg` (60) sin confirmar nada.
5. Verifica: `STATE_REQ` a todas las instancias; espera a que igualen su `índiceConfirmado` y exige el mismo
   `hashHistorial`. `FALLA` (mismo índice, distinto hash) da código de salida 1.

## Columnas del CSV (`data/resultados.csv`, una fila por corrida, se agrega al final)

| Columna | Qué es |
| --- | --- |
| `algoritmo`, `red`, `carga`, `conexiones`, `ventana` | Parámetros. `red`: `loopback` (clúster local), `lan` o `wifi`. D-18: no mezclar redes en una tabla; filtrar por esta columna |
| `confirmadas`, `segundos`, `cortada` | `cortada`: `no`, `tiempo` o `estancada`. `segundos`: del arranque al último `SUBMIT_OK`, o hasta el corte |
| `throughput_cps` | confirmadas ÷ segundos |
| `proyeccion_estimada_s` | solo si `cortada = tiempo` (`-` si no): carga ÷ throughput parcial. Estimada |
| `p50_ms`, `p99_ms` | latencia de la primera escritura del `SUBMIT` a su `SUBMIT_OK`, percentil de rango más cercano. Un reintento no reinicia el reloj |
| `msgs_por_commit` | tramas nodo↔nodo **enviadas** por todas las instancias entre dos `STATE_REQ` (antes y después), ÷ avance del índice confirmado. Incluye latidos y tráfico de almacén de ese lapso. `n/d` si una instancia se reinició o murió |
| `bytes_por_commit` | **siempre `n/d`**: ver "Lo que no se puede medir hoy" |
| `cpu_pct`, `ram_mb` | solo con instancias locales o `--pids`; ver abajo. `n/d` si no |
| `verificador` | `OK`, `OK-parcial` (alguna instancia caída a propósito), `sin-converger` o `FALLA` |
| `rechazadas`, `reintentos`, `reconexiones` | contadores del generador |
| `recuperacion_ms` | con `--matar` o `--evento-falla`: de la falla al primer `SUBMIT_OK` de una transacción **enviada después de la falla**. `n/d` si no hubo falla |
| `silencio_max_ms` | mayor hueco entre dos commits seguidos de la corrida (también sin falla). Es la medida más robusta de una caída |
| `bytes_entrada`, `nodos`, `fecha` | tamaño del sobre enviado (108 B con las ids reales), instancias, hora local |

`data/resumen.txt` acumula el resumen legible de cada corrida (el que sale por pantalla).

## CPU y RAM

- **CPU**: `cpu_pct` = Σ (CPU del proceso al final − al empezar) ÷ tiempo transcurrido × 100, sobre las instancias
  (`ProcessHandle.Info.totalCpuDuration`, igual en Linux y Windows). 100 % = un núcleo entero, sumado entre las 4
  instancias. No incluye al generador de carga, que corre en la misma máquina en el clúster local.
- **RAM**: pico visto, cada 1 s, de la memoria residente, sumado entre instancias. Linux: `VmRSS` de
  `/proc/<pid>/status`. Windows: conjunto de trabajo ("Mem Usage") de `tasklist /FO CSV /NH`, que viene con el SO.
  Es memoria de procesos JVM: depende del tamaño de heap que la JVM se tome (`--jvm "-Xmx512m"` para fijarlo).
- Con instancias remotas no se mide (`n/d`). Con instancias locales lanzadas por otro medio: `--pids 1234,5678,…`.
- Un nodo relanzado por `--matar` tiene otro PID y no entra en la medida; la fila de una corrida con falla no trae
  `msgs_por_commit`.

## Recuperación

- **Clúster local**: `--matar lider|<id>` mata el proceso con `destroyForcibly` (como `KILL` de la consola, D-17)
  cuando se confirmó la fracción `--matar-en` (0.3) de la carga. `lider` = la instancia con `rol 2` en `STATE_RESP`
  (primario en VR, proponente de la ronda en Tendermint). Al terminar la carga relanza el nodo con su WAL (se reaplica
  desde el índice 1, D-34) y verifica que las 4 coinciden. `--sin-relanzar` lo omite.
- **Por qué dos columnas**: `recuperacion_ms` es el tiempo hasta el *siguiente* commit; en un algoritmo sin líder fijo
  (Tendermint) las otras instancias siguen confirmando enseguida y ese número es pequeño aunque cada vez que le toca
  proponer al nodo muerto haya una espera. `silencio_max_ms` lo muestra.
- **Clúster remoto**: matar procesos de otras PCs es de la consola de despliegue (D-17). Dos caminos, sin acoplarse a su
  formato:
  - `--evento-falla <epochMs|ISO-8601>` al lanzar el banco, con el sello de tiempo en que se va a provocar la falla
    (relojes sincronizados, D-19);
  - o después: cada corrida guarda `acks.csv` (commits por cubeta de 10 ms con hora de reloj). Con el sello que dejó la
    consola: `java -cp build consenso.Principal --analizar-falla data/corridas/.../acks.csv --evento-falla <sello>`.
    Resolución de 10 ms; los commits que ya venían en camino pueden acortar un poco el tiempo (la medida en vivo no
    tiene ese sesgo).

## Lo que no se puede medir hoy (hay que decidirlo)

- **Bytes por commit.** `STATE_RESP` lleva contadores de **tramas** por tipo (`Counters.java`), no de bytes, y no
  cuenta el tráfico de clientes. Con lo que expone el nodo solo se puede dar mensajes por commit. Medir bytes exige un
  cambio en `mainserver-java` (un contador de bytes por tipo en `Counters`/`Conn`) y subir la versión de
  `STATE_RESP`; no está hecho. Mientras tanto la columna dice `n/d`.

## Notas de interpretación

- **Generador de ventana fija (lazo cerrado).** Con `conexiones × ventana` transacciones siempre en vuelo, la
  latencia incluye la espera en la cola del servidor: es la del sistema saturado. Con ventana 1 y una conexión es la
  de un solo commit.
- **JIT.** Las JVM de las instancias arrancan frías en cada corrida; con carga 1 000 se mide también el arranque del
  JIT. `--calentamiento <n>` envía antes `n` transacciones que no se miden.
- **Generador y nodos en la misma máquina** (clúster local) compiten por CPU; las cifras locales son para comparar
  algoritmos entre sí y probar la herramienta, no para el informe de LAN/WiFi.
- Los valores de los motores (`vr.heartbeat`, `tendermint.timeout.*`) son los de omisión; `--prop clave=valor` los
  cambia en el `cluster.properties` local.
- Las cargas de 1 M llenan RAM y disco de las instancias (sin snapshots, D-34): la carpeta de WAL se borra al terminar.

## Hilos y candados (resumen; el detalle está en el Javadoc de cada clase)

- `Principal`: el principal orquesta. `inyector-falla` solo durante `--matar`.
- `Generador`: por conexión un escritor (`gen-<i>`: reclama, envía, reconecta) y un lector por sesión
  (`gen-lector-<i>`). El principal vigila el corte. Sin candados propios: `tickets` (atómico) reparte transacciones;
  `lat[]`/`ack[]` se escriben cada posición desde un solo hilo y se leen tras unir los hilos; `enVuelo` (mapa
  concurrente) y su `remove` deciden quién se queda con cada transacción; `ventana` (semáforo) limita las en vuelo.
- `Recursos`: `recursos-muestreo`, con el monitor de la instancia para sus mapas.
- `ClusterLocal`: sin hilos; `procesos` es un mapa sincronizado.

## Archivos

`src/consenso/`: `Cable` (tramas y mensajes, entrada sintética), `Generador`, `Verificador`, `ClusterLocal`,
`Recursos`, `Estadisticas`, `Salida` (CSV y resumen), `LineaTiempo` (`acks.csv`), `LineasCodigo`, `Nodo`, `Principal`.
`pruebas/consenso/Pruebas.java`: ejemplos de `interfaces.md` §2.7 y §1.2 y la entrada 24 del kit copiados tal cual,
percentiles y proyección, verificador y generador contra instancias simuladas (redirección, `ERROR 5`, corte,
estancamiento, caída a mitad de carga).
