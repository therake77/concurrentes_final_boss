# Mediciones del subsistema de IA

Inferencia contra número de workers (D-20) y entrenamiento secuencial frente a distribuido (D-32). Antes hay que
compilar `aicontroller-go` y `aiworker-cpp`.

```
./compilar.sh pruebas                    # Windows: compilar.bat pruebas
```

## En una PC

Arranca el controller y los workers, y mide secuencial (1 hilo), paralelo (1 worker con todos los hilos) y datos
(2 y 4 workers que se reparten los mismos hilos):

```
build/bancoia local-inferencia --modelo emb.cubw
build/bancoia local-entrenar --dataset emb-entrenamiento.cubs --epocas 3 --lote 128
```

## En varias PCs (LAN o WiFi)

Con los controllers y los workers ya arrancados. Para 2 y 4 workers, conectar solo esos o usar `--workers-max`:

```
build/bancoia inferencia --red lan --controller 192.168.50.12:7601 --modelo <sha256> --modo datos-4
build/bancoia entrenar --red lan --controller 192.168.50.12:7601 --dataset <sha256> --workers-max 2 --modo datos-2
build/bancoia entrenar --red lan --controller 192.168.50.12:7601 --dataset <sha256> --secuencial --modo secuencial
```

No correrlo con `MainServer` conectados: reciben `MODEL_READY` y activan el modelo de la medición.

Modo tensor (barrera por capa, solo para comparar, D-8), con el programa `aiworker-cpp/build/tensor`:

```
tensor nodo --puerto 7650                                        # en cada PC
tensor medir --nodo 192.168.50.12:7650 --nodo 192.168.50.13:7650 --modelo emb.cubw --red lan --salida data/inferencia.csv
```

## Resultados

`data/inferencia.csv` y `data/entrenamiento.csv`, una fila por medición; la columna `red` evita mezclar redes (D-18). El
detalle de cada época (barrera, bytes por paso) queda en `metricas/` de los datos del controller.

- En "datos" la pérdida y la exactitud deben coincidir con las del secuencial: mismos pesos iniciales y mismos lotes. Las
  diferencias pequeñas son del orden de la suma en coma flotante.
- `tensor` atiende un recorte por vez, así que compara mejor su latencia (p50) que sus recortes por segundo.
- `bancoia sintetico` escribe identidades inventadas. **No son caras**: sirven para tiempos, no para exactitud.
