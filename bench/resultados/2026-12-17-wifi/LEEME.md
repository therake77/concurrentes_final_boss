# Mediciones del 17 dic 2026 (WiFi, 4 PCs)

Datos crudos para el informe. Cada CSV es la salida tal cual de su herramienta (`bench/consenso`, `bench/ia`,
`bench/barrido`) y de los `MainServer` (`metricas-<id>.csv`, `latencias-<id>.csv`). Las secuencias de rostros y las
fotos de alta **no** están aquí (datos personales, D-21).

## Despliegue

Red WiFi de casa, 192.168.1.0/24 (columna `red = wifi`; D-18: no mezclar con LAN). Configuración:
`config/cluster.properties` con `node.4` en acecom, la línea comentada (umbral 0,40, `camaras.fps=3`).

| PC | IP | SO, núcleos | Corrió |
| --- | --- | --- | --- |
| PC1 (Jarem) | 192.168.1.187 | Fedora, 8 | MainServer 1, generador de carga de los bancos, simulador de cámaras (`camara-sim`) |
| PC2 (Aaron) | 192.168.1.210 | Fedora, 16 | MainServer 2, AIController A, AIWorker |
| PC3 (Amir) | 192.168.1.162 | CachyOS, 16 | MainServer 3, AIController B, AIWorker |
| PC4 (acecom) | 192.168.1.116 | Ubuntu 26.04, 8 | MainServer 4 |

**A tener en cuenta en el informe:**

- El nodo 4 corrió en **acecom, una PC de reemplazo** (la de Estalin, Windows, no tenía SSH a tiempo). Es más lenta.
- El **simulador de cámaras corrió en la PC1**, que también tiene el MainServer 1: comparten CPU (D-31 pide otra PC;
  acecom tenía el firewall cerrado salvo los puertos del MainServer).
- **Bytes por commit** y **CPU/RAM de las instancias remotas**: las herramientas no los miden hoy (`n/d`).
- Solo WiFi; falta la corrida en LAN por cable (D-20).

## 1. Consenso (`consenso/resultados.csv`, D-20)

Transacción = una `DETECTION` sintética de 108 B; 8 conexiones × ventana 64; 200 de calentamiento. Ninguna carga
llegó al corte de 10 min: todo es medido, sin proyecciones.

| Algoritmo | 1k | 10k | 100k | 1M (commits/s) | p50 / p99 en 1M | mensajes por commit | silencio máx. al matar al líder |
| --- | --- | --- | --- | --- | --- | --- | --- |
| VR | 5 879 | 8 374 | 13 905 | 14 501 (69 s) | 33 / 72 ms | 0,26 | 1 613 ms |
| Tendermint | 3 853 | 5 660 | 5 498 | 5 007 | 94 / 239 ms | 3,1 | 1 755 ms |
| Narwhal | 3 376 | 3 761 | 3 992 | 3 836 | 122 / 298 ms | 0,10 | 1 150 ms |
| HotStuff | 2 327 | 3 109 | 3 026 | 3 009 | 158 / 350 ms | 3,1 | 3 757 ms |

- Todas las corridas normales: `verificador OK` (mismo `hashHistorial` en los 4 nodos).
- Recuperación: carga de 200k y `kill -9` al líder 5 s después de empezar (`--evento-falla`). Esas filas dicen
  `sin-converger` solo porque el nodo muerto no responde al verificador; los 3 vivos coinciden. `silencio_max_ms` es
  la medida de la caída (en VR, el plazo de cambio de vista de 1,5 s más la elección).
- Las tres primeras filas de VR (12:31) son una corrida de prueba anterior en la misma corrida de nodos; la tabla usa
  la segunda (12:32–12:34). Además, esa segunda corrida reusó el WAL de la primera (mismo nombre de corrida).
- `msgs_por_commit` incluye latidos; Narwhal y VR agrupan muchas entradas por mensaje.
- `consenso/lineas-codigo.csv`: VR 613 líneas, Tendermint 649 (1,06×), Narwhal 767 (1,25×), HotStuff 888 (1,45×).

## 2. Inferencia (`inferencia/inferencia.csv`, D-20)

`bancoia inferencia` contra el controller A con el modelo de 5 000 identidades (D-38). Workers con todos sus núcleos
(16, 16 y 8).

| Workers | Lote 1, 16 en vuelo | Lote 8, 32 en vuelo |
| --- | --- | --- |
| 1 (PC2) | 504 recortes/s, p50 29 ms | 909 recortes/s, p50 280 ms |
| 2 (+ PC3) | 575, p50 26 ms | 1 489, p50 169 ms |
| 3 (+ PC1) | 581, p50 26 ms | 1 995, p50 125 ms |

Con lote 1 el límite es la ida y vuelta por WiFi (16 en vuelo ÷ 26 ms ≈ 615/s), no los workers. Con lote 8 se ve el
escalado: 2,2× con 3 workers. Sin `BUSY` ni fallas.

## 3. Escalabilidad en c cámaras (`camaras/`, D-31)

Secuencias de 60 s grabadas a 5 fps con las cámaras web de 3 integrantes (con su consentimiento), servidas en bucle
por `camara-sim` a 10 fps; cada c rota las 3 secuencias (`urls-12.txt`, `urls-24.txt`). 2 AIWorker. Muestreo de
3 fps por cámara. 15 s de calentamiento y 40 s de medición por punto. `resumen.csv` lo arma `barrido resumir`.

| c | Con filtro (D-15): fps/cám | Sin filtro: fps/cám (mín.) | descartados | DETECTION/s | p50 / p99 frame → commit |
| --- | --- | --- | --- | --- | --- |
| 3 | 3,00 | 3,00 (3,00) | 0 | 8,9 | 236 / 726 ms |
| 6 | 3,00 | 3,00 (3,00) | 0 | 17,9 | 226 / 369 ms |
| 12 | 3,00 (2,98) | 3,00 (3,00) | 0 | 35,7 | 244 / 397 ms |
| 24 | — | 2,93 (2,63) | 90 | 70,5 | 587 / **2 359 ms** |

- **Punto de saturación: c = 24 sin filtro** (p99 > 2 s y frames descartados por la cola).
- Con filtro casi no hay `DETECTION` (una por cámara y persona, luego 15 s de silencio), por eso no hay latencias.
- La última línea de `barrido resumir` («punto de saturación: filtro-2w c = 3») está mal: mezcla las dos etiquetas.
  La tabla muestra que con filtro no se saturó.

## 4. Prueba funcional (`demo1/`)

Corrida `demo1` con las cámaras web reales (cámara 1 en PC1, cámara 2 en PC3) y altas desde Android:
`metricas-<id>.csv` y `latencias-<id>.csv` de los nodos 1–3. Prueba manual de caída (VR): el líder (nodo 1) muere con
`kill -9`; nodo 2 es líder en menos de 1,8 s; `INSTANCE_DOWN 1` y la cámara 1 vuelve a procesarse en el nodo 2 unos
3,5 s después de la caída; al relanzarlo, el nodo 1 se reconstruye desde su WAL, propone `INSTANCE_UP` y recupera su
cámara en 2 s, con el mismo hash en los 4.

## Otras fuentes

- Entrenamiento secuencial frente a distribuido (D-32) y exactitud del modelo: `aicontroller-go/modelos/entrega/RESUMEN.md`.
- Umbral y modelo oficial: `docs/decisiones.md` D-38.
