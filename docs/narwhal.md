# Narwhal

Especificación de Narwhal con el orden determinista de Bullshark para el nodo Java (`mainserver.narwhal`). Sigue a
Danezis et al. (*Narwhal and Tusk*, 2022) en la capa de difusión y a Spiegelman et al. (*Bullshark*, 2022) en la regla
de orden de la versión parcialmente síncrona, y fija lo que los artículos dejan libre: el vértice, las tramas, los
registros del WAL, los plazos, el reparto de entradas y la puesta al día. Se implementa a partir de este documento.

> Estado: **borrador para ratificar** (lo escribe Jarem, D-5). El código está en `mainserver-java/.../narwhal/` y sus
> pruebas en `NarwhalTests` y `ClusterSmoke narwhal`. Los puntos que decide el equipo están en §16.

Se apoya en `interfaces.md` (§1 convenciones de trama, §1.1 rangos, §1.2 `STATE_RESP`), `maquina-estados.md` (qué hace
el nodo con lo ordenado) y en el WAL y el saludo entre nodos de Dog Messenger (`wal.md`, `protocolo-cable.md` §8).
Conviene leerlo junto a `vr.md` y `tendermint.md` de Dog: la estructura es la misma a propósito.

## 0. Modelo y diferencias con los artículos

Narwhal separa dos trabajos que VR y Tendermint hacen juntos: **difundir** las entradas (cada nodo publica lo suyo
sin esperar a nadie) y **ordenarlas** (una regla determinista que lee el grafo que formó la difusión y no manda un
solo mensaje más). Aquí el orden lo da Bullshark: sin moneda aleatoria (Tusk) y sin votos aparte (D-5).

| Artículo | Aquí | Motivo |
| --- | --- | --- |
| Cada validador es un *primario* (vértices) más varios *trabajadores* (lotes de transacciones); el vértice lleva solo los digests de los lotes | **Un solo proceso por nodo**: primario y trabajador fundidos. El lote de entradas viaja **dentro del vértice** | Un `MainServer` es un proceso (D-6). Los trabajadores sirven para escalar el ancho de banda de un validador en varias máquinas; con 4 nodos solo agregarían un salto y un mensaje más por lote |
| Difusión confiable: el autor junta `2f + 1` firmas y publica un **certificado**; solo se referencian certificados | **Sin firmas ni certificados.** El autor difunde el vértice; cada receptor lo guarda en su WAL; un vértice solo entra al DAG cuando sus padres ya están. Disponibilidad por §5.5 | D-22: no se requiere tolerar bizantinos. Sin equivocación posible, los certificados solo servirían para la disponibilidad, que el WAL y `FETCH` ya dan |
| Bullshark completo: modo estable, modo de respaldo (*fallback*) con moneda y modo asíncrono | Solo el **modo estable parcialmente síncrono**: un ancla cada 2 rondas con líder rotativo; sin moneda ni camino de respaldo | D-5: la moneda de Tusk necesita firmas umbral. Con un autor caído el plazo del ancla (§5.2) da la vivacidad |
| La ronda avanza al tener `2f + 1` certificados | Avanza al tener `q = n − f` vértices **más** un plazo corto para los que faltan y otro para el ancla (§5.2) | Que casi todos los vértices queden referenciados y que el ancla reciba sus votos |
| Recolección de basura por una ronda acordada | Los vértices **no se descartan** (D-34, sin snapshots). Solo se acota la memoria de trabajo (§9) | Un nodo que reinicia reaplica desde la entrada 1 |
| Un vértice no referenciado nunca entra al orden (sin enlaces débiles); las transacciones se reenvían | Igual, y el **autor reincluye** las entradas de su vértice huérfano (§9) | Los duplicados son inofensivos (idempotencia de la máquina de estados) |
| Siempre hay rondas (hay o no hay transacciones) | **En reposo no hay rondas**: sin entradas por ordenar el nodo no crea vértices (§5.2) | Evita el ruido y el WAL creciendo sin carga; mismo criterio que Tendermint (alturas sin actividad) |

**Qué cubre.** Tolera **caídas** de hasta `f = ⌊(n − 1)/3⌋` nodos (1 de 4) con reinicio desde el WAL, y la pérdida o el
retraso de mensajes. La seguridad (dos nodos nunca ordenan distinto) vale para cualquier retraso; la vivacidad
necesita que `q` nodos vivos se alcancen en algún momento (parcialmente síncrono).

**Qué no cubre (D-22).** Un nodo bizantino: con vértices sin firma, quien reenvía un vértice (`VERTICES`) puede
falsificarlo, y un autor puede enviar dos vértices distintos para la misma ronda a pares distintos (se detecta y se
registra, no se corrige). La identidad de quien difunde es la del saludo (`NODE_HELLO`), como en Dog. Para subir a BFT
harían falta firmas por vértice y certificados de `2f + 1` firmas; el formato de §2 deja el lugar (una lista de
firmas tras el vértice) sin cambiar la regla de orden.

## 1. Parámetros

Claves del archivo de configuración (`protocolo-cable.md` §9 de Dog), en milisegundos salvo que se indique:

| Clave | Por defecto | Uso |
| --- | --- | --- |
| `narwhal.anchor.timeout` | `1000` | espera máxima por el vértice ancla de una ronda par antes de crear la ronda siguiente sin él |
| `narwhal.round.grace` | `20` | espera máxima por los vértices que faltan (que no sean el ancla) una vez que ya hay `q` en la ronda |
| `narwhal.suspect.rounds` | `4` | un autor sin vértices en las últimas `k` rondas deja de esperarse (§5.2); `0` desactiva la sospecha |
| `narwhal.batch.maxBytes` | `524288` | tope de bytes de entradas (con su prefijo de 4 B) que un nodo mete en un vértice; siempre cabe al menos una entrada. Máximo efectivo `1000000` |
| `narwhal.sync.interval` | `500` | cada cuánto el nodo repasa los `FETCH` pendientes y, si hay trabajo sin avanzar, vuelve a pedir y a empujar vértices |
| `narwhal.sync.window` | `16` | rondas hacia atrás desde la última con quórum que se piden en `SYNC_REQ` y se empujan al reconectar |
| `narwhal.sync.maxBytes` | `524288` | tope de bytes de vértices en un `VERTICES` (al menos uno). Máximo efectivo `1000000` |
| `narwhal.fetch.interval` | `300` | separación mínima entre dos `FETCH` del mismo vértice |
| `narwhal.reinclude.rounds` | `8` | rondas de ventaja de un ancla confirmada tras las cuales un vértice propio sin ordenar se da por huérfano (§9) |
| `narwhal.waiting.max` | `4096` | tope de vértices recibidos con padres faltantes que se guardan esperando |

- **Umbrales**, con `n` nodos y `f = ⌊(n − 1)/3⌋`:
  - **quórum** `q = n − f` (3 de 4); es el `2f + 1` del artículo cuando `n = 3f + 1`. Un vértice referencia al menos `q`
    vértices de la ronda anterior, y una ronda «tiene quórum» con `q` vértices;
  - **débil** `d = f + 1` (2 de 4): votos que confirman un ancla.
  - `q + d = n + 1`: un quórum y un conjunto de confirmación siempre se cruzan en un nodo. Es la propiedad que sostiene
    la seguridad (§5.4).
- **Rondas.** Empiezan en 1. La ronda 1 no tiene padres. Las rondas **pares ≥ 2** son *rondas de ancla*; la impar que
  sigue es su *ronda de votos*. Una *ola* es el par (ronda de ancla `c`, ronda de votos `c + 1`).
- **Ancla de la ronda `c`** (par): el vértice de `c` cuyo autor es `ids[(c/2 − 1) mod n]`, con los ids de la
  configuración ordenados de menor a mayor. Con 4 nodos las anclas son, desde la ronda 2: nodo 1, 2, 3, 4, 1, …
  Rota para repartir la carga y para que un autor caído solo estorbe 1 de cada `n` anclas.
- El banco de pruebas y `ClusterSmoke` usan valores cortos: `anchor.timeout 300`, `round.grace 10`, `sync.interval 200`,
  `fetch.interval 100`.

## 2. Vértice

```
vértice = u64 ronda | u8 autor | u16 np | np × ( u8 autorPadre | sha digestPadre ) | u32 ne | ne × bytes entrada
digest  = SHA-256(vértice)
```

(`sha` = `bytes` de exactamente 32 B, `interfaces.md` §1.) Los padres son vértices de la **ronda anterior** y van
ordenados por `autorPadre` creciente, sin repetir. El `digest` de un vértice incluye los de sus padres, de modo que
dos nodos con el mismo vértice tienen el mismo pasado completo (una cadena de hashes, como el `hashHistorial`).

**Vértice válido**, lo comprueba cada nodo igual:

- se decodifica exacto (sin bytes de más), `ronda ≥ 1`, y el `autor` es un id de la configuración;
- ronda 1: `np = 0`. Ronda ≥ 2: `q ≤ np ≤ n`, padres de autores conocidos y estrictamente crecientes;
- cada entrada mide de 1 a 1 000 000 B y el vértice entero no pasa de **1 048 000 B** (cabe en una trama de 1 MiB junto
  con el encabezado de `VERTICES`). Puede tener 0 entradas (los vértices vacíos mantienen el DAG en marcha).

La máquina de estados no se consulta para validar: lo que una entrada signifique se decide al aplicarla.

**Identidad.** Un vértice es `(ronda, autor)`. Cada autor crea **a lo más uno por ronda**, y su WAL guarda cada vértice
propio antes de enviarlo (§7), de modo que un reinicio nunca produce un segundo vértice para la misma ronda. Dos
vértices distintos con la misma identidad (digest distinto) se detectan al compararlos, se anotan en el log de
depuración y se conserva el primero.

## 3. Estado

| Variable | Persistente | Inicial | Significado |
| --- | --- | --- | --- |
| DAG: vértices por `(ronda, autor)` | sí (WAL) | vacío | Todo vértice insertado, propio o ajeno. Un vértice se inserta solo con todos sus padres ya presentes y con el digest declarado |
| `ordenado` (por vértice) | se deduce | falso | Se deduce al reordenar el DAG al arrancar (§7) |
| `ultimaAncla` | se deduce | `0` | Ronda del último ancla confirmada |
| `rondaPropia` | se deduce | `0` | Mayor ronda de un vértice propio |
| `índiceAplicado` | se deduce | `0` | Entradas entregadas a la máquina de estados |
| `pendientes` | se deduce | vacío | Vértices con entradas aún sin ordenar, por `(ronda, autor)` |
| `mempool` | no | vacía | Entradas por meter en un vértice, en orden de llegada, sin repetir (clave: SHA-256) |
| `enEspera` | no | vacío | Vértices recibidos con padres que faltan, y qué padre espera cada uno |

## 4. Tramas (`0xD0–0xDF`)

| Tipo | Nombre | Carga |
| --- | --- | --- |
| `0xD0` | `VERTEX` | el vértice tal cual (§2), sin envoltura |
| `0xD1` | `FETCH` | `u16 n` (1 a 64), `n ×` (`u64 ronda`, `u8 autor`) |
| `0xD2` | `SYNC_REQ` | `u64 ronda`, `u8 autor` (desde ese vértice, inclusive, en el orden `(ronda, autor)`) |
| `0xD3` | `VERTICES` | `u8 hayMás`, `u32 n`, `n × bytes vértice` |
| `0xD4–0xDF` | reservados | (los usaría una versión con firmas: `VERTEX_ACK`, certificado) |

- **Conexiones** (`protocolo-cable.md` §8 de Dog): `VERTICES` es la respuesta a `FETCH` y a `SYNC_REQ` y vuelve por la
  misma conexión. `VERTEX`, `FETCH` y `SYNC_REQ` los envía cada nodo por la conexión que abrió hacia el destino.
- **Quién es el autor.** En un `VERTEX` el autor **debe ser el del par que lo envía**; si no, se ignora. En un `VERTICES`
  vienen vértices de cualquier autor (el par los relaya); se aceptan por el límite de §0.
- **Difundir** un vértice es enviarlo a los otros `n − 1` nodos; el propio ya está en el DAG. Un nodo nunca retransmite
  por iniciativa propia un `VERTEX` ajeno: solo contesta `FETCH` y `SYNC_REQ`.
- **`VERTICES`** lleva vértices en orden `(ronda, autor)` creciente, así los padres llegan antes que los hijos. `hayMás = 1`
  si se cortó por `narwhal.sync.maxBytes`; el que pidió sigue con `SYNC_REQ` desde el autor siguiente al último que
  recibió (el autor 255 pasa a `(ronda + 1, 0)`).
- Tramas mal formadas se anotan y se ignoran; los tipos desconocidos del rango se ignoran.

## 5. Reglas

### 5.1 Reparto de entradas

- Al recibir un `SUBMIT` que pasa el filtro de `interfaces.md` §2.2, el nodo llama a `propose(entrada)`: la agrega a su
  `mempool` (sin repetir por SHA-256). **No hay reparto a los otros nodos**: cada entrada viaja dentro del vértice de
  quien la recibió (a diferencia de `TX` en Tendermint).
- Al crear un vértice se toman entradas de la `mempool` en orden de llegada hasta `narwhal.batch.maxBytes` (al menos una
  si hay) y salen de la `mempool`.
- Una entrada aparece en el log **en el vértice donde viajó**. Si un cliente reintenta por otro nodo, la entrada viaja
  en dos vértices y queda dos veces en el log; la segunda sale `DUPLICADO` de la máquina de estados (§6).

### 5.2 Crear un vértice y avanzar de ronda

Sea `R` la mayor ronda con al menos `q` vértices en el DAG (`0` si ninguna). El nodo puede crear el vértice de la
ronda `R + 1` si todavía no tiene uno de esa ronda (`rondaPropia < R + 1`) y se cumplen las dos condiciones:

1. **Hay trabajo.** `mempool` no vacía, o algún vértice del DAG con entradas sin ordenar (`pendientes`). Si no, el nodo
   queda **en reposo**: no crea vértices. Cualquier `propose` o un vértice con entradas que llegue lo despierta.
2. **Se cumplieron los plazos de la ronda `R`**, medidos desde que la ronda `R` juntó `q` vértices (`tq`):
   - si ya están los vértices de todos los autores **no sospechosos** (el propio no cuenta: si el nodo se saltó la ronda
     `R` ya no puede crearlo), se avanza **sin esperar**;
   - si falta alguno, se espera hasta `tq + narwhal.round.grace`;
   - si `R` es ronda de ancla y **falta el vértice ancla** (cuyo autor no es el propio ni es sospechoso), se espera hasta
     `tq + narwhal.anchor.timeout` o hasta que llegue (lo que ocurra primero).

El vértice nuevo tiene ronda `R + 1`, `autor = yo`, por padres **todos** los vértices que el nodo tiene de la ronda `R`
(no solo `q`: cuantos más referencia, menos vértices quedan huérfanos y más votos recibe el ancla), y el lote de la
`mempool`. Se guarda en el WAL (`VERTICE`) y se difunde con `VERTEX` **cuando el WAL ya es durable** (§7). Si tras crearlo
la ronda `R + 1` ya tiene `q` vértices (los otros llegaron antes), se repite el procedimiento.

- Un nodo atrasado salta rondas: crea la `R + 1` aunque su último vértice sea de una ronda mucho menor.
- **Sospecha.** El autor `a` es sospechoso en la ronda `r ≥ k` si no tiene ningún vértice en las rondas `r − k + 1 … r`
  (`k = narwhal.suspect.rounds`). Es una decisión **local** que solo evita esperar: no cambia quién es el ancla ni la regla
  de orden (§5.4), así que no puede romper la seguridad. Un autor caído se espera `k` rondas y luego se deja de esperar; en
  cuanto vuelve a publicar deja de ser sospechoso.
- **Por qué esperar al ancla.** El ancla de la ronda `c` se confirma con `d` vértices de la ronda `c + 1` que la
  referencien. Si los nodos no esperaran el ancla, crearían la ronda `c + 1` con la primera `q`, quizá sin ella, y el ancla
  rara vez juntaría votos. Esta es la parte «parcialmente síncrona» de Bullshark: el plazo `anchor.timeout` solo afecta a
  la **vivacidad**; vencido, el nodo sigue sin el ancla.

### 5.3 Recibir un vértice

Al llegar un vértice (por `VERTEX` o dentro de `VERTICES`):

1. Si no es válido (§2), se ignora. Si ya hay uno con la misma `(ronda, autor)`, se ignora (y se anota si el digest difiere).
2. Si **faltan padres**, el vértice pasa a `enEspera` (hasta `narwhal.waiting.max`; si está lleno se descarta y se
   recuperará por `SYNC_REQ`) y se piden los padres que faltan con `FETCH` al par que lo envió. Si un padre está
   presente pero con otro digest, el vértice se descarta y se anota.
3. Si están todos los padres, se **inserta**: se escribe `VERTICE` en el WAL, entra al DAG, se evalúa la regla de
   confirmación (§5.4), se entrega lo que se ordene y se despiertan los vértices en espera que ese vértice completaba
   (en cadena). Después se evalúa de nuevo el avance de ronda (§5.2).

Los `FETCH` pendientes se reintentan a todos los pares cada `narwhal.fetch.interval` (§8).

### 5.4 Confirmación y orden (regla de Bullshark)

**Confirmación directa.** Al insertar un vértice de la ronda `c + 1`, con `c` par ≥ 2 y `c >` `ultimaAncla`: si el ancla de
`c` está en el DAG y al menos `d = f + 1` vértices de la ronda `c + 1` la tienen entre sus padres, el ancla queda
**confirmada**. (Es suficiente evaluarlo al insertar vértices de la ronda `c + 1`: el ancla se inserta siempre antes que
quienes la referencian.)

**Ordenar.** Con el ancla `A` confirmada:

```
pila = [A];  v = A
para r = A.ronda − 2, A.ronda − 4, … mientras r > ultimaAncla:          (anclas anteriores sin confirmar)
    a = ancla de la ronda r                                              (puede no existir)
    si a existe y hay camino de v a a (a está en la historia causal de v):
        pila.push(a);  v = a
ultimaAncla = A.ronda
mientras pila no vacía:
    x = pila.pop()                                                       (de la más vieja a la más nueva)
    h = historia causal de x que aún no está ordenada (x y sus antepasados)
    ordenar h por (ronda, autor) crecientes; marcar como ordenados
    las entradas de cada vértice de h, en el orden del lote, pasan al log con los índices siguientes
```

- El orden `(ronda, autor)` es **topológico**: los padres están en una ronda menor.
- La historia que se recorre solo incluye vértices **sin ordenar**: los antepasados de un vértice ordenado también lo
  están, así que el recorrido nunca baja a lo ya entregado y su costo no crece con el historial.
- Un ancla anterior **sin camino** desde la siguiente se **omite para siempre** (no se vuelve a considerar: `ultimaAncla`
  pasó de su ronda); sus entradas solo se ordenan si algún otro vértice ordenado las referencia, y si no, su autor las
  reincluye (§9). Un ancla anterior con camino pero sin votos propios (por ejemplo, con un solo voto) **sí** se ordena,
  antes que el ancla nueva: es el caso «ancla omitida que luego se ordena por la historia de la siguiente».
- Varias anclas pueden quedar confirmadas por una sola inserción; se ordenan de la más vieja a la más nueva.

**Por qué todos ordenan igual** (el argumento, sin firmas, para caídas):

1. *Un vértice es el mismo en todos los nodos.* Un autor crea uno por ronda y lo guarda antes de enviarlo (§2, §7); los
   padres se verifican por digest. La historia causal de un vértice es la misma en cada nodo que lo inserte, y se
   inserta solo completa: no depende de cuándo llegó cada cosa.
2. *Si un nodo confirma el ancla `A` de la ronda `c`, `A` está en la historia de todo vértice de la ronda `c + 2` o mayor.*
   `A` tiene `d` votos en `c + 1`; cada vértice de `c + 2` referencia al menos `q` vértices de `c + 1`; como `q + d = n + 1`,
   al menos uno de esos es un voto. Por inducción vale para toda ronda posterior. Por tanto cualquier ancla posterior
   alcanza a `A`, y ningún nodo la omite al ordenar.
3. Un ancla omitida por un nodo (sin camino) no fue confirmada por ninguno, porque el camino existe o no existe en el DAG,
   que es el mismo para todos. Por eso omitir es consistente.
4. Dos nodos que confirmen distintas anclas en distinto momento producen secuencias que son prefijo una de la otra, y
   cuando tienen los mismos vértices, iguales. La prueba `NarwhalTests` lo comprueba con 200 órdenes de llegada al azar.

### 5.5 Difusión confiable y disponibilidad (por qué no hay certificados)

En el artículo, antes de referenciar un vértice se exige un certificado: `2f + 1` nodos confirmaron tenerlo, firmado. Sirve
para dos cosas: (a) que un autor bizantino no mande vértices distintos a nodos distintos, y (b) que **todo vértice
referenciado esté disponible** para cualquiera que lo necesite. Aquí:

- (a) no se pide (D-22).
- (b) se garantiza así. Un nodo escribe un vértice en su WAL (con `fsync`) antes de crear uno que lo referencie y antes de
  enviar nada que dependa de él (`DurableOutbox`, regla de oro de `wal.md` §5). Por tanto, todo vértice referenciado por
  un vértice que circula está en el disco de **su autor** y en el de **quien lo referenció**: al menos dos nodos
  distintos. Un nodo al que le falta un padre lo pide con `FETCH` (primero al que le envió el hijo, luego a todos). Con a lo
  más `f` nodos caídos a la vez, al menos uno de esos dos poseedores responde; el nodo caído lo recupera de su propio WAL al
  volver. La seguridad no depende de esto; solo la vivacidad.
- Ningún mensaje de acuse viaja (`VERTEX_ACK`): se ahorra una vuelta y `n − 1` tramas por vértice.

Costo de esta simplificación: si un autor muere **a mitad de la difusión** (lo envió a un solo par, que aún no lo
referenció), el vértice se pierde de hecho; nadie lo esperaba (ninguna ronda lo necesitó) y sus entradas se reincluyen (§9).

## 6. Clientes

- **Cualquier nodo acepta `SUBMIT`** y nunca responde `REDIRECT`: `propose(entrada)` no falla con `NotLeaderException`.
  `clientLeaderHint()` devuelve `0` (no hay líder fijo), como Tendermint.
- El futuro que devuelve `propose` termina con **el índice de la primera copia de esa entrada que se ordene después de la
  llamada**. La clave es el SHA-256 de la entrada; varios `propose` de la misma entrada comparten ese índice. Un nodo
  responde al cliente cuando su máquina de estados aplica una entrada con el mismo `(origen, seq)` (`Applier`), con el
  índice de la **original** si la copia sale `DUPLICADO` (`maquina-estados.md` §3).
- **Duplicados.** No se filtran en el motor, igual que en Tendermint: una entrada que viajó en dos vértices (un cliente que
  reintentó por otro nodo, o una reinclusión) ocupa dos índices; el primero tiene efecto y el segundo es `DUPLICADO`. El
  determinismo se mantiene porque todos los nodos ordenan las mismas copias en el mismo lugar.
- Sin quórum (menos de `q` nodos vivos) la entrada queda en la `mempool` y el futuro no termina; el cliente reintenta al
  vencer `client.request.timeout`, con la misma entrada.
- `CLIENT_WELCOME` informa `idLíder`; en Narwhal es el autor del ancla actual (§10), que no tiene ningún privilegio.

## 7. Registros del WAL, arranque y recuperación

Cabecera del WAL con `algoritmo = 4` (`wal.md` §2).

| `tipo` | Nombre | Carga | Efecto al releer |
| --- | --- | --- | --- |
| `1` | `VERTICE` | el vértice tal cual (§2) | se inserta en el DAG |

- Un solo tipo de registro. Los registros están en el orden de inserción, que respeta «los padres primero»; el orden de
  los autores o de las rondas no importa más allá de eso.
- Se escribe **cada** vértice insertado, propio o ajeno. No hay registro de confirmación: lo ordenado se deduce del DAG
  (§5.4) y es igual a lo de antes del reinicio por el argumento de §5.4.

**Durabilidad** (`wal.md` §5, regla de oro):

| Registro | Debe ser duradero antes de… |
| --- | --- |
| `VERTICE` propio | difundir ese `VERTEX`, y por tanto antes de que nadie más lo vea (evita equivocar al reiniciar) |
| `VERTICE` ajeno | enviar cualquier trama posterior (en particular, el `VERTEX` propio que lo referencia, y las respuestas `VERTICES` que lo incluyan) |

Entregar lo ordenado a la máquina de estados **no espera** el `fsync`: si el nodo cae antes, los vértices se recuperan de
los pares y el orden resultante es el mismo (§5.4, punto 4).

**Arranque** (`ConsensusEngine.start`, sin tramas ni plazos):

1. Releer el WAL (`wal.md` §4). Por cada `VERTICE`, en orden: validar, comprobar que los padres estén (si no, el WAL está
   dañado y el nodo aborta) e insertar. Cada inserción puede ordenar vértices; sus entradas se **reentregan desde el
   índice 1** a la máquina de estados, en orden y sin huecos.
2. `rondaPropia` = mayor ronda de un vértice propio. La `mempool` empieza **vacía**: las entradas que solo estaban en ella
   se pierden y sus clientes reintentan. Un vértice propio ya escrito sí se conserva y se reenvía (paso 3).
3. Saludo con los pares. Al pasar a *activo* (`activate`): pide a todos los vértices que falten (§8), empuja los propios
   recientes y, si hay trabajo, retoma el avance (§5.2). Un vértice propio que se escribió pero no llegó a enviarse sale
   en ese empuje.

Sin snapshots (D-34): el tiempo de arranque crece con el historial (decodificar y reinsertar cada vértice, recalcular su
SHA-256 y reordenar). Se mide con el banco de pruebas.

## 8. Puesta al día

Un nodo atrasado o recién reiniciado **pide** lo que le falta; los demás no lo adivinan:

- **Al pasar a activo**, y al restablecerse **cualquier** conexión con un par (en cualquiera de los dos sentidos), el nodo
  envía `SYNC_REQ(max(1, R − narwhal.sync.window), 0)` a ese par, con `R` la mayor ronda con quórum que conoce. El par
  responde `VERTICES` en tandas de `narwhal.sync.maxBytes`; mientras `hayMás`, el nodo sigue pidiendo.
- Al restablecerse la conexión **propia** hacia un par, el nodo le **empuja** sus vértices de las últimas
  `narwhal.sync.window` rondas (pudo perder envíos mientras estaba caída).
- **Padres que faltan:** al recibir un vértice sin sus padres, `FETCH` a quien lo envió; cada `narwhal.fetch.interval`, `FETCH`
  a todos de los que sigan faltando.
- **Sin avance:** cada `narwhal.sync.interval`, si hay trabajo y no se insertó nada desde el intervalo anterior, `SYNC_REQ`
  a todos y se empujan los vértices propios recientes (cubre tramas perdidas sin que se haya caído una conexión).

Un nodo muy atrasado (reiniciado sin WAL: no soportado, o con meses de retraso) recibe el DAG completo desde la ronda 1 en
tandas, y reordena igual que al arrancar. Los pares **nunca** descartan vértices (§9), así que siempre pueden dárselo.

## 9. Recolección de basura y reinclusión

- **Disco y memoria de vértices: nada se descarta** mientras no haya snapshots (D-34). Sin snapshots el nodo que reinicia
  necesita todo el historial, y uno atrasado también (§8). El DAG ocupa lo mismo que el log de VR más unos 130–170 B por
  vértice (padres y encabezado). No crece en reposo (§5.2).
- **Lo que sí está acotado:**
  - `enEspera`: `narwhal.waiting.max` vértices; los `FETCH` pendientes y el mapa de plazos de rondas viejas se purgan
    cada `narwhal.sync.interval`.
  - `pendientes`: el recorrido de ordenar y el de «hay camino» solo visitan vértices sin ordenar, así que su costo es
    el de lo pendiente, no el del historial.
  - La `mempool` solo guarda entradas aún no enviadas en un vértice.
- **Reinclusión** (vértices huérfanos). Un vértice que ninguna historia de ancla alcanza nunca se ordena. Cuando un ancla se
  confirma y un vértice de ronda `≤ ultimaAncla − narwhal.reinclude.rounds` sigue sin ordenar, **deja de esperarse** (sale de
  `pendientes`) y, si es **propio**, sus entradas vuelven a la `mempool`. Puede haber falsos huérfanos (un vértice que
  se ordena después por un camino tardío): las entradas quedan dos veces en el log y la segunda es `DUPLICADO`
  (§6). No hay riesgo de pérdida ni de divergencia: la reinclusión es una decisión local que solo agrega copias.
- Al releer el WAL se deja de esperar a los huérfanos pero **no** se reinciden entradas (la `mempool` es volátil: §7).

## 10. `STATE_RESP`

| Campo | Valor en Narwhal |
| --- | --- |
| `algoritmo` | `4` |
| `rol` | `2` si el nodo es el autor del ancla de la ola de la **ronda más alta que conoce**; `0` en los demás casos |
| `época` | la **ronda** más alta del DAG que conoce el nodo (la mayor `ronda` de cualquier vértice insertado) |
| `ronda` | `0` (la ronda del DAG ya va en `época`) |
| `idLíder` | el autor de ese ancla, `0` si la ronda es 0 o 1 (aún no hay ancla) |
| `índiceConfirmado` | última entrada entregada a la máquina de estados |
| `últimoÍndice` | igual a `índiceConfirmado` (el log solo contiene lo ordenado) |

La ola de la ronda `r` es la de su ronda de ancla: `r` si es par, `r − 1` si es impar (`interfaces.md` §1.2). En reposo
(sin rondas nuevas) todos los nodos informan la misma `época` y, por tanto, el mismo autor del ancla: es el que la consola
y `ClusterSmoke` matan para «matar al autor del ancla» (demostración, `plan.md`). Durante la actividad dos nodos pueden
diferir en una ronda por un instante.

## 11. Vivacidad con el autor del ancla caído (demostración)

Con `n = 4` y un nodo caído, los otros tres son exactamente `q`: avanzan solo si **los tres** publican cada ronda. Pasa
esto cuando el caído es el autor del ancla de la ronda `c`:

1. Los tres crean la ronda `c` (sin el vértice del caído) y esperan `tq + narwhal.anchor.timeout` al ancla que no llegará
   (§5.2). Vencido el plazo, crean la `c + 1`. Esta ronda de votos no confirma nada: no hay ancla `c`.
2. Siguen las rondas `c + 1`, `c + 2`, … La ancla de `c + 2` es de otro autor (rota): se crea, se espera sin plazo largo
   (llega enseguida) y recibe los votos de `c + 3`: se confirma. Su historia causal, que incluye todo lo no ordenado
   anterior (también lo que se publicó en la ronda `c`), pasa al log en ese momento.
3. A los `narwhal.suspect.rounds` rondas sin vértices suyos, el caído se vuelve sospechoso: ya no se espera ni a él ni a
   su ancla, y las rondas siguen a su ritmo normal. Cada vuelta de `n` anclas la del caído simplemente no existe.
4. Si el caído **vuelve**, relee su WAL (reentrega lo suyo), pide el DAG que se perdió (§8) y reaparece publicando en la
   ronda más alta; sus vértices vuelven a esperarse al dejar de ser sospechoso.
5. Con una **segunda** caída (menos de `q` vivos) no hay rondas nuevas y nada se ordena hasta que vuelva alguno: el límite
   `f = 1` de 4 nodos.

Costo de recuperación esperado: un `anchor.timeout` (una vez, hasta la sospecha) más las rondas que haga falta para llegar a
un ancla de otro autor y a sus votos (2 a 4 rondas, cada una del orden de un `fsync` más una ida y vuelta).

## 12. Hilos y candados

| Hilo | Qué hace | Qué toca |
| --- | --- | --- |
| `narwhal` (`EventLoop`, uno) | Todo el motor: tramas, propuestas, plazos, avisos de durabilidad, orden y entrega a `onCommit` | **Todo** el estado del motor: DAG, `mempool`, futuros, `enEspera`, plazos |
| Hilos de red (`PeerNetwork`, `Conn`, uno o dos por par) y de clientes | Leer tramas y llamar a `onPeerFrame`, `onPeerConnected`, `propose` | Nada del motor: solo encolan un `Runnable` en `narwhal` |
| `wal-escritor` (`Wal`, uno) | Único que escribe el archivo, agrupa y hace `fsync` | La cola del WAL; completa futuros que encolan en `narwhal` |
| `aplicador` (`Applier`) | Recibe `onCommit` por una cola y aplica a la máquina de estados | Su cola; el monitor de la máquina de estados |

- **Candados:** el motor **no tiene ninguno**. Todo su estado es propiedad del hilo `narwhal`. El único dato compartido es
  `snapshot` (`volatile`), que `state()` lee desde cualquier hilo. `onCommit` se llama desde `narwhal` en orden de índice,
  sin huecos, y solo encola en el aplicador.
- El orden de las tramas que salen respeta la regla de oro con `DurableOutbox` (un solo hilo, el del motor).

## 13. Ejemplos en hexadecimal

La entrada es el `MANUAL_ENTRY` del kit de `maquina-estados.md` §7 (63 B):

```
02001a616e642d31613262336334642d3137333336303030303030303000000000000000010018496e677265736f206d616e75616c20646520707275656261
```

Los vértices de la ronda 1 de los nodos 1, 2 y 3 (el 1 lleva la entrada; ninguno tiene padres):

| Vértice | Bytes | `digest` |
| --- | --- | --- |
| `v1.1` | `0000000000000001010000000000010000003f` + entrada | `5f675439833fa2d42befe07e1fe76d118c64ef4914ecb096926729df0afc7f86` |
| `v1.2` | `000000000000000102000000000000` | `defba6124e2004d6ae059d6de86d1f38683d8034d470f3dbba7422bd140ca162` |
| `v1.3` | `000000000000000103000000000000` | `735e395c255dc7e0f1f1c30ab25858a847f5aee80c62f1883c4a8589881a1c84` |

Vértice de la ronda 2 del nodo 1 (el ancla de esa ronda), sin entradas, con los tres padres anteriores `v1.1`, `v1.2` y
`v1.3` (autor, `bytes` de 32 B con su digest):

```
000000000000000201000301000000205f675439833fa2d42befe07e1fe76d118c64ef4914ecb096926729df0afc7f860200000020defba6124e2004d6ae059d6de86d1f38683d8034d470f3dbba7422bd140ca1620300000020735e395c255dc7e0f1f1c30ab25858a847f5aee80c62f1883c4a8589881a1c8400000000
```

con `digest` = `cdbc6902125efd0d139f7c08f72613299438666505997d18ab4ce96fab6fa5c2`.

| Trama | Bytes |
| --- | --- |
| `VERTEX` con `v1.1` | `00000053d0` + bytes de `v1.1` |
| `VERTEX` con `v2.1` | `0000007fd0` + bytes de `v2.1` |
| `FETCH` de `(ronda 1, autor 2)` | `0000000cd10001000000000000000102` |
| `SYNC_REQ` desde `(ronda 1, autor 0)` | `0000000ad2000000000000000100` |
| `VERTICES` con `v1.2` y `v1.3`, `hayMás = 0` | `0000002cd3` `00` `00000002` `0000000f` + `v1.2` + `0000000f` + `v1.3` |

WAL (corrida `c1`, nodo 1): cabecera y registro `VERTICE` con `v1.1` (`wal.md` §3):

| Pieza | Bytes |
| --- | --- |
| cabecera, algoritmo 4, nodo 1, corrida `c1` | `444f475700010401000263317b591b8d` |
| `VERTICE` con `v1.1` | `00000053` `01` + bytes de `v1.1` + `fa1338c7` |

Orden de un DAG de 4 nodos (el que dibuja `diagramas/protocolo-narwhal.svg`): rondas 1 a 5 completas, cada vértice con
los padres de la ronda anterior. El ancla de la ronda 2 es `v2.1` y recibe votos de la ronda 3: se confirma y se ordena
`1.1 1.2 1.3 1.4 2.1`. El ancla de la ronda 4 es `v4.2`: con los votos de la ronda 5 se ordena `2.2 2.3 2.4 3.1 3.2 3.3 3.4 4.2`.

## 14. Comportamiento y complejidad (para contrastar con las mediciones, D-20)

Con `n = 4`, sin carga y sin fallas:

- **Mensajes.** Cada vértice se envía a `n − 1 = 3` nodos: **`n(n − 1) = 12` tramas `VERTEX` por ronda**, 24 por ola
  (ancla y votos). No hay acuses ni tramas de confirmación: el orden se calcula localmente. VR usa 6 tramas por
  lote del primario y Tendermint 27 por bloque, pero Narwhal ordena los lotes de los **cuatro** nodos a la vez.
- **Por vértice ordenado:** `n − 1 = 3` tramas, con 0 o con miles de entradas. **Por entrada**, con `b` entradas
  en su vértice: `(n − 1)/b` tramas, que tiende a 0 con carga. Con una entrada aislada, esa entrada cuesta una ola entera
  de tramas de vértices vacíos (la mayoría del tráfico en reposo-con-trabajo son vértices vacíos).
- **Bytes.** Un vértice pesa `5 + 15 + 37·np + Σ(4 + largo)` B con la trama (126 + 5 B más el lote con `np = 3`; 163 + 5 con
  `np = 4`). Cada entrada viaja `n − 1` veces (una por par): `3 × (4 + largo)` B más `3 × 131…168 / b`.
- **Latencia en rondas** de una entrada que llega a un nodo en reposo: se mete en el vértice de la ronda `r`. Si `r` es
  par y es el ancla de esa ronda (1 de cada 4 veces): se ordena cuando se confirma (votos de `r + 1`): **2 rondas**. Si `r`
  es impar: el ancla de `r + 1` la tiene en su historia: **3 rondas**. Si `r` es par y no es ancla: la ordena el ancla de
  `r + 2`: **4 rondas**. Cada ronda cuesta un `fsync` del WAL más una ida de los vértices; en LAN, del orden de unos pocos ms.
- **Nodo caído:** §11. **Partición 3-1:** el lado de 3 sigue (`q = 3`); el aislado no avanza y, al volver, se pone al día (§8).
  **Partición 2-2:** nadie avanza.
- **Memoria de trabajo y disco:** §9.

## 15. Escenarios de prueba

| # | Escenario | Dónde |
| --- | --- | --- |
| 1 | Ejemplos de §13: bytes de vértices, digests, tramas y WAL | `NarwhalTests` «vértices», «tramas», «WAL» |
| 2 | Decodificación exacta: bytes de más, truncada, ronda 0 | «decodificar un vértice es exacto» |
| 3 | Ancla `c` de autor `ids[(c/2 − 1) mod n]`; `q = 3`, `d = 2` | «ancla de la ronda c…» |
| 4 | Ancla con `f + 1` votos: se confirma al segundo voto y ordena su historia por `(ronda, autor)` | «el ancla con f + 1 votos…» |
| 5 | Ancla con un solo voto, omitida, y luego ordenada por la historia del ancla siguiente | «ancla omitida (un solo voto)…» |
| 6 | Ancla omitida sin camino desde la siguiente: nunca se ordena | «…no está en la historia…» |
| 7 | Autor del ancla caído: sin ancla en su ronda, la siguiente ordena todo lo alcanzable | «autor del ancla caído: no hay ancla…» |
| 8 | 200 órdenes de llegada al azar dan la misma secuencia | «la secuencia no depende del orden…» |
| 9 | 4 motores en memoria: misma secuencia en todos; el futuro de cada `propose` lleva el índice de su entrada; `STATE_RESP` | «clúster en memoria…» |
| 10 | Reinicio desde el WAL: reentrega desde el 1 lo ya ordenado y se pone al día | «reinicio: …» |
| 11 | Matar al autor del ancla, seguir y relanzarlo | «autor del ancla caído: los otros 3…», `ClusterSmoke narwhal` |
| 12 | 4 procesos reales, matar el nodo con `rol 2`, relanzar y mismo `hashHistorial` en los 4 | `./build.sh run mainserver.nodo.ClusterSmoke narwhal` |

## 16. Límites conocidos y decisiones a ratificar

Límites:

- Sin firmas ni certificados: **no tolera bizantinos** (D-22). Subir a BFT = firmas por vértice + certificados de `2f + 1`.
- Sin snapshots (D-34): el DAG y el arranque crecen con el historial.
- Un nodo que pierde su WAL no se reincorpora de forma segura (podría crear un segundo vértice para una ronda ya usada):
  no soportado, igual que en VR y Tendermint.
- Sin quórum no hay avance ni respuesta; los futuros de `propose` no vencen (el cliente reintenta).
- La mempool es volátil: lo que solo estaba en ella al caer el nodo se pierde.
- Membresía fija (los ids de la configuración).

Decisiones tomadas dentro de Narwhal que el equipo debe ratificar:

1. **Sin certificados ni acuses** y disponibilidad por WAL + `FETCH` (§0, §5.5).
2. **Un vértice por entrada de WAL** (propio o ajeno) y todo se conserva (§7, §9).
3. **Reposo sin rondas** cuando no hay entradas por ordenar (§5.2): `STATE_RESP` en reposo informa una ronda fija.
4. **`idLíder` de `STATE_RESP` y `CLIENT_WELCOME` = autor del ancla** de la ola actual (§10), aunque no sea un líder;
   `clientLeaderHint()` es `0`. Si Aaron prefiere que `CLIENT_WELCOME` informe `0` en Narwhal, es un cambio en `Node`/`ClientServer`
   (no tocado aquí).
5. **Plazos locales** (`round.grace`, `anchor.timeout`, sospecha): defaults de §1, a recalibrar con las mediciones en WiFi.
6. **Reinclusión** a las 8 rondas y duplicados en el log (inofensivos) en lugar de un filtro en el motor (§9).
7. Ids de tipo reservados `0xD4–0xDF` y `algoritmo = 4` en `STATE_RESP` y en el WAL.
