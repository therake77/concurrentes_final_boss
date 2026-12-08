# Exactitud contra n

Mide cómo cambia el reconocimiento al crecer la galería (D-10). Solo JDK 17+.

```
./compilar.sh pruebas          # Windows: compilar.bat pruebas
```

## Con el sistema real

Hace falta un CUBS v1 de embeddings con personas que la red no vio (D-33: 200 identidades, 10 fotos), al
menos un `AIController` con workers y el SHA-256 del modelo.

```
java -cp build exactitudn.Principal \
  --entrada evaluacion.cubs --modelo-archivo embeddings.cubw \
  --controller 192.168.50.12:7601 --controller 192.168.50.14:7601
```

Los vectores quedan en `data/exactitud-n/*.vec`; para repetir la evaluación sin controllers:

```
java -cp build exactitudn.Principal --cache data/exactitud-n/vectores-….vec --umbral 0.35 --k 3
```

`--ayuda` lista todas las opciones y **define cada métrica** (para el informe). Salidas en `--salida`:
`metricas_por_n.csv` (con el tau elegido), `barrido_tau.csv`, `repeticiones.csv`, `calibracion.csv` y
`resumen.txt`.

Si los lotes vencen el plazo de 1 s: bajar `--lote` o subir `--plazo-ms`.

## Probar sin el sistema (datos sintéticos)

No son caras ni hay red neuronal: sirve para probar la herramienta, **sus números no van al informe**.

```
java -cp build exactitudn.GeneradorSintetico --salida data/sintetico.cubs --ruido 2
java -cp build exactitudn.SimuladorAI --puerto 7601 --id A --carga-ms 700     # en otra terminal
java -cp build exactitudn.Principal --entrada data/sintetico.cubs \
  --modelo ea7edf4550c7a22d9e2b0835aa7d51b36b328c043aee649fcd01b6720d0e0ca5 --controller 127.0.0.1:7601
```

## Cómo leer los resultados

- El tau calibrado con pares compara **una foto contra una foto**. En la galería se compara una foto contra
  n prototipos, así que con el mismo tau la falsa aceptación sube con n. La tabla "tau con la mayor exactitud
  balanceada para cada n" y `barrido_tau.csv` muestran cuánto habría que moverlo.
- Esos tau se eligen con los mismos datos con que se miden: son algo optimistas. Para una cifra limpia, fijar
  tau con otro conjunto y pasarlo con `--umbral`.
- Criterios de calibración: `--criterio exactitud` (por defecto), `eer` o `far1`.
