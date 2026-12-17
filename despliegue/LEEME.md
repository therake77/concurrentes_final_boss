# Despliegue

Scripts de arranque y de prueba de red de las PCs del sistema. Portados de Dog Messenger (`pc4-cocurrentes/despliegue/`)
y adaptados: sin chat, cifrado, grupos ni lenguajes por nodo, y con los procesos de este proyecto. En Windows se corren
con Git Bash, desde cualquier carpeta del repo; los `.java` solo necesitan el JDK (`java archivo.java`, sin compilar).

Los puertos son los del borrador de `docs/arquitectura.md` §10 y las tramas son las de `docs/interfaces.md` §1. La
tabla de IPs, el router y las reservas DHCP **siguen pendientes** (`docs/pendientes.md`, "Operación y entrega"): los
archivos de `config/lan/` y `config/wifi/` traen marcadores `192.168.X.PCn` y los scripts se niegan a arrancar con ellos.

## Archivos

| Archivo | Para qué |
| --- | --- |
| `arrancar.sh` | arranca un proceso de esta PC: `mainserver`, `pasarela`, `aicontroller`, `aiworker` o `camara` |
| `corrida.sh` | imprime un nombre de corrida nuevo, `c<AAAAMMDD-HHMM>`; se genera en una PC y se escribe igual en las demás |
| `mi-ip.sh` | muestra las IPs de esta máquina, para escribir `config/<red>/cluster.properties` |
| `abrir-puertos.ps1` | regla de entrada del firewall de Windows (TCP 7001–7208, 7601–7603, 7900, 8080–8081); una vez por laptop, como administrador |
| `PruebaRed.java` | `java despliegue/PruebaRed.java escuchar\|probar [--config f] [--id n]`: PING/PONG a los puertos de las demás PCs |
| `HumoUnaPc.java` | `java despliegue/HumoUnaPc.java <vr\|tendermint\|narwhal\|hotstuff>`: 4 MainServer en 127.0.0.1, entradas, caída del líder, reinicio y comparación del `hashHistorial` |
| `Admin.java` | `java despliegue/Admin.java [--config f] estado\|catalogo\|camara-agregar <n> <nombre> <url>\|camara-quitar <n>\|modelo <detector\|embeddings> <sha\|archivo>`: cliente de administración por línea de comandos (lo mismo que el panel del cliente web) |
| `lib.sh` | funciones comunes y la tabla de ejecutables de cada proceso (la usa `arrancar.sh`) |

## Compilar antes de arrancar

| Proceso | Compilar | Resultado |
| --- | --- | --- |
| `mainserver`, `pasarela` | `cd mainserver-java && ./build.sh` | `mainserver-java/build/classes` |
| `aicontroller` | `cd aicontroller-go && ./compilar.sh` (Windows: `compilar.bat`) | `aicontroller-go/build/aicontroller[.exe]` |
| `aiworker` | `cd aiworker-cpp && ./compilar.sh` (Windows: `compilar.bat`) | `aiworker-cpp/build/aiworker[.exe]` |
| `camara` | `cd camara-web-cpp && ./compilar.sh` (Windows: `compilar.bat`) | `camara-web-cpp/build/camara-web[.exe]` |

## Arrancar

Orden del enunciado: MainServer → AIController → AIWorker → cámaras → clientes.

```
despliegue/arrancar.sh mainserver vr c20261215-1030            # en cada PC; mismo nombre de corrida en todas
despliegue/arrancar.sh aicontroller A                          # en la PC de A
despliegue/arrancar.sh aicontroller B                          # en la PC de B (se conecta al par de A)
despliegue/arrancar.sh aiworker                                # en cada PC con worker
despliegue/arrancar.sh camara                                  # en la laptop con cámara web
despliegue/arrancar.sh pasarela --puerto 8080                  # en la PC de la pasarela web
```

- `--config f` elige el archivo de configuración (por omisión `config/lan/cluster.properties`; también `config/wifi/` y
  `config/una-pc.properties`).
- `mainserver` deduce su id: es el `node.<id>` cuya IP es de esta máquina; si no hay uno solo, usar `--id n`. Los datos
  van a `data/<corrida>/` y la salida de error también a `data/<corrida>/nodo-<id>.log`. Relanzar un nodo caído es repetir
  el mismo comando: reabre su WAL. Con `-- --sin-ventana` el monitor del log se imprime en la terminal (D-36).
- `aicontroller B` toma el par del primer `ai.controller.<n>` del archivo (A) con el puerto +2 (7603); se cambia con
  `--par host:puerto`. El almacén va en `data/aicontroller-<id>` (`--datos` lo cambia).
- `aiworker` se conecta a cada `ai.controller.<n>` del archivo con el puerto +1 (7602) o a los `--controlador host:puerto`
  que se den. `--id nombre` fija su nombre (por omisión `<PC>-w1`).
- Lo que sigue a `--` se pasa tal cual al programa: `-- --hilos 4 --credito 2` para un worker.
- Ctrl+C detiene el proceso. Para ejecutar todo desde una consola central, ver `consola/` (herramienta aparte).

## Prueba de red

1. Una persona escribe las IPs reales en `config/lan/cluster.properties` (o `wifi`), lo sube y los demás hacen `git pull`.
   `mi-ip.sh` muestra las de cada máquina.
2. En Windows, una vez por laptop, `abrir-puertos.ps1` en PowerShell como administrador:
   `powershell -ExecutionPolicy Bypass -File despliegue\abrir-puertos.ps1`. En Linux, con `ufw`:
   `sudo ufw allow 7001:7208/tcp && sudo ufw allow 7601:7603/tcp`; con `firewalld`, `sudo firewall-cmd --add-port=7001-7208/tcp`
   y `--add-port=7601-7603/tcp`.
3. En cada PC: `java despliegue/PruebaRed.java escuchar --config config/lan/cluster.properties` (abre los puertos del
   MainServer de la PC y, si corre un AIController según `ai.controller.<n>`, los suyos).
4. En cada PC, en otra terminal: `java despliegue/PruebaRed.java probar --config config/lan/cluster.properties`. Debe salir
   todo en `OK`. Se repite con `config/wifi/` en modo WiFi.
5. Después, con los procesos reales en vez de `escuchar` (para comprobar también el firewall de cada programa).

## Prueba de humo en una PC

```
(cd mainserver-java && ./build.sh)
java despliegue/HumoUnaPc.java vr
```

Arranca los 4 MainServer con puertos libres, comprueba que estén activos, confirma entradas `MANUAL_ENTRY` por `SUBMIT`,
mata al líder, sigue confirmando, relanza al nodo caído y comprueba que los 4 coincidan en `confirmado` y `hashHistorial`.
No levanta el subsistema de IA ni las cámaras. Sale con 0 si pasó.

## Pendiente

- Tabla de IPs, router y reservas DHCP (`config/lan`, `config/wifi` con marcadores).
- Puertos: son borrador (`arquitectura.md` §10).
- Resultado de la prueba de red en las laptops reales (qué red funcionó y qué hubo que abrir en el firewall de cada sistema).
