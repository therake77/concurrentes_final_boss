# Cliente web vigilante

Cliente vigilante del criterio D-30 (`docs/decisiones.md`), con el nombre **Vigía**. Tiene dos vistas en la barra
superior:

- **Detecciones:** tabla en vivo con una fila por rostro detectado (miniatura recortada en el navegador, nombre o
  «Desconocido», cámara, fecha y hora de la captura). Un clic en una fila abre el detalle con el frame completo y la
  caja del rostro. Failover a otra instancia sin perder ni repetir filas.
- **Cámaras:** muro con la imagen en vivo de cada cámara del catálogo y la última persona detectada en ella.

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
| `index.html`, `estilos.css` | página y estilos (paleta común con Android; claro y oscuro según el sistema) |
| `js/trama.js` | tramas, `Escritor` y `Lector` (u8…u64, `str`, `bytes`), `Acumulador` de tramas |
| `js/mensajes.js` | tipos y mensajes de `interfaces.md` §2 y §2.4, `STATE_RESP` |
| `js/entradas.js` | sobre y cuerpos de las entradas del log (`maquina-estados.md` §1, §2, §5) |
| `js/modelo.js` | filas (acotadas), personas, cámaras, Ocurrencias (`MANUAL_ENTRY`); dedupe por índice y brechas |
| `js/geometria.js` | recorte de la miniatura, escala y caja del frame ampliado, fecha y hora |
| `js/sha256.js` | SHA-256 a mano, para verificar los frames del almacén |
| `js/transporte.js` | cliente del túnel de la pasarela (`/api/config`, `/api/conectar`, `/api/tunel/<id>`) |
| `js/conexion.js` | correlación por `reqId`, plazos |
| `js/sesion.js` | arranque (§2.3) y failover del vigilante |
| `js/archivos.js` | `FILE_GET` de frames con failover y caché LRU |
| `js/administracion.js` | acciones de administración: `CAMERA_ADD`, `CAMERA_REMOVE` y `MODEL_ACTIVATE`, con failover |
| `js/muro.js` | muro de cámaras: lógica pura (`ultimaPorCamara`, `esperaReintento`, `haceTexto`) y su DOM |
| `js/iconos.js` | íconos SVG en línea que se arman desde JavaScript |
| `js/interfaz.js`, `js/panel-admin.js`, `js/principal.js` | DOM (solo navegador): Detecciones, panel de administración, arranque y vistas |
| `pruebas/` | pruebas y herramientas (ver abajo) |

Todo salvo `interfaz.js`, `panel-admin.js`, `iconos.js`, `principal.js` y la clase `Muro` corre igual en el navegador
y en Node.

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

## Panel de administración

El botón **Administración** de la barra abre un panel para lo que ningún otro cliente hace:

- **Cámaras:** lista las del catálogo con su URL; agrega una (número, nombre y la URL que imprime el programa de la
  cámara al arrancar, `url: http://<ip>:<puerto>/video`) con `SUBMIT` de `CAMERA_ADD`, y quita una con
  `CAMERA_REMOVE`. La instancia dueña de la cámara (D-12) empieza a leerla sola.
- **Modelos:** activa un modelo con `MODEL_ACTIVATE`. Se elige el `.cubw` (el tipo sale de su cabecera y el SHA-256
  se calcula en el navegador; el archivo no se sube) o se pega su SHA-256. El modelo tiene que estar importado antes
  en los `AIController` (`aicontroller importar`).

El servidor no distingue papeles (`CLIENT_HELLO` no autentica, `interfaces.md` §2.1): el panel es solo una pantalla
más del mismo cliente. Cada acción usa su propia conexión, sigue los `REDIRECT` y reintenta en otra instancia ante
`ERROR 5` o una instancia caída, con la misma entrada (misma clave `origen`+`seq`, así que nunca se aplica dos veces).
Los demás errores (por ejemplo `32`, la cámara ya existe) se muestran sin reintentar. Lo confirmado llega como
`EVENT` y aparece en el panel y en el catálogo sin recargar. `despliegue/Admin.java` hace lo mismo por línea de
comandos.

## Muro de cámaras

La vista **Cámaras** muestra una cuadrícula (`repeat(auto-fill, minmax(320px, 1fr))`, 2×2 con cuatro cámaras) con
un recuadro por cámara del catálogo. Las imágenes llegan por la pasarela, no directo de la cámara:

- El navegador abre unas 6 conexiones HTTP/1.1 por servidor y el vigilante ya usa 2 (los túneles SSE). Por eso la
  cuadrícula no abre un MJPEG por cámara: cada recuadro pide `GET /api/camara/<id>/foto?t=<n>` encadenado (la
  siguiente sale cuando termina la anterior, más 300 ms), así hay como mucho una petición por cámara.
- Un clic (o Enter) amplía el recuadro a toda la vista y solo entonces se abre el MJPEG `GET /api/camara/<id>` (una
  conexión); los demás recuadros se pausan. Esc o otro clic vuelve a la cuadrícula y quita el `src` del MJPEG.
- Si una foto da error (503 sin señal, 404) o no responde en 10 s, el recuadro muestra «Sin señal» y reintenta con
  espera creciente: 2, 4, 8, 16 y 30 s. Con la primera imagen la espera vuelve a 2 s. El MJPEG ampliado que se queda
  quieto 15 s (la pasarela lo cierra si la cámara se calla, y Chrome no lo avisa) se reabre.
- La etiqueta «Ana Torres · hace 12 s» (o «Desconocido», en naranja) sale de las `DETECTION` que el modelo ya recibe;
  el «hace» se actualiza cada segundo.
- Al salir de la vista, o al ocultar la pestaña, se detienen los sondeos y se quitan los `src`.
- Las altas y bajas de cámaras (`CAMERA_ADD`, `CAMERA_REMOVE`) llegan por el oyente del modelo y la cuadrícula se
  actualiza sola.

## Decisiones de interfaz

- Una fila por rostro detectado (por caja de la `DETECTION`), la caja 0 arriba. Igual que el cliente Android.
- Las `DETECTION` sintéticas del banco de pruebas (`idInstancia 0`) no tienen rostro ni frame: se cuentan en el
  panel de conexión y no se listan.
- Los `MANUAL_ENTRY` van a una lista aparte («Ocurrencias», últimas 100); no son filas de la tabla.
- La jerga técnica (instancia, líder, índice, algoritmo, corrida) va en segundo plano: primero una línea simple
  («Conectado a la instancia 2 · 48 detecciones») y debajo, más pequeño, el detalle.
- Memoria acotada: 1000 filas, 100 Ocurrencias, 40 frames (12 MiB) en la caché LRU; la miniatura de cada fila
  es un JPEG de 64×64 (unos 2 KB) y los bitmaps se liberan apenas se recorta.
- Miniatura: cuadrado centrado en la caja con 25 % de margen por lado, desplazado para no salirse del frame.
- Detalle de una detección: se dibujan todas las cajas; la elegida en verde neón con el nombre, las demás en blanco
  translúcido. Al lado, los datos (persona, cámara, fecha y hora) y, más pequeño, el detalle técnico (similitud,
  instancia, índice y versión del modelo).
- `idCliente` = `web-<8 hex>`, generado una vez y guardado en `localStorage` (con `try/catch`).
