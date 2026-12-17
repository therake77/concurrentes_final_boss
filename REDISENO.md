# Rediseño de los frontends (Android y web)

Versión breve, hecha con prisa. Las fuentes de referencia son el HTML de Stitch: móvil en
`scratchpad/stitch/node_<id>.html` y web en `scratchpad/stitch-web/*.html` y `*.png`. Los cambios de texto del
vocabulario («Detecciones», «Ocurrencias», «Personas» / «Nueva persona» / «Agregar persona», «Agregar cámara») los
aplica el coordinador en la rama de integración, así que aquí no se detallan. Los nombres internos no cambian.

## 1. Sistema visual común

En Stitch hay dos sistemas: el móvil (`ds.json`) y el web (el `designMd` del proyecto 533490004779321625). El texto
del sistema web usa los mismos hex que el móvil, así que tomamos una sola paleta. Los tokens M3 que genera el HTML
web se traducen a estos nombres.

| Nombre | Hex | `Tema.java` | CSS | Stitch móvil / web |
| --- | --- | --- | --- | --- |
| azul | `#1E5AA8` | `AZUL` | `--azul` | primary / primary-container |
| azul oscuro | `#143F78` | `AZUL_OSCURO` | `--azul-oscuro` | primary-dark / primary (hover) |
| azul claro | `#E8F0FB` | `AZUL_CLARO` | `--azul-claro` | primary-accent-bg / surface-container-low |
| verde (acción) | `#2EA043` | `VERDE` | `--verde` | action-green / secondary |
| naranja (desconocido, aviso) | `#B45309` | `NARANJA` | `--naranja` | warning / tertiary |
| fondo naranja | `#FDF0D5` | `NARANJA_CLARO` (nuevo) | `--naranja-claro` | — / tertiary-fixed |
| rojo (error, en vivo) | `#B3261E` | `ROJO` | `--rojo` | error |
| texto | `#1B2430` | `TEXTO` | `--texto` | on-surface |
| texto secundario | `#5F6B7A` | `GRIS` | `--texto-2` | on-surface-variant |
| superficie | `#FFFFFF` | `BLANCO` (nuevo) | `--superficie` | surface / surface-container-lowest |
| superficie 2 | `#EEF1F5` | `GRIS_CLARO` | `--superficie-2` | surface-container |
| fondo de página (web) | `#F4F6F8` | — | `--fondo` | — / background |
| borde | `#CBD2DC` | `BORDE` (nuevo) | `--borde` | outline |
| divisor | `#E2E6EC` | `DIVISOR` (nuevo) | `--divisor` | outline-variant |
| deshabilitado | `#D8DEE6` | `DESHABILITADO` (nuevo) | `--deshabilitado` | disabled-surface |
| subtexto en cabecera | `#D6E3FF` | `SUBTEXTO_CABECERA` (nuevo) | — | header-subtext |
| neón (caja del rostro) | `#39FF14` | `NEON` (nuevo) | `--neon` | detection-neon |
| fondo de cámara | `#0B0E14` | `NEGRO_CAMARA` (nuevo) | `--negro-camara` | camera-backdrop |

- **Botón verde:** texto `TEXTO` (#1B2430) sobre `VERDE`, como en el HTML móvil. El blanco sobre `#2EA043` da un
  contraste de 3,4:1 y no pasa AA; el texto oscuro da 4,6:1. El HTML web usa otro verde (`#006E23`) con texto blanco;
  aquí se unifica en el verde con texto oscuro.
- **Tipografía (sp en Android, px en la web; peso / interlineado):** título-lg 18 / 700 / 24; título-md 16 / 700 / 22;
  título-sm 14 / 700 / 20; cuerpo-md 14 / 400 / 20; cuerpo-sm 13 / 400 / 18; etiqueta-lg 14 / 700 / 18 (13 / 600 en la
  web); etiqueta-md 12 / 500 / 16; etiqueta-sm 12 / 400 / 14 (11 / 600 en la web); mono-md 13 / 18; mono-sm 12 / 16.
  Web: titular-md 20 / 600 / 28 y titular-sm 16 / 600 / 24.
- **Fuentes:** en Android, `sans-serif` (Roboto del sistema) y `monospace`. En la web, la pila del sistema
  `system-ui, -apple-system, 'Segoe UI', Roboto, sans-serif` y `ui-monospace, 'Cascadia Mono', Consolas, monospace`.
  No hay Google Fonts ni CDN.
- **Radios:** 8 dp/px en todo; 4 en las etiquetas pequeñas (como «Desconocido» o el número sobre una foto); el punto
  de estado es circular.
- **Espaciado:** 4 / 8 / 12 / 16 / 24.
- **Alturas:** cabecera de 56 dp; barra inferior de 60 dp (ícono de 20 dp y etiqueta-sm); botón principal de 44 dp y
  secundario de 40 dp; en la web, botones de 36 px.
- **Estados:**
  - Presionado: opacidad 0,8 en el botón principal; el secundario pasa a fondo `DIVISOR`.
  - Deshabilitado: fondo `DESHABILITADO` con texto `GRIS`, en vez de bajar la opacidad.
  - Error: texto `ROJO`; las tarjetas de error llevan borde `ROJO`.
  - Foco en la web: anillo de 2 px `AZUL`.
- **Íconos:** Stitch usa Material Symbols, que no se puede cargar sin internet.
  - Android: `VectorDrawable` escritos a mano en `res/drawable/ic_*.xml`, con tinte por código.
  - Web: SVG en línea con `currentColor`.
  - Íconos necesarios: `visibility` (Detecciones), `edit_note` (Ocurrencias), `person_add` (Personas), `videocam`
    (Cámara), `settings` (Ajustes y el botón Administración), `refresh` (Recargar), `content_copy` (copiar URL),
    `close`, `check_circle` (aviso de éxito) y `grid_view` (vista Cámaras en la web).

## 2. Paquetes de trabajo

Orden de dependencias: **AND-0** primero; después **AND-1, AND-2, AND-3 y AND-4** en paralelo. **WEB** es
independiente de todos los anteriores.

### AND-0 base

Archivos: `Tema.java`, `PrincipalActivity.java`, `Pantalla.java`, los nuevos `res/drawable/ic_*.xml` y uno nuevo,
`Piezas.java`, si `Tema` crece demasiado.

1. Paleta y tipografía de la sección 1 en `Tema`.
2. Barra inferior: cinco pestañas con ícono y etiqueta, fondo `BLANCO`, línea superior `DIVISOR` y alto de 60 dp. La
   pestaña activa va en `AZUL` y negrita; las demás en `GRIS`.
3. API que deben usar las pantallas:
   - `cabecera(Context, String titulo)`: barra `AZUL` de 56 dp con el título en blanco.
   - `cabeceraEstado(Context)`: devuelve una cabecera con dos `TextView`, la línea simple y el detalle mono en
     `SUBTEXTO_CABECERA`.
   - `botonPrincipal(Context, String)`: fondo `VERDE`, texto `TEXTO` y 44 dp.
   - `botonSecundario(Context, String)`: fondo `GRIS_CLARO`, borde `BORDE` y 40 dp.
   - `botonPeligro(Context, String)`: fondo `ROJO` y texto blanco.
   - `botonIcono(Context, int icono, String descripcion)`: 36 dp.
   - `activar(Button, boolean)`: sigue igual, pero pinta con `DESHABILITADO`.
   - `campo(Context, String pista, int tipo)`: borde `BORDE` de 1 dp y radio 8.
   - `campoMono(...)`
   - `etiquetaCampo(Context, String)`: etiqueta-md.
   - `tarjeta(Context, int fondo)`: radio 8, borde `DIVISOR` y relleno de 12.
   - `segmentado(Context, String a, String b)`: selector de dos opciones.
   - `progreso(Context)`: `ProgressBar` horizontal del SDK en `AZUL`.
   - `divisor(Context)`
   - `insignia(Context, String, int fondo, int texto)`
   - `icono(Context, int res, int color)`
   - `estilo(TextView, Estilo)`: `Estilo` es un enum con los estilos de la sección 1.

### AND-1 Detecciones + Detalle

Archivos: `PantallaVigilante.java`, `PantallaDetalle.java`, `VistaFrame.java` y `Miniaturas.java`.

1. Cabecera de estado. Arriba va la línea simple, «Conectado · N detecciones» o «Sin conexión». Debajo va la línea
   mono con el detalle técnico: instancia, IP:puerto, algoritmo, corrida e índice. Sin conexión, el fondo es
   `AZUL_OSCURO`.
2. Fila de la lista:
   - Miniatura de 72 dp con radio 8 y borde `DIVISOR`.
   - Nombre en título-md (`NARANJA` si es desconocido), cámara en cuerpo-sm, fecha en cuerpo-sm `GRIS` y similitud e
     índice en mono-sm `GRIS`.
   - Relleno 16/12 y divisor `DIVISOR`.
3. Detalle:
   - Fondo `NEGRO_CAMARA` y cabecera `AZUL` con «‹ Volver» en `AZUL_OSCURO`.
   - Frame en 4:3 con la caja en `NEON` y las otras caras en blanco translúcido.
   - Datos debajo: nombre en título-md, cámara, hora y dos líneas mono en `SUBTEXTO_CABECERA` con el detalle técnico.
   - Mientras carga, una barra de progreso. Si falla, una tarjeta oscura con borde `ROJO` y el botón principal
     «Reintentar».

### AND-2 Ocurrencias

Archivos: `PantallaRegistros.java`, `TareaRegistros.java` y `nucleo/.../ClienteRegistros.java`, solo sus avisos.

1. Cabecera simple.
2. Texto multilínea con contador alineado a la derecha y botón principal a todo el ancho.
3. Divisor; después la sección «En masa»: etiqueta y campo «cantidad» en mono, dos botones secundarios a todo el
   ancho, y Cancelar y Reintentar en dos columnas.
4. Resumen en título-sm.
5. Barra de progreso: `ProgressBar` del SDK, viable. Para alimentarla, `TareaRegistros` expone `int total()` e
   `int resueltos()`.
6. Historial en mono-sm `GRIS` con divisores, con líneas del tipo «índice N · texto · confirmada/rechazada».

### AND-3 Personas

Archivos: `PantallaAlta.java`, `TareaAlta.java` y, en `nucleo/.../`, `ClienteAlta.java` y `ErrorRemoto.java` (solo sus
textos).

1. Cabecera simple.
2. Etiqueta y campo de nombre; debajo, el contador de fotos en cuerpo-sm.
3. Tira de fotos de 72 dp con el número en una insignia `TEXTO` sobre la esquina. Los huecos que faltan hasta el
   mínimo van punteados con `GradientDrawable.setStroke` y guiones.
4. «Tomar foto» y «Elegir de archivos» en dos columnas; debajo, la ráfaga, todos como botones secundarios.
5. Botón principal; estado en cuerpo-sm (`AZUL` en curso, `ROJO` si hay error); consejo en `GRIS`.
6. Diálogo de la cámara del sistema: `AlertDialog` con una vista propia, filas con el título en título-sm y la URL en
   mono-sm.

### AND-4 Cámara + Ajustes

Archivos: `PantallaCamara.java`, `TareaCamara.java` (solo los textos de fase) y `PantallaAjustes.java`.

1. Vista previa de cámara:
   - Va arriba, en 4:3, con radio 8 y fondo `NEGRO_CAMARA`.
   - Mientras captura, lleva la insignia «● EN VIVO» en `ROJO`.
   - Detenida, muestra un recuadro `GRIS_CLARO` con el texto «Cámara detenida».
2. «Lente» con el selector segmentado Trasera/Frontal (7/12 del ancho) y «Puerto» en mono (5/12).
3. Botón a todo el ancho: principal «Iniciar cámara» o de peligro «Detener».
4. Tarjeta `AZUL_CLARO` «Direcciones para agregar esta cámara». Cada URL va en una fila blanca con la etiqueta
   (MJPEG / Instantánea), la URL en mono y un botón de copiar. Copiar usa `ClipboardManager` del SDK, viable.
5. Tres indicadores en `GRIS_CLARO`: resolución, fps y clientes. Los frames publicados van en una línea pequeña.
6. Línea de estado `ROJO` si hay error; nota en `GRIS` y, debajo, el texto técnico en pequeño.
7. Ajustes:
   - Cabecera simple; título-md con el subtexto del formato y campo mono de cinco líneas.
   - «Red del laboratorio» y «Emulador» en dos columnas, después «Guardar y reconectar» (principal) y «Recargar»
     (secundario).
   - Pie con un divisor y el id y el origen en mono-sm seleccionable.

### WEB (todo `cliente-web/`)

Archivos: `index.html`, `estilos.css`, `js/interfaz.js`, `js/panel-admin.js`, `js/administracion.js` (solo textos),
`js/principal.js`, el nuevo `js/muro.js`, `pruebas/` y `LEEME.md`. Es un solo paquete porque todos comparten
`index.html` y `estilos.css`.

1. `estilos.css` reescrito con las variables de la sección 1, sin Tailwind ni fuentes externas.
2. Barra superior blanca de 56 px:
   - A la izquierda, «Vigía» en titular-md y una píldora de estado con el punto verde, «Conectado».
   - A la derecha, las vistas **Detecciones | Cámaras** y los botones «Administración» (secundario, ícono ⚙) y
     «Recargar» (`AZUL`, ícono ↻).
3. Detecciones:
   - Tabla dentro de una tarjeta, con la cabecera en `GRIS_CLARO` y miniaturas de 48 px.
   - «Desconocido» como etiqueta naranja sobre `NARANJA_CLARO`; fecha y hora en mono.
   - A la derecha, la columna lateral de 4/12 con estas tarjetas:
     - Conexión: primero la línea simple «Conectado · N detecciones»; debajo, una caja `AZUL_CLARO` en mono con
       líder, confirmado, recibido, algoritmo, corrida, modelos y cliente.
     - Cámaras: «1 · Puerta».
     - Personas: el nombre; el id va pequeño.
     - Ocurrencias: «#índice · texto».
4. Detalle (`<dialog>`):
   - Cabecera con «Detalle de una detección» y el índice en una insignia mono.
   - A la izquierda, el frame (8/12) con la caja `NEON`.
   - A la derecha, «Datos de la detección»: persona, cámara y fecha y hora. Debajo, un bloque «Detalle técnico» más
     pequeño con similitud, instancia, índice y modelo (`versionModelo` ya está en la detección).
   - Pie con el botón «Cerrar».
5. Administración (`<dialog>`):
   - Lista de cámaras con número, nombre, URL en mono y «Quitar» en `ROJO`.
   - Formulario en una fila: Número, Nombre, URL y «Agregar cámara».
   - Sección de modelos con «En uso: …» a la derecha.
   - El resultado de cada acción aparece como aviso verde (éxito) o naranja (error).
6. **Muro de cámaras.** Es una vista nueva, «Cámaras», en la barra superior.
   - **Contenido:** una cuadrícula con el video en vivo de todas las cámaras del catálogo. Usa
     `grid-template-columns: repeat(auto-fill, minmax(320px, 1fr))`, así que con 4 cámaras queda en 2×2. La
     asignación D-12 no cambia: la vista solo muestra las cámaras.
   - **Video:** llega por la pasarela, no directo de la cámara. Cada recuadro usa `<img src="/api/camara/<id>">`, el
     MJPEG `multipart/x-mixed-replace` de como mucho 5 fps. La pasarela responde 404 si la cámara no está en el
     catálogo y 503 si no hay señal o hay demasiados espectadores; además, cierra la respuesta si la cámara se calla
     5 s. `GET /api/camara/<id>/foto` devuelve el último JPEG.
   - **Recuadro:** tarjeta blanca con radio 8.
     - Cabecera: «N · nombre» y un punto de estado: verde con señal, rojo sin señal, naranja con pulso al reconectar.
     - Imagen: `<img>` en 4:3 con `object-fit: contain` sobre fondo `NEGRO_CAMARA`.
     - Etiqueta superpuesta con la última persona detectada en esa cámara: «Ana Torres · hace 12 s», o «Desconocido»
       en naranja. Sale de los `EVENT` de `DETECTION` que el modelo ya recibe, sin cambios en el servidor. El «hace»
       se actualiza cada segundo.
   - **Comportamiento:**
     - Si el `<img>` da error o se corta, el recuadro muestra «Sin señal» y reintenta con espera creciente: 2, 4, 8…
       hasta 30 s. Al llegar un frame, la espera vuelve a 2 s.
     - Al salir de la vista se quitan los `src` para cortar los streams.
     - La cuadrícula reacciona a `CAMERA_ADD` y `CAMERA_REMOVE` a través del oyente de catálogo del modelo.
     - Un clic amplía el recuadro a pantalla completa dentro de la vista; Esc o un clic vuelve a la cuadrícula.
   - **Código:** va en `js/muro.js`, con la lógica pura separada del DOM:
     - `ultimaPorCamara(filas)` → `Map<idCamara, {nombre, horaMs}>`.
     - `esperaReintento(n)` → `min(2000·2^n, 30000)`.
     - `haceTexto(ms)`
     - Las pruebas de la lógica pura van en `pruebas/muro.test.mjs`.
   - **Dependencia:** para probarlo de punta a punta hace falta la rama de la pasarela
     (`amir/rediseno-pasarela-video`). El código web se escribe en paralelo contra este contrato.

## 3. Decisiones pendientes (no implementar hasta que el usuario decida)

- **Fuentes empaquetadas.** Recomiendo no empaquetarlas: se usan las del sistema. Además, la pasarela solo sirve
  `.html`, `.js`, `.css`, `.svg`, `.png` e `.ico`, así que no puede servir `.woff2`.
- **Modo oscuro de la web.** Stitch solo trae el modo claro. Recomiendo quitar el modo oscuro.
- **Mínimo de fotos.** Stitch dice «de 5 a 10»; `arquitectura.md` dice 5 a 10, `interfaces.md` (congelado) dice 3 a
  10 y el código usa 3. Recomiendo mostrar las constantes de `ClienteAlta` y avisar al equipo de la contradicción en
  `docs/`.
- **Fuera de alcance:**
  - El punto «en línea» por cámara en la tarjeta Cámaras de Detecciones: el protocolo no informa el estado de las
    cámaras. El estado del muro sí existe, porque sale del `<img>`.
  - La hora de las ocurrencias en la web: `MANUAL_ENTRY` no lleva hora.
  - El estado «pendiente» en el historial de Ocurrencias.
  - Los selectores «Estado:» y «Vista:», que son solo de demostración.
  - Los filtros de la tabla del detalle web.

## 4. Riesgos de fusión

- `Tema.java` lo toca solo AND-0. Si una pantalla necesita una pieza nueva, la crea como método privado en su propio
  archivo y avisa.
- `PrincipalActivity` (las pestañas, los toasts del permiso y «Elegir de archivos») es solo de AND-0. Sus textos los
  aplica el coordinador.
- El núcleo está repartido por archivo: `ClienteRegistros` es de AND-2; `ClienteAlta` y `ErrorRemoto` son de AND-3.
  Las pruebas `PruebasProtocolo`, `PruebasEscritura` e `IntegracionMainServer` comprueban subcadenas («detector de
  rostros activo», «entre 3 y 10 fotos», «Ya existe», «no pueden»…), que deben conservarse.
- `Fila.nombre()` devuelve «desconocido», y así lo comprueban `PruebasModelo` y `PruebasSesion`. La mayúscula se pone
  en la pantalla, sin tocar el núcleo.
- En la web, `pruebas/integracion.mjs` comprueba `<title>Vigilante</title>`: se actualiza en el mismo cambio que el
  título.
