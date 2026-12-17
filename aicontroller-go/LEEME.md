# AIController

Plano de control del subsistema de IA (D-9): `interfaces.md` §3 (`MainServer`), §4 (`AIWorker`) y §8 (el otro
controller). Solo la biblioteca estándar de Go.

```
./compilar.sh pruebas                    # Windows: compilar.bat pruebas
build/aicontroller servir -h             # todas las opciones
```

## Despliegue base (arquitectura.md §10)

```
PC2:  aicontroller servir --id A --datos data/ai-A
PC4:  aicontroller servir --id B --datos data/ai-B --par 192.168.50.12:7603
PCn:  aiworker --id pcN-w1 --controlador 192.168.50.12:7602 --controlador 192.168.50.14:7602
```

En `cluster.properties` de los `MainServer`: `ai.controller.1=192.168.50.12:7601` y
`ai.controller.2=192.168.50.14:7601`. Basta con importar los archivos en uno; el otro los pide solo:

```
aicontroller importar --datos data/ai-A detector.cubw emb-entrenamiento.cubs
aicontroller listar --datos data/ai-A
```

## Decisiones propias (ratificar)

1. **`TRAIN` que le llega a B.** Cada `MainServer` lo envía a un solo controller y `C_JOB` no lleva los parámetros. El
   que lo recibe crea un checkpoint de época 0 que los contiene; se replica como cualquier blob y A entrena. No cambia
   `interfaces.md`.
2. **Clave de un trabajo:** corrida (de `AI_HELLO`) y `jobId`, porque cada corrida empieza su log en 1. En §8 solo
   viaja el `jobId`: la corrida sale del checkpoint.
3. **`emb-v1`** (`cubw/arquitecturas.go`) es una arquitectura de partida de 488 424 parámetros con 1 000 identidades.
   Validada con CelebA: el modelo oficial (D-38) es `emb-v1` con 5 000 identidades (`modelos/LEEME.md`). Probada solo con datos sintéticos: tasa 0,01, momento 0,9, lote 32.
4. **Validación durante el entrenamiento:** 10 % de las muestras de cada clase, hasta 2 000. Es exactitud de
   clasificación; la de verificación se mide con `bench/exactitud-n`.
5. **Aumentos de D-33** solo en embeddings. El detector se entrena sin aumentos.
6. Un worker que entrena sigue atendiendo `EMBED` si no queda otro dedicado.
7. Los recortes de varios `EMBED` que esperan se juntan en una tarea (hasta `--lote-embed`).
8. `EMBED` sin workers conectados: `ERROR 99`; de un modelo que no está aquí: `ERROR 10`. `MainServer` prueba en el otro.
9. Al reiniciar con un trabajo a medias, A espera hasta 20 s a saber si B lo adoptó.

## Límites

- El rol 3 (detector centralizado, D-6) no se implementó: el contrato v1 no tiene mensajes para esa tarea.
- No hay forma de cancelar un trabajo desde `MainServer` (tampoco está en el contrato).
- Un trabajo por vez. Los checkpoints se reemplazan; modelos y datasets no se borran nunca.

## Carpeta de datos

`modelos/`, `datasets/`, `checkpoints/` (por SHA-256), `trabajos/*.json` y
`metricas/entrenamiento-<corrida>-<job>.csv`, con una fila por época: tiempo, espera en la barrera, bytes de gradientes
y de pesos por paso, pérdida y exactitud (D-32).
