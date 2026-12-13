# Cliente web vigilante

Cliente vigilante del criterio D-30 (`docs/decisiones.md`): tabla en vivo con una fila por rostro detectado
(miniatura recortada en el navegador, nombre o "desconocido", cámara, fecha y hora de la captura), clic en una fila
para ver el frame completo ampliado con la caja del rostro, y failover a otra instancia sin perder ni repetir filas.

JavaScript del navegador, sin bibliotecas, sin npm y sin paso de compilación. No usa WebSocket: habla el protocolo
binario de `docs/interfaces.md` §2 y §2.4 por la pasarela web de `mainserver-java` (SSE de bajada, POST de subida).

## Cómo servirlo

La pasarela sirve esta carpeta como archivos estáticos y hace de túnel hacia los puertos de clientes y de archivos de
los nodos. Con `mainserver-java` compilado (`cd mainserver-java && ./build.sh`) y el archivo de configuración del
clúster (el mismo que usan los nodos):

```
cd mainserver-java
java -cp build/classes mainserver.pasarela.Main --config <cluster.properties> --port 8080 --static ../cliente-web
```

Se abre `http://127.0.0.1:8080/`. Opciones de la pasarela: `--config`, `--port`, `--static` (obligatorias) y
`--bind <dirección>` (por omisión `127.0.0.1`; con `0.0.0.0` se puede abrir desde otra PC de la LAN). El cliente no
necesita contextos seguros (no usa `crypto.subtle`: el SHA-256 está escrito a mano), así que sirve también por la IP
de la LAN. Claves opcionales del archivo de configuración: `web.heartbeat`, `web.maxBody`, `web.maxTunnels` (16: un
vigilante usa dos túneles, uno de clientes y uno de archivos).

La pasarela solo sirve `.html`, `.js`, `.css`, `.svg`, `.png` e `.ico`; por eso los módulos son `.js`.

## Estructura

| Archivo | Qué hace |
| --- | --- |
| `index.html`, `estilos.css` | página y estilos (claro y oscuro según el sistema) |
| `js/trama.js` | tramas, `Escritor` y `Lector` (u8…u64, `str`, `bytes`), `Acumulador` de tramas |
| `js/mensajes.js` | tipos y mensajes de `interfaces.md` §2 y §2.4, `STATE_RESP` |
| `js/entradas.js` | sobre y cuerpos de las entradas del log (`maquina-estados.md` §1, §2, §5) |
| `js/modelo.js` | filas (acotadas), personas, cámaras, registros manuales; dedupe por índice y brechas |
| `js/geometria.js` | recorte de la miniatura, escala y caja del frame ampliado, fecha y hora |
| `js/sha256.js` | SHA-256 a mano, para verificar los frames del almacén |
| `js/transporte.js` | cliente del túnel de la pasarela (`/api/config`, `/api/conectar`, `/api/tunel/<id>`) |
| `js/conexion.js` | correlación por `reqId`, plazos |
| `js/sesion.js` | arranque (§2.3) y failover del vigilante |
| `js/archivos.js` | `FILE_GET` de frames con failover y caché LRU |
| `js/interfaz.js`, `js/principal.js` | DOM (solo navegador) y arranque |
| `pruebas/` | pruebas y herramientas (ver abajo) |

Todo salvo `interfaz.js` y `principal.js` corre igual en el navegador y en Node.

## Pruebas

Solo hace falta Node (v22 o más nuevo), sin paquetes:

```
cd cliente-web
node --test
```

Cubre: codificación y decodificación con los ejemplos hexadecimales de `interfaces.md` §2.7 y las entradas del kit de
`maquina-estados.md` §7 (copiados en `pruebas/ejemplos.mjs`), el EVENT de una `DETECTION`, el recorte de la miniatura,
el modelo (dedupe, brechas, cota de memoria), SHA-256, el cliente del túnel con un `fetch` falso y la sesión con un
clúster falso en memoria (failover, brecha, `ERROR 13`, instancia congelada, instancia atrasada, instancia que repite
`EVENT`, cambio de corrida).

### Integración contra el clúster real

```
cd mainserver-java && ./build.sh && cd ../cliente-web
node pruebas/integracion.mjs [--nodo-inicial 1] [--algoritmo vr|tendermint]
```

Lanza 4 nodos y la pasarela, comprueba los archivos estáticos y, con los mismos módulos JS que usa el navegador y solo
por la API HTTP de la pasarela, hace `SUBMIT`, `FILE_PUT` y `FILE_GET`, abre la sesión del vigilante, mata la instancia
a la que está conectada y comprueba que no se pierde ni se repite ningún índice. Código de salida 0 si todo pasó.

### Demostración sin cámaras

El `SUBMIT` de un cliente solo admite `DETECTION` sintéticas (`interfaces.md` §2.2); las reales las proponen las
cámaras. Para ver la tabla con rostros, miniaturas y el frame ampliado sin cámaras:

```
cd cliente-web
node pruebas/nodo-demo.mjs --pasarela 8080 [--cada 2500] [--matar-en 10000]
```

Levanta 3 nodos de mentira (protocolo real sobre sockets TCP, frames PNG generados) y la pasarela, y agrega una
detección cada `--cada` ms. Por la entrada estándar: `matar <id>`, `revivir <id>`, `salir`. Con `--matar-en`, cae
sola la instancia a la que se conectó el navegador, para ver el failover.

## Decisiones de interfaz

- Una fila por rostro detectado (por caja de la `DETECTION`), la caja 0 arriba. Igual que el cliente Android.
- Las `DETECTION` sintéticas del banco de pruebas (`idInstancia 0`) no tienen rostro ni frame: se cuentan en el
  panel de conexión y no se listan.
- Los `MANUAL_ENTRY` van a una lista aparte ("Registros manuales", últimos 100); no son filas de la tabla.
- Memoria acotada: 1000 filas, 100 registros manuales, 40 frames (12 MiB) en la caché LRU; la miniatura de cada fila
  es un JPEG de 64×64 (unos 2 KB) y los bitmaps se liberan apenas se recorta.
- Miniatura: cuadrado centrado en la caja con 25 % de margen por lado, desplazado para no salirse del frame.
- Frame ampliado: se dibujan todas las cajas de la detección; la elegida, con trazo grueso y etiqueta con el nombre.
- `idCliente` = `web-<8 hex>`, generado una vez y guardado en `localStorage` (con `try/catch`).
