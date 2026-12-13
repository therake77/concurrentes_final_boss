# HotStuff

Diseño de HotStuff para `MainServer` (Java, `mainserver-java/src/main/java/mainserver/hotstuff/`). Sigue el
**HotStuff básico** del artículo de Yin, Malkhi, Reiter, Gueta y Abraham (*HotStuff: BFT Consensus in the Lens of
Blockchain*, 2019, algoritmo 2) y fija lo que el artículo deja libre: el bloque, el certificado de quórum, las
tramas, los registros del WAL, los plazos del marcapasos, el reparto de entradas y la puesta al día. Es el
algoritmo «extra» de D-5 (CFT: VR; BFT: Tendermint; DAG: Narwhal; HotStuff), con número de algoritmo `5` y
tramas `0xE0–0xEF` (`interfaces.md` §1.1). Reutiliza de Tendermint las rotaciones por ids ordenados, los quórums
(`q = ⌊2n/3⌋ + 1`, `d = ⌊n/3⌋ + 1`), los plazos con crecimiento lineal por ronda, el reparto de entradas por
`TX`, el reenvío al restablecerse una conexión y la puesta al día con `d` pares iguales (`docs/` de Dog,
`tendermint.md`).

> Estado: **borrador del responsable (Jarem) para ratificar por el equipo.** Todo lo que este documento decide es
> interno de HotStuff (sus mensajes, plazos y estructuras); no cambia ningún contrato de `interfaces.md` ni de
> `maquina-estados.md`.

Se apoya en `interfaces.md` (convenciones §1, `STATE_RESP` §1.2, cliente §2), `decisiones.md` (D-5, D-20, D-22,
D-34, D-37) y `maquina-estados.md` (qué hace el nodo con lo confirmado).

## 0. Modelo y diferencias con el artículo

HotStuff ordena bloques con tres rondas de votos por vista. Un **certificado de quórum** (QC) prueba que `q`
nodos votaron una fase. Cada vista tiene un líder; cuando falla, los nodos pasan a la vista siguiente y su líder
continúa desde el QC más alto (`highQC`). El líder rota por vista, no se elige.

| Artículo | Aquí | Motivo |
| --- | --- | --- |
| Votos con firma de umbral; el QC es una firma agregada | **Sin firmas.** El QC es la lista de ids de los votantes. La identidad de cada voto es la de su conexión autenticada por el saludo (`NODE_HELLO`) | Igual que Dog y Tendermint: Ed25519 o firmas de umbral habría que escribirlas a mano (D-22) |
| Tolera `f` nodos bizantinos | **Solo se garantiza con caídas y pérdida de mensajes** (límite explícito, abajo) | D-22: el nodo bizantino no se requiere |
| Un comando por nodo | Un **bloque** con un lote de entradas (batching) | Mejora el desempeño con carga (D-20) |
| El líder de cada vista cambia solo por fallo (`nextView`) | El líder rota **en cada decisión** y en cada plazo vencido: `líder(v) = ids[v mod n]` | D-5: «líder rotativo por vista»; reparte la carga de proponer |
| Los comandos llegan al líder | Cada nodo reparte a todos las entradas de sus clientes (`TX`), como Tendermint | El líder cambia en cada bloque; no se puede redirigir a un líder que no dura (§9) |
| Marcapasos no especificado | Plazo por vista `base + ronda × delta`, **solo si hay trabajo**; salto de vista con `d` pares adelante | Reutiliza el patrón de Tendermint (§6) |
| Estado en memoria | WAL con bloques, `prepareQC`, `lockedQC` y decisiones (§7) | Sobrevivir a reinicios sin romper la seguridad |

**Límite explícito: sin nodos bizantinos.** Sin firmas, un QC no se puede verificar: una réplica solo comprueba
que tenga la forma correcta (`≥ q` ids distintos y conocidos de la fase y vista que corresponden) y confía en que
el líder lo armó con votos que sí recibió. Un líder bizantino podría inventar un QC y los demás lo creerían, así que
HotStuff aquí **no es tolerante a fallas bizantinas** aunque conserve su estructura (tres fases, bloqueo,
`safeNode`). Sí tolera, con `n = 4`, la caída de un nodo (`f = 1`), reinicios con el WAL intacto, conexiones que
se cortan y la pérdida de tramas al cortarse, que es lo que pide la demostración («matar al líder»). Convertirlo en
BFT exige firmas por voto y QC verificables; es el mismo límite que Tendermint tiene en el repositorio.

**Fuera de alcance:** firmas, evidencia de mala conducta, cambio de miembros, pesos de voto distintos, HotStuff
encadenado (*pipelined*) y optimizaciones de latencia de dos fases.

## 1. Parámetros

Claves del archivo de configuración, en milisegundos salvo que se indique. Con 4 nodos, `ctx.getLong` las lee con su
valor por defecto si faltan.

| Clave | Por defecto | Uso |
| --- | --- | --- |
| `hotstuff.timeout.view` | `1000` | plazo base de una vista **con trabajo** |
| `hotstuff.timeout.view.delta` | `500` | se suma por cada plazo vencido seguido (`ronda`) |
| `hotstuff.catchup.interval` | `500` | separación mínima entre dos `SYNC_REQ` |
| `hotstuff.block.maxBytes` | `262144` | tope de bytes de entradas que el líder pone en un bloque |
| `hotstuff.sync.maxBytes` | `524288` | tope de bytes de bloques de una `SYNC_RESP` (al menos uno) |

- `plazo(r) = hotstuff.timeout.view + r × hotstuff.timeout.view.delta`, con `r` = `ronda` (plazos vencidos desde
  la última decisión). Se reinicia al decidir.
- `ClusterSmoke` usa `hotstuff.timeout.view=600`, `.delta=200` y `catchup.interval=150`.
- **Umbrales**, con `n` nodos de igual peso:
  - **quórum** `q = ⌊2n/3⌋ + 1` (3 de 4): tamaño de un QC y de un conjunto de `NEW_VIEW`;
  - **débil** `d = ⌊n/3⌋ + 1` (2 de 4): entre `d` nodos hay al menos uno correcto; se usa para saltar de vista y para
    aceptar bloques decididos por puesta al día.
- **Líder:** con los ids de la configuración ordenados (`ids[0..n-1]`), `líder(v) = ids[v mod n]`. La primera
  vista es la 1 y su líder es `ids[1]` (el nodo 2, igual que el proponente de la altura 1 de Tendermint).

## 2. Visión general del protocolo

Una vista decide, si todo sale bien, **un bloque**. Las réplicas hablan solo con el líder (estrella):

| Fase | Líder → réplicas | Réplicas → líder | Qué cambia en la réplica |
| --- | --- | --- | --- |
| NEW-VIEW | | `NEW_VIEW(v, prepareQC)` | entran a la vista `v`; el líder junta `q` y toma el `highQC` |
| prepare | `PREPARE(v, ancestros, b)` | `VOTE(v, prepare, id b)` | guardan `b` (WAL `BLOQUE`) si `safeNode(b)`; el líder arma el `prepareQC` |
| pre-commit | `PRE_COMMIT(v, prepareQC)` | `VOTE(v, pre-commit, id b)` | `prepareQC := qc` (WAL `QC_PREPARE`); el líder arma el `precommitQC` |
| commit | `COMMIT(v, precommitQC)` | `VOTE(v, commit, id b)` | `lockedQC := qc` (WAL `QC_BLOQUEO`); el líder arma el `commitQC` |
| decide | `DECIDE(v, commitQC)` | | ejecutan `b` y sus ancestros; pasan a la vista `v + 1` |

Diagramas: `docs/diagramas/protocolo-hotstuff.svg` (vista sin fallas) y
`docs/diagramas/protocolo-hotstuff-falla.svg` (el líder cae tras el `prepareQC`, plazo, `NEW_VIEW` con `highQC` y
decisión en la vista siguiente).

## 3. Estructuras

### 3.1 Bloque

```
bloque = u64 altura | sha padre | u64 vista | QC justify | u32 n | n × bytes entrada
idBloque = SHA-256(bloque)
```

- `altura` ≥ 1: el hijo del génesis tiene altura 1 y `padre` = 32 ceros (el **génesis**, que no se guarda).
- `justify` es el QC de la fase *prepare* que respalda al **padre**: `justify.idBloque == padre`. Para la altura 1 es el
  QC génesis.
- `vista` es la vista en la que el líder lo propuso. El id cubre todos los campos, así que dos propuestas distintas
  nunca comparten id.
- **Bloque bien formado** (lo comprueba cada nodo igual): se decodifica exacto (sin bytes de más), `altura ≥ 1`,
  `vista ≥ 1`, cada entrada mide de 1 a 1 000 000 B y el bloque mide a lo sumo **1 040 000 B** (cabe en una trama
  con los campos del mensaje). Puede tener 0 entradas: el líder lo usa para decidir un bloque ya preparado cuando no
  hay entradas nuevas (§5.1). Un bloque vacío no agrega nada al log.
- Al decidir un bloque, sus entradas se agregan al log en orden con los índices siguientes. **No se inventan entradas
  de relleno**: no hay entradas vacías en el log (`maquina-estados.md` §3 las reserva a algoritmos que las necesiten).

### 3.2 Certificado de quórum (QC)

```
qc = u8 fase | u64 vista | sha idBloque | u16 n | n × u8 votante        (votantes en orden estrictamente creciente)
```

- `fase`: `1` prepare, `2` pre-commit, `3` commit.
- **QC válido** (lo que se comprueba, no más: no hay firmas): `n ≥ q`, ids distintos y de la configuración, y `fase` y
  `vista` coherentes con el mensaje que lo trae. El **QC génesis** (`fase 1`, `vista 0`, `idBloque` de 32 ceros,
  `n = 0`) es válido solo como QC de fase 1.
- Tamaño con 3 votantes: 50 B (47 B el génesis).

### 3.3 Estado del nodo

| Variable | Persistente | Inicial | Significado |
| --- | --- | --- | --- |
| bloques decididos | sí (`BLOQUE` + `DECIDIDO`) | ninguno | uno por altura desde 1; forman el log |
| bloques no decididos | sí (`BLOQUE`) | ninguno | los que extienden la punta decidida y aún no se decidieron |
| `prepareQC` (`highQC`) | sí (`QC_PREPARE`) | QC génesis | el QC de *prepare* de mayor vista que este nodo conoce |
| `lockedQC` | sí (`QC_BLOQUEO`) | QC génesis | el QC de *pre-commit* de mayor vista: el bloqueo |
| `vista` | se deduce | `1 + mayor vista del WAL` | vista actual |
| `ronda` | no | `0` | plazos vencidos desde la última decisión |
| `fase` | no | `0` | última fase en la que este nodo votó en la vista (`0` a `3`) |
| `bloqueVista` | no | nada | propuesta que aceptó en la vista |
| `mempool` | no | vacía | entradas por ordenar en orden de llegada, sin repetir (clave: SHA-256) |

## 4. Tramas (`0xE0–0xEF`)

Convenciones de `interfaces.md` §1: enteros sin signo big-endian, `bytes` = `u32 largo` + datos, `sha` = `bytes` de
32 B. Un `idBloque` o un `padre` siempre viaja como `sha`.

| Tipo | Nombre | Sentido | Carga |
| --- | --- | --- | --- |
| `0xE0` | `NEW_VIEW` | réplica → líder de `vista` (por plazo: a todos) | `u64 vista`, `QC prepareQC`, `u32 n`, `n × bytes bloque` (los no decididos del emisor, de menor a mayor altura) |
| `0xE1` | `PREPARE` | líder → réplicas | `u64 vista`, `u32 n`, `n × bytes ancestro`, `bytes bloque` (los ancestros son los no decididos entre la punta decidida y el padre, del más viejo al más nuevo) |
| `0xE2` | `PRE_COMMIT` | líder → réplicas | `u64 vista`, `QC prepareQC` |
| `0xE3` | `COMMIT` | líder → réplicas | `u64 vista`, `QC precommitQC` |
| `0xE4` | `DECIDE` | líder → réplicas | `u64 vista`, `QC commitQC` |
| `0xE5` | `VOTE` | réplica → líder | `u64 vista`, `u8 fase` (1, 2 o 3), `sha idBloque` |
| `0xE6` | `TX` | cualquiera → todos | `bytes entrada` |
| `0xE7` | `SYNC_REQ` | cualquiera → todos | `u64 desdeAltura` |
| `0xE8` | `SYNC_RESP` | respuesta a `SYNC_REQ` (misma conexión) | `u64 vista` (la actual del que responde), `u64 desdeAltura`, `u32 n`, `n × bytes bloque` (decididos desde esa altura, en orden) |
| `0xE9–0xEF` | reservado | | |

- **Conexiones:** `SYNC_RESP` vuelve por la conexión por la que llegó `SYNC_REQ`. Todas las demás son mensajes
  sueltos que cada nodo envía por la conexión que abrió hacia el destino (`PeerNetwork`).
- **Quién puede mandar qué.** `PREPARE`, `PRE_COMMIT`, `COMMIT` y `DECIDE` de la vista `v` solo valen si vienen del
  `líder(v)`; los `VOTE` solo los cuenta el `líder(v)`. Una trama de otro emisor para esa vista se ignora.
- **Un voto por emisor.** El líder cuenta, por fase, el primer voto de cada nodo por el bloque de su propuesta.
- **Vistas.** Una trama de una vista menor que la actual se ignora (salvo `DECIDE`, cuyo QC vale siempre, y
  `SYNC_*`). Una de una vista mayor con forma válida de quien tiene derecho a mandarla **hace saltar** a esa
  vista (§6.2).
- Una carga que no se puede decodificar exacta se ignora y se anota (los pares son el mismo código Java).

## 5. Reglas

### 5.1 El líder (vista `v`, `líder(v) = yo`)

1. **Reunir `q` `NEW_VIEW`** de la vista `v` (el propio cuenta). Si recibe `q − 1` ajenos estando en una vista menor,
   salta a `v` (§6.2). Guarda los bloques no decididos que traen (los que enlazan con su punta decidida).
2. **highQC** = el `prepareQC` de mayor vista entre los `NEW_VIEW`. Su bloque es el **padre**. Si no lo conoce (va
   atrasado), no propone: pide la puesta al día (§8) y reintenta al avanzar.
3. **Armar** el bloque hijo: `altura = padre.altura + 1`, `justify = highQC`, `vista = v`. Entradas: las de la mempool
   en orden de llegada, **sin las que ya están en un ancestro no decidido**, hasta `hotstuff.block.maxBytes` y de modo
   que el `PREPARE` quepa en una trama (1 MiB). Al menos una si no hay ancestros no decididos.
4. **Propone solo si hay algo que ordenar:** entradas nuevas **o** ancestros no decididos (en ese caso el bloque
   puede ir vacío y sirve para decidir el pendiente). Si no, espera: el quórum de `NEW_VIEW` queda listo y el
   primer `TX` o `SUBMIT` dispara la propuesta. No hay vistas ni plazos sin trabajo (§6.1).
5. **Fase prepare:** acepta su propia propuesta como réplica (guarda y escribe el `BLOQUE`, cuenta su voto) y difunde
   `PREPARE(v, ancestros, bloque)` después del `fsync`.
6. **Fases siguientes:** con `q` `VOTE` de la fase `f` por su bloque, arma el QC (los ids de los votantes, ordenados)
   y difunde `PRE_COMMIT`, `COMMIT` o `DECIDE`; también procesa ese mensaje como réplica. Cada QC reinicia el plazo.
7. Un `VOTE` de otra vista, de otro bloque, de una fase repetida o de un nodo ya contado se ignora.

### 5.2 La réplica

```
PREPARE(v, ancestros, b)  de líder(v), v ≥ vista:
    comprobar forma: b.vista == v, b.justify es un QC válido de fase 1 con justify.vista < v,
    la cadena ancestros + b enlaza (padre = id del anterior, altura +1)
    si v > vista: pasar a la vista v                                      (§6.2)
    si fase ≥ 1: ignorar (reenvío)
    guardar los bloques desconocidos; cada uno debe descender de la punta decidida:
        si falta el árbol (atraso): pedir puesta al día y no votar
        si contradice lo decidido: ignorar
    si safeNode(b): escribir BLOQUE (los nuevos), fase = 1, enviar VOTE(v, prepare, id b) al líder
PRE_COMMIT(v, qc)  de líder(v), qc válido de fase 1, qc.vista == v:
    (saltar si v > vista); si fase ≥ 2: ignorar
    si qc.vista > prepareQC.vista: prepareQC = qc; escribir QC_PREPARE
    fase = 2; enviar VOTE(v, pre-commit, qc.idBloque)
COMMIT(v, qc)  de líder(v), qc válido de fase 2, qc.vista == v:
    (saltar si v > vista); si fase ≥ 3: ignorar
    si qc.vista > lockedQC.vista: lockedQC = qc; escribir QC_BLOQUEO
    fase = 3; enviar VOTE(v, commit, qc.idBloque)
DECIDE(v, qc)  de líder(v), qc válido de fase 3, qc.vista == v:
    decidir el bloque de qc y sus ancestros no decididos (§5.4)
    si v ≥ vista: ronda = 0; pasar a la vista v + 1 (enviar NEW_VIEW al líder siguiente)
```

Los votos salen después del `fsync` de lo que escribieron (§7.2). Una réplica puede votar `PRE_COMMIT` o `COMMIT`
sin haber votado la fase anterior (se le perdió la trama): el QC prueba que `q` nodos ya votaron.

### 5.3 `safeNode`

Una réplica vota `PREPARE(b)` si y solo si:

```
safeNode(b, justify) =  b extiende al bloque de lockedQC        (descendencia por padres, no solo por altura)
                     o  justify.vista > lockedQC.vista          (un QC más nuevo que el bloqueo libera el voto)
```

- **Seguridad (por qué basta):** un bloque `b` decidido en la vista `w` tiene un `commitQC`, o sea `q` nodos con
  `lockedQC = (w, b)`. Cualquier propuesta posterior que no extienda a `b` necesita un `justify.vista > w`; pero un QC de
  *prepare* de una vista mayor que `w` exige `q` votos de *prepare*, y entre esos `q` y los `q` bloqueados hay un nodo
  común que solo vota si extiende a `b` o si ya vio un QC más nuevo. Por inducción sobre las vistas, todo QC posterior
  a `w` es de un bloque descendiente de `b`. Dos nodos nunca deciden bloques en conflicto.
- Los votos son únicos por (vista, fase): `fase` solo crece dentro de una vista y la vista solo crece (también tras un
  reinicio, §7.3). Un `lockedQC` no desaparece al reiniciar (se relee del WAL).
- Si la propuesta falla `safeNode`, la réplica no vota y lo anota; la vista vence por plazo y sigue otro líder.

### 5.4 Decidir

`decidir(b)`: la cadena de `b` hasta la punta decidida se decide en orden de altura. Para cada bloque: agregarlo a los
decididos, escribir `DECIDIDO(altura, idBloque)` (sin esperar `fsync`: la decisión ya es definitiva en el clúster),
entregar sus entradas a la máquina de estados **en orden y sin huecos desde el hilo del motor**, y quitarlas de la
mempool. Después se descartan los bloques no decididos que ya no descienden de la nueva punta.

## 6. Vistas y plazos (marcapasos)

### 6.1 Plazos solo con trabajo

Hay **trabajo** si la mempool no está vacía, si el nodo aceptó una propuesta en la vista y no se decidió, o si su
`prepareQC` apunta a un bloque no decidido (un pendiente por cerrar). Sin trabajo **no hay plazos**: el clúster en
reposo no gasta vistas (como la espera de altura de Tendermint). Con trabajo, al entrar a una vista, al llegar una
entrada y cada vez que la vista avanza una fase se arma `plazo(ronda)`.

Al vencer, el nodo (si sigue habiendo trabajo): `ronda += 1`, pasa a la vista `v + 1` y **difunde a todos** su
`NEW_VIEW(v + 1, prepareQC, no decididos)`. Al decidir, `ronda = 0` y el `NEW_VIEW` va **solo** al líder siguiente.

### 6.2 Salto de vista

Cada trama de HotStuff válida de un par es una pista de que está al menos en su vista. Se guarda la mayor por par.
Si **`d` pares distintos** están en una vista `t` mayor que la propia, se salta a `t` (el `d`-ésimo mayor de las
vistas ajenas, como la regla 55 de Tendermint). Además:

- el líder de `v` salta a `v` al tener `q − 1` `NEW_VIEW` ajenos de esa vista;
- una réplica salta a `v` al recibir de `líder(v)` un `PREPARE`, `PRE_COMMIT` o `COMMIT` válido de esa vista;
- `SYNC_RESP` lleva la vista de quien responde: así un nodo que reinicia (o que estuvo desconectado) alcanza la vista
  del clúster aunque no haya tráfico.

Saltar es siempre seguro: es lo mismo que haber vencido el plazo. Las pistas de un par se olvidan al caerse su conexión.

### 6.3 Reenvío

TCP no pierde tramas mientras la conexión vive; se pierden cuando se cae. Por eso, al **abrir (o reabrir) la conexión
saliente** con un par, el nodo le reenvía las tramas de la **vista actual** que le tocaban (`NEW_VIEW`, `PREPARE`,
`VOTE`, …) y pide la puesta al día (§8). Los receptores toleran repetidos (un voto por emisor; `fase` evita
revotar). Solo se guardan las tramas de la vista actual.

## 7. WAL

### 7.1 Registros (`wal.md`; algoritmo `5` en la cabecera)

| `tipo` | Nombre | Carga | Efecto al releer |
| --- | --- | --- | --- |
| `1` | `BLOQUE` | `bytes bloque` | el bloque queda conocido (decidido si hay `DECIDIDO`; si no, no decidido) |
| `2` | `QC_PREPARE` | `QC` | `prepareQC` = el de mayor vista |
| `3` | `QC_BLOQUEO` | `QC` | `lockedQC` = el de mayor vista |
| `4` | `DECIDIDO` | `u64 altura`, `sha idBloque` | agrega ese bloque a la cadena decidida; `altura` consecutiva desde 1 |

- Cada bloque se escribe **una sola vez**: al guardarlo (antes de votar, al aceptar un `NEW_VIEW`, o al decidirlo por
  puesta al día). `DECIDIDO` solo lo señala.
- No hay registro de vista: la vista **no necesita** ser persistente. Todo voto deja antes un registro con su vista
  (`BLOQUE` con su `vista`, `QC_PREPARE`, `QC_BLOQUEO`), así que al reiniciar se entra a la mayor vista escrita **más
  uno**, y el nodo nunca vota dos veces en una vista.

### 7.2 Durabilidad (regla de oro de `wal.md`)

| Registro | Debe ser duradero antes de… |
| --- | --- |
| `BLOQUE` | enviar el `VOTE` de *prepare* (y cualquier trama posterior) |
| `QC_PREPARE` | enviar el `VOTE` de *pre-commit* |
| `QC_BLOQUEO` | enviar el `VOTE` de *commit* |
| `DECIDIDO` | nada: aplicar no espera, la decisión ya es definitiva en el clúster; si se pierde, el nodo la vuelve a aprender por `SYNC_*` (§8) |

Todo lo que sale después de un registro pendiente espera su `fsync` (`DurableOutbox`). Por bloque, cada nodo escribe
2 a 4 registros con `fsync` en el camino crítico (uno por fase).

### 7.3 Arranque y reinicio

1. Releer el WAL: reconstruye los bloques, la cadena decidida (cada `DECIDIDO` debe ser el hijo de la punta anterior),
   `prepareQC` y `lockedQC` (el de mayor vista de cada tipo). Los bloques no decididos que siguen descendiendo de la
   punta quedan; los demás se descartan.
2. **Reentregar a la máquina de estados todas las entradas decididas desde el índice 1** (D-34, sin snapshots). La
   máquina de estados descarta lo ya visto por su clave de idempotencia.
3. `vista` de arranque = mayor vista de los registros + 1 (1 si el WAL está vacío). `ronda = 0`.
4. Saludo con los pares. Al pasar a *activo*: entra a su vista (envía `NEW_VIEW` al líder) y envía `SYNC_REQ` (§8).
5. La mempool empieza vacía: las entradas que solo estaban en este nodo se pierden y sus clientes reintentan al
   vencer `client.request.timeout`.

Un WAL con la cola dañada se trunca (lo hace `Wal.open`); lo que se pierde al final se vuelve a aprender.

## 8. Puesta al día

Un nodo atrasado (reiniciado, desconectado o sin la propuesta que le correspondía) pide los bloques **decididos** que
le faltan con `SYNC_REQ(alturaDecidida + 1)` a todos los demás. Lo hace:

- al pasar a *activo*;
- al restablecerse **cualquier** conexión de consenso con un par, en cualquiera de los dos sentidos;
- al recibir un `DECIDE` o un `PREPARE` cuyo bloque o ancestros no puede enlazar con su punta decidida;
- al encontrar que el padre del `highQC` no lo conoce (siendo líder);

con no más de un `SYNC_REQ` cada `hotstuff.catchup.interval` (uno que cae dentro del intervalo se envía al terminar
este). Tras decidir bloques por esta vía se vuelve a pedir **sin esperar el intervalo**, por si la respuesta venía
llena.

**Responder** a `SYNC_REQ(h)`: si `1 ≤ h ≤ alturaDecidida + 1`, devuelve `SYNC_RESP(vista, h, bloques decididos
h, h+1, …)` hasta `hotstuff.sync.maxBytes` (al menos uno; `n = 0` si no hay). Si `h` es mayor, nada.

**Aceptar bloques:** se junta, por altura, el bloque recibido de cada par. Se decide la altura `alturaDecidida + 1`
cuando **`d` pares distintos enviaron exactamente los mismos bytes** y el bloque enlaza con la punta decidida. Entre
`d` pares hay al menos uno correcto, y uno correcto solo envía bloques decididos. Luego se sigue con la altura
siguiente con lo que ya se tenga.

Efectos: escribe `BLOQUE` y `DECIDIDO`, entrega las entradas, `ronda = 0`.

## 9. Clientes (`propose`)

- **Cualquier nodo acepta `propose()`.** Nunca falla con `NotLeaderException` ni responde `REDIRECT`:
  el líder rota en cada bloque, así que un `REDIRECT` a «el líder» quedaría viejo antes de llegar y el cliente
  rebotaría. Es la misma decisión que Tendermint (que tampoco redirige) y consistente con el núcleo, que ya trata
  cualquier otra falla del motor como `ERROR 5` y reintenta. `clientLeaderHint()` devuelve `0` (no hay líder fijo).
- **Reparto:** `propose` agrega la entrada a la mempool (si no estaba) y la difunde con `TX`. Al recibir un `TX` solo
  se agrega a la mempool (no se retransmite). Así el líder de la vista siguiente ya la tiene y no se pierde si el
  líder actual cae (a diferencia de reenviar solo al líder).
- **Entradas inválidas** (menos de 1 o más de 1 000 000 B): el futuro falla con `IllegalArgumentException`; el núcleo
  ya las filtra antes.
- **Qué índice devuelve el futuro.** El futuro de `propose(e)` termina con el índice del log en el que **se entrega la
  primera entrada de bytes iguales a `e` después de la llamada** (igual que Tendermint). Si la entrada ya estaba
  decidida antes (un cliente que reintenta tras un `SUBMIT_OK` perdido), la nueva `propose` la reparte otra vez, se
  ordena de nuevo y el futuro termina con el índice **de esa nueva posición**, que la máquina de estados marca
  `DUPLICADO` (`maquina-estados.md` §3). Como el núcleo responde al cliente con el índice y el resultado de la
  **original** (`Applier`: `originalIndex`), el cliente no ve la diferencia. Varias `propose` de los mismos bytes
  terminan juntas con el mismo índice. Los duplicados **no se filtran** en el motor: el líder excluye solo las
  entradas que ya están en un ancestro no decidido de su propia cadena.
- Sin quórum, la entrada queda en las mempools sin decidirse; el cliente no recibe respuesta y reintenta al vencer
  `client.request.timeout`.

## 10. Vivacidad: qué pasa si el líder cae

Demostración «matar al líder (HotStuff)»: el líder de la vista (`rol 2` en `STATE_RESP`) cae, y se sigue.

1. **En reposo** nadie tiene plazos; los demás nodos siguen en la vista `v` con el líder caído.
2. Llega una entrada a cualquier nodo: la reparte por `TX`, **los 3 nodos vivos arman su plazo** `plazo(0)` y el líder
   caído no propone.
3. Vence el plazo (≈ `hotstuff.timeout.view`, 1 s por defecto): cada nodo pasa a `v + 1`, difunde `NEW_VIEW(v + 1,
   prepareQC, no decididos)`; el líder de `v + 1` (vivo, porque `ids` rota) reúne `q = 3` con el propio, toma el
   `highQC` y propone. Con `n = 4` y un nodo caído, `q = 3` son exactamente los vivos: todos deben estar en la vista.
4. Si hay un bloque **ya preparado** (QC de *prepare*) que no se decidió, el líder nuevo **lo extiende** (el `highQC`)
   y su decisión lo decide con él; si había un bloqueo, `safeNode` lo respeta. Es el caso del segundo diagrama.
5. Una de cada `n` vistas le toca al nodo caído y cuesta un plazo completo más (el `NEW_VIEW` ya está en `v + 1`):
   latencia máxima de recuperación ≈ `hotstuff.timeout.view` + 4 fases; un nodo de la demostración que cae y vuelve
   no necesita acción manual.
6. **Qué falla y qué no:** no hay elección ni mensaje de consenso entre nodos para «votar» al líder; la rotación es
   una función de la vista. Con 2 nodos caídos no hay `q` y nadie decide (no se corrompe nada; las vistas suben con
   los plazos crecientes y todo sigue al volver un nodo). Con una **partición 3-1**, el lado de 3 sigue; el aislado se
   atrasa y al volver salta de vista (§6.2) y se pone al día (§8).
7. **Reinicio del nodo caído:** relee el WAL, reentrega lo decidido, entra a `1 + mayor vista escrita`, pide `SYNC_REQ`,
   recibe la vista del clúster en las `SYNC_RESP` y salta a ella (con `d` respuestas); decide con `d` pares iguales
   lo que le falte.

## 11. `STATE_RESP`

| Campo | Valor en HotStuff |
| --- | --- |
| `algoritmo` | `5` |
| `rol` | `2` si `líder(vista) == yo`; `0` en los demás casos (en reposo también: sirve para saber a quién matar) |
| `época` | `vista` (`0` antes de pasar a *activo*) |
| `ronda` | `ronda` (plazos vencidos seguidos desde la última decisión) |
| `idLíder` | `líder(vista)` (`0` antes de pasar a *activo*) |
| `índiceConfirmado` | última entrada aplicada |
| `últimoÍndice` | igual a `índiceConfirmado` (el log solo tiene entradas decididas) |

## 12. Complejidad (para el banco de pruebas, D-20)

Con `n` nodos, `B` entradas por bloque y un bloque decidido en una vista sin fallas:

| Concepto | Tramas por bloque | Con `n = 4` |
| --- | --- | --- |
| `NEW_VIEW` (al líder siguiente) | `n − 1` | 3 |
| `PREPARE`, `PRE_COMMIT`, `COMMIT`, `DECIDE` | `4 (n − 1)` | 12 |
| `VOTE` (tres fases) | `3 (n − 1)` | 9 |
| **Total por bloque** | **`8 (n − 1)`** | **24** |
| `TX` por entrada | `n − 1` | 3 |
| **Por entrada con lotes de `B`** | `8 (n − 1) / B + (n − 1)` | `24 / B + 3` |

- Es **lineal en `n`** (Tendermint: `n²`, 27 tramas por bloque con 4 nodos), a costa de **4 viajes de ida y vuelta**
  por bloque (`NEW_VIEW`, prepare, pre-commit, commit) más el reparto de la entrada, frente a 2 de Tendermint.
  Con carga, el lote `B` amortiza las 24 tramas y el `fsync` de cada fase.
- **Bytes por bloque** (con 3 votantes por QC; encabezado de trama de 5 B): por réplica `67 + (21 + |bloque|) + 50 + 63 + 50 + 63 +
  50 + 63 = 427 + |bloque|`, o sea `(n − 1) × (427 + |bloque|)` en total, con `|bloque| = 8 + 36 + 8 + 50 + 4 + Σ (4 + |entrada|)` = `106 + Σ (4 + |entrada|)`.
- **`fsync` por bloque** en el camino crítico: 3 (uno por fase de votación; el `NEW_VIEW` y el `DECIDE` no esperan).
- **Cambio de vista:** un plazo vencido cuesta `n (n − 1)` tramas `NEW_VIEW` (difusión de los `n` nodos) en vez de `n − 1`.
- Mensajes de la puesta al día: `n − 1` `SYNC_REQ` y hasta `n − 1` `SYNC_RESP` por bloque de hasta
  `hotstuff.sync.maxBytes` (524 288 B).

## 13. Ejemplos en hexadecimal

La entrada de ejemplo es el caso 8 del kit de `maquina-estados.md` §7 (`MANUAL_ENTRY`, 63 B):

```
02001a616e642d31613262336334642d3137333336303030303030303000000000000000010018496e677265736f206d616e75616c20646520707275656261
```

**Bloque** de altura 1, `padre` = 32 ceros, vista 1, `justify` = QC génesis, con esa entrada (107 + 63 B, con el largo de la entrada):

```
000000000000000100000020000000000000000000000000000000000000000000000000000000000000000000000000000000010100000000000000000000002000000000000000000000000000000000000000000000000000000000000000000000000000010000003f02001a616e642d31613262336334642d3137333336303030303030303000000000000000010018496e677265736f206d616e75616c20646520707275656261
```

`idBloque` = `92c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f2`.

**QC** génesis (47 B) y **QC** de fase 1, vista 1, para ese bloque, votantes 1, 2 y 3 (50 B):

```
01000000000000000000000020000000000000000000000000000000000000000000000000000000000000000000
0100000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f20003010203
```

**Tramas** (con su encabezado `largo (4) | tipo (1)`), todas del bloque y QC anteriores:

| Trama | Bytes |
| --- | --- |
| `NEW_VIEW` vista 1, QC génesis, sin bloques | `0000003ce00000000000000001` + QC génesis + `00000000` |
| `NEW_VIEW` vista 2, QC de prepare, con ese bloque | `000000ede000000000000000020100000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f2000301020300000001000000aa` + bloque |
| `PREPARE` vista 1, sin ancestros, con ese bloque | `000000bbe1000000000000000100000000000000aa` + bloque |
| `PRE_COMMIT` vista 1 | `0000003be2` `0000000000000001` + QC de fase 1 |
| `COMMIT` vista 1 | `0000003be3` `0000000000000001` + el mismo QC con la fase en `02` |
| `DECIDE` vista 1 | `0000003be4` `0000000000000001` + el mismo QC con la fase en `03` |
| `VOTE` vista 1, prepare, ese bloque | `0000002ee500000000000000010100000020` + `idBloque` |
| `TX` con la entrada | `00000044e60000003f` + entrada |
| `SYNC_REQ` desde la altura 1 | `00000009e70000000000000001` |
| `SYNC_RESP` vista 2, desde 1, con ese bloque | `000000c3e80000000000000002000000000000000100000001000000aa` + bloque |

Completos, para copiar a pruebas:

```
NEW_VIEW (vista 1, génesis)   0000003ce00000000000000001010000000000000000000000200000000000000000000000000000000000000000000000000000000000000000000000000000
PRE_COMMIT                    0000003be200000000000000010100000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f20003010203
COMMIT                        0000003be300000000000000010200000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f20003010203
DECIDE                        0000003be400000000000000010300000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f20003010203
VOTE                          0000002ee50000000000000001010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f2
SYNC_REQ                      00000009e70000000000000001
```

**WAL** (cabecera de HotStuff, nodo 1, corrida `c1`: `444f4757 0001 05 01 00026331 b005c828`):

| Registro | Bytes |
| --- | --- |
| `QC_PREPARE` (el QC de fase 1) | `00000033020100000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f20003010203a2cc505e` |
| `QC_BLOQUEO` (el QC con fase 2) | `00000033030200000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f200030102033fd08f9f` |
| `DECIDIDO` altura 1 | `0000002d0400000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f25e88e3b9` |
| `BLOQUE` | `000000af01000000aa` + bloque + `ccf3bad8` |

Los ejemplos están copiados completos a `src/test/java/mainserver/nodo/HotStuffTests.java`.

## 14. Hilos y candados

- **`hotstuff`** (`EventLoop`, un hilo): ejecuta todo el estado del motor: tramas, `propose`, plazos y avisos de
  durabilidad. Es el único que toca la mempool, el árbol de bloques, los QC, los votos y la vista.
- **Lectores de red** (`PeerNetwork`): decodifican la trama y la encolan en `hotstuff` (`onPeerFrame`); nunca tocan el
  estado ni bloquean.
- **`wal-escritor`** (`Wal`): único que escribe y hace `fsync`; al terminar completa los futuros, que encolan en
  `hotstuff` el envío de lo que esperaba.
- **`aplicador`** (núcleo): recibe `onCommit` desde `hotstuff`, en orden de índice y sin huecos, y aplica a la máquina de
  estados.
- **Candados: ninguno** en el motor. El estado es de un solo hilo; lo único compartido es `state()`, una
  instantánea `volatile` inmutable (`EngineState`). Los `CompletableFuture` de `propose` los completa `hotstuff`.
- `DurableOutbox` garantiza que ninguna trama sale antes de que sea durable todo registro escrito antes que ella.

## 15. Límites conocidos

- **Sin nodos bizantinos** (§0, D-22): los QC no se pueden verificar y la identidad de un par es la que declara en el
  saludo.
- **Sin pipeline:** una vista decide un bloque; el rendimiento depende de `B`, no de solapar vistas.
- **La cola de no decididos viaja en la trama** (`PREPARE` y `NEW_VIEW`): si tras muchas vistas seguidas con
  `prepareQC` sin decisión la cola no cabe en 1 MiB, el líder no puede proponer hasta que cambie la cola (con el
  tope de 256 KiB por bloque se necesitarían ≥ 4 vistas seguidas así; no se ha observado). Se registra en el log.
- La mempool no se guarda en disco ni tiene tope; un nodo que reinicia pierde las entradas que solo él tenía.
- Sin snapshots (D-34): el WAL, la memoria y el tiempo de arranque crecen con el historial; los bloques decididos se
  guardan enteros en memoria.
- Un plazo vencido cuesta `n (n − 1)` tramas pequeñas y una de cada `n` vistas toca al nodo caído (un plazo más).
- Membresía fija y pesos iguales.

## 16. Pruebas

`./build.sh test` (`HotStuffTests`): ejemplos de §13 (tramas, bloque, QC, WAL); **seguridad** (un nodo bloqueado
rechaza una propuesta en conflicto y la acepta si su QC es más nuevo, o si extiende al bloqueo); **cambio de vista**
(el líder de la vista 2 toma el `highQC` de los `NEW_VIEW` y extiende ese bloque llevándolo como ancestro);
**reinicio** (reentrega lo decidido, conserva el bloqueo y entra a una vista mayor). Integración:
`./build.sh run mainserver.nodo.ClusterSmoke hotstuff` (4 nodos, entradas, matar al `rol 2`, seguir, relanzar,
los 4 con el mismo `hashHistorial`).
