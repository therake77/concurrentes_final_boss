# Prueba de extremo a extremo con 4 PCs (17 dic)

Red 192.168.1.0/24 (router de casa). Todos los comandos se corren **desde la raíz del repo**; en Windows, en Git Bash.
Configuración: `config/cluster.properties` (la misma en las 4 PCs: `git pull`).

| PC | Quién | IP | SO | Corre |
| --- | --- | --- | --- | --- |
| PC1 | Jarem | 192.168.1.187 | Fedora | MainServer 1, pasarela web, cámara |
| PC2 | Aaron | 192.168.1.210 | Fedora | MainServer 2, AIController A, AIWorker |
| PC3 | Amir | 192.168.1.162 | CachyOS | MainServer 3, AIController B, AIWorker |
| PC4 | Estalin | 192.168.1.151 | Windows | MainServer 4, AIWorker |

`cluster.properties` es el **único** archivo de configuración: lo leen MainServer, la pasarela, `despliegue/` y la
consola de despliegue. Para usar acecom (192.168.1.116, Ubuntu, solo MainServer 4) como nodo 4, cambiar la línea
`node.4` por la comentada y descomentar `consola.workers` y `consola.camaras`.

Si una IP cambia, se corrige en `cluster.properties` en las 4 PCs y se vuelve a arrancar todo.

## 0. Antes (una vez)

**Compilar** (cada PC, lo que corre):

```
(cd mainserver-java && ./build.sh)            # las 4
(cd detector-rust && ./compilar.sh)           # las 4 (Windows: compilar.bat); necesita cargo
(cd aiworker-cpp && ./compilar.sh)            # PC2, PC3, PC4 (Windows: compilar.bat, g++ de MinGW-w64)
(cd aicontroller-go && ./compilar.sh)         # PC2, PC3; necesita go
(cd camara-web-cpp && ./compilar.sh)          # PC1 (y cualquier otra laptop con cámara)
```

**Firewall:**

- Fedora (PC1, PC2): `sudo firewall-cmd --add-port=7001-7208/tcp --add-port=7601-7603/tcp --add-port=8080-8081/tcp`
  (dura hasta reiniciar).
- CachyOS (PC3): si `sudo ufw status` dice activo, `sudo ufw allow 7001:7208/tcp && sudo ufw allow 7601:7603/tcp`.
- Windows (PC4): PowerShell como administrador, `powershell -ExecutionPolicy Bypass -File despliegue\abrir-puertos.ps1`.

**Prueba de red** (las 4 a la vez): en cada PC `java despliegue/PruebaRed.java escuchar --config config/cluster.properties`
y, en otra terminal de cada PC, `java despliegue/PruebaRed.java probar --config config/cluster.properties`.
Todas las líneas tienen que decir OK. Después cerrar los `escuchar`.

## 1. Arranque, en este orden

Corrida: **`demo1`**, la misma en las 4 (para empezar de cero, otra: `demo2`, …). Cada comando en su terminal.

```
# 1) MainServer: las 4 PCs (el id sale de la IP de cada una). Se abre la ventana del monitor.
bash despliegue/arrancar.sh mainserver vr demo1 --config config/cluster.properties

# 2) AIController A: PC2. La primera vez, importar los modelos en su almacén (B los pide solo):
aicontroller-go/build/aicontroller importar --datos data/aicontroller-A \
  aicontroller-go/modelos/0e020603229bcd636e39174f3ffb5255a1ef2e15716727502e70ea811fe05f37.cubw \
  mainserver-java/modelos/44c80e6af1f08ad9481707dda601fd891e7115a64dda5083e7a2366070799cca.cubw
bash despliegue/arrancar.sh aicontroller A --config config/cluster.properties

# 3) AIController B: PC3
bash despliegue/arrancar.sh aicontroller B --config config/cluster.properties

# 4) AIWorker: PC2, PC3, PC4 (se conecta a A y B)
bash despliegue/arrancar.sh aiworker --config config/cluster.properties

# 5) Cámara: PC1. Imprime «url: http://192.168.1.187:8081/video»
bash despliegue/arrancar.sh camara

# 6) Pasarela web: PC1. Se abre http://192.168.1.187:8080/ desde cualquier equipo de la red (también celulares)
bash despliegue/arrancar.sh pasarela --config config/cluster.properties
```

## 2. Activar modelos, registrar la cámara y dar de alta (desde cualquier PC)

Con el panel **Administración** del cliente web, o por línea de comandos:

```
A="java despliegue/Admin.java --config config/cluster.properties"
$A estado                                     # las 4 activas, mismo hash
$A modelo detector   44c80e6af1f08ad9481707dda601fd891e7115a64dda5083e7a2366070799cca
$A modelo embeddings 0e020603229bcd636e39174f3ffb5255a1ef2e15716727502e70ea811fe05f37
$A camara-agregar 1 "Laptop Jarem" http://192.168.1.187:8081/video

# Alta de cada integrante frente a la cámara 1: 8 fotos, una cada 2 s. Moverse entre foto y foto (girar la cabeza,
# acercarse, alejarse): con fotos casi iguales solo reconoce esa pose. Las fotos sin cara se descartan solas.
$A alta Jarem --camara http://192.168.1.187:8081
$A catalogo
```

La cámara 1 la atiende el MainServer 1 (dueño = cámara mod 4, D-12): su ventana, pestaña Video, muestra las cajas y
los nombres. El cliente web muestra los eventos.

## 3. Demostración

- **Matar al líder:** cerrar la ventana del MainServer líder (pregunta antes) o Ctrl+C en su terminal. Las otras tres
  eligen otro líder y, si era el dueño de una cámara, otra instancia la toma (`INSTANCE_DOWN`). Volver a correr el
  mismo comando del paso 1 en esa PC: reabre su WAL, se pone al día y recupera su cámara.
- **Matar un worker o un controller:** Ctrl+C; el reconocimiento sigue con los demás.
- `$A estado` en cualquier momento: todas con el mismo `hash`.

## 4. Cambiar de algoritmo de consenso

Hay cuatro: `vr`, `tendermint`, `narwhal` y `hotstuff`. Las 4 PCs usan el mismo, y cada algoritmo va en **su propia
corrida** (el WAL de una corrida es de un solo algoritmo):

1. Ctrl+C en los 4 MainServer (los controllers, workers, cámara y pasarela pueden seguir).
2. En las 4 PCs, el paso 1 con otro algoritmo y otra corrida, por ejemplo
   `./despliegue/arrancar.sh mainserver tendermint demo-tm --config config/cluster.properties`.
3. La corrida nueva empieza con el log vacío: repetir el paso 2 (modelos, cámara y altas). Las fotos de cada alta
   quedaron en `alta-<nombre>/`, así que no hace falta volver a tomarlas: `$A alta Jarem alta-Jarem/*.jpg`.

## 5. Detener

Ctrl+C en cada terminal, en orden inverso (pasarela, cámara, workers, controllers, MainServers).
