# Qué falta en la presentación

Estado tras incorporar las mediciones del 17 dic (`bench/resultados/2026-12-17-wifi/` y `aicontroller-go/modelos/entrega/`).
El mazo tiene 33 páginas y el guion 7. Para entregar: `./compilar.sh final`, que se niega mientras quede una casilla
amarilla `FILL` o la palabra `pending`, y si pasa copia el PDF a `../entrega/presentacion.pdf`.

## Ya incorporado (con su fuente)

El 17 dic la Parte III quedó en sus 5 primeras láminas (el log y los cuatro algoritmos): se quitaron la comparación, la
verificación, el benchmark de consenso (D-20) y el cliente web. Los datos del benchmark siguen en
`bench/resultados/2026-12-17-wifi/consenso/`. Expositores: Parte I Jarem, Parte III Aarón.

| Lámina | Qué | Fuente |
| --- | --- | --- |
| I-6 | barrido de cámaras c = 3, 6, 12, 24 (con y sin filtro) | `camaras/resumen.csv`, `latencias-*.csv` |
| II-6 | clúster real, 15 de 15 casos con cada algoritmo | `./build.sh integracion` del 17 dic |
| II-7 | exactitud contra n (ampliado-5000), tabla y gráfica | `detalles.zip`, `evaluacion/ampliado-5000/metricas_por_n.csv` |
| IV-5 | inferencia con 1, 2 y 3 workers; entrenamiento secuencial frente a distribuido en una PC | `inferencia/inferencia.csv`, `RESUMEN.md`, `cpu-tiempos/` |

La exactitud la midió el equipo de IA con `bench/exactitud-n` y **no está reproducida** por quien la presenta: el dataset de
validación (`emb-validacion.cubs`) no está en el repo por la licencia de CelebA. La lámina lo dice.

## Falta medir (4 casillas `FILL` y un `pending`)

| Dónde | Qué | Quién | Cómo |
| --- | --- | --- | --- |
| IV-5, inferencia | modo secuencial (1 hilo) | Jose | `bench/ia` (`bancoia inferencia`) |
| IV-5, inferencia | modo datos con 4 workers y modo tensor (D-8) | Jose | `bench/ia`, `tensor medir`; hacen falta 4 workers |
| IV-5, D-32 | 1 worker por PC en 2 y 4 PCs | Jose y Aaron | entrenamiento distribuido en la red real; hoy solo hay medidas en una PC |
| I-6 (texto) | c = 48, c = 24 con filtro, 4 AIWorker y matar una instancia con c = 12 | Aaron | `bench/barrido` |

## Afirmaciones que hay que confirmar

- **«La app nunca corrió en un teléfono»** (II-5, II-8, IV-6). El LEEME de las mediciones (`demo1`, sección 4) dice «altas desde
  Android». Si fue en un teléfono real, esas tres frases ya no son ciertas. Lo sabe quien hizo las altas.
- **II-4 (láminas A y B)** citan `final-externo/...`, que está fuera del repo y no va en el zip. Cambiar por rutas del repo o quitar.
- **Los avisos de I-7** sobre el cableado del detector y `MODEL_ACTIVATE` ya se corrigieron: `arrancar.sh` y `Admin.java` los cubren.

## Diferencias entre fuentes que se encontraron

- AUC del modelo oficial: el CSV da 0,9415; D-38 y `RESUMEN.md` dicen 0,942. El mazo usa el CSV.
- `consenso/resultados.csv` tiene 23 filas de datos, no 24 como dice el LEEME.
- Tras matar al líder, el CSV solo guarda `sin-converger`: lo de que «los 3 vivos coinciden» está en el LEEME, no en los datos.
- `camaras/resumen.csv`: las filas `filtro-2w` salen mal (0 fps, «saturado: sí»); el LEEME acierta, con filtro no hay latencias por diseño.
- `demo1`: la cámara 1 pasa 3 veces al nodo 2 y 2 veces vuelve al 1; los CSV solo acotan el traspaso a unos 7,8 s, no a los 3,5 s del LEEME.

## Antes de entregar

1. Quitar el último `FILL` y el último `pending` (o dejar escrito que no se midió, sin casilla).
2. `./compilar.sh final`.
3. Ensayar con el guion (`pdf/guion.pdf`): 7 páginas, unos 5 minutos por parte.
