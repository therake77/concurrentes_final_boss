# Comandos por integrante (prueba con 4 PCs)

Todo desde la raíz del repo, después de `git pull`. Estalin: todo en **Git Bash**, salvo el paso del firewall
(PowerShell como administrador). Cada comando que se queda corriendo va en **su propia terminal**.

Orden entre integrantes: las fases **A → F** son comunes. Nadie empieza una fase hasta que los cuatro terminaron la
anterior.

| Fase | Qué |
| --- | --- |
| A | compilar y abrir el firewall |
| B | prueba de red (los cuatro a la vez) |
| C | MainServer (los cuatro, en menos de un minuto) |
| D | AIController A (Aaron), luego B (Amir) |
| E | AIWorker (Aaron, Amir, Estalin) y cámara y pasarela (Jarem) |
| F | modelos, cámara y altas (Jarem) |

---

## Jarem (PC1, 192.168.1.187, Fedora)

**A. Compilar y firewall**

1. `(cd mainserver-java && ./build.sh)`
2. `(cd detector-rust && ./compilar.sh)`
3. `(cd camara-web-cpp && ./compilar.sh)`
4. `sudo firewall-cmd --add-port=7001-7208/tcp --add-port=7601-7603/tcp --add-port=8080-8081/tcp`

**B. Prueba de red**

5. Terminal 1: `java despliegue/PruebaRed.java escuchar --config config/demo/cluster.properties`
6. Terminal 2: `java despliegue/PruebaRed.java probar --config config/demo/cluster.properties` (todo OK)
7. Cerrar la terminal 1 (Ctrl+C) cuando los cuatro tengan todo OK.

**C. MainServer**

8. `./despliegue/arrancar.sh mainserver vr demo1 --config config/demo/cluster.properties`

**E. Cámara y pasarela** (cuando Aaron y Amir tengan sus controllers corriendo)

9. `./despliegue/arrancar.sh camara`
10. `./despliegue/arrancar.sh pasarela --config config/demo/cluster.properties`

**F. Modelos, cámara y altas** (cuando los tres workers estén corriendo)

11. `A="java despliegue/Admin.java --config config/demo/cluster.properties"`
12. `$A estado` (las 4 activas y con el mismo hash)
13. `$A modelo detector 44c80e6af1f08ad9481707dda601fd891e7115a64dda5083e7a2366070799cca`
14. `$A modelo embeddings 0e020603229bcd636e39174f3ffb5255a1ef2e15716727502e70ea811fe05f37`
15. `$A camara-agregar 1 "Laptop Jarem" http://192.168.1.187:8081/video`
16. Por cada integrante, frente a la cámara (8 fotos, una cada 2 s; moverse entre foto y foto):
    `$A alta Jarem --camara http://192.168.1.187:8081`
    (luego `$A alta Aaron ...`, `$A alta Amir ...` y `$A alta Estalin ...`, con la misma URL)
17. `$A catalogo`
18. Ver: ventana del MainServer 1, pestaña Video; y `http://192.168.1.187:8080/` en el navegador.

---

## Aaron (PC2, 192.168.1.210, Fedora)

**A. Compilar y firewall**

1. `(cd mainserver-java && ./build.sh)`
2. `(cd detector-rust && ./compilar.sh)`
3. `(cd aicontroller-go && ./compilar.sh)`
4. `(cd aiworker-cpp && ./compilar.sh)`
5. `sudo firewall-cmd --add-port=7001-7208/tcp --add-port=7601-7603/tcp --add-port=8080-8081/tcp`

**B. Prueba de red**

6. Terminal 1: `java despliegue/PruebaRed.java escuchar --config config/demo/cluster.properties`
7. Terminal 2: `java despliegue/PruebaRed.java probar --config config/demo/cluster.properties` (todo OK)
8. Cerrar la terminal 1 (Ctrl+C) cuando los cuatro tengan todo OK.

**C. MainServer**

9. `./despliegue/arrancar.sh mainserver vr demo1 --config config/demo/cluster.properties`

**D. AIController A** (primero que Amir)

10. Importar los modelos (una sola vez, en una sola línea):
    `aicontroller-go/build/aicontroller importar --datos data/aicontroller-A aicontroller-go/modelos/0e020603229bcd636e39174f3ffb5255a1ef2e15716727502e70ea811fe05f37.cubw mainserver-java/modelos/44c80e6af1f08ad9481707dda601fd891e7115a64dda5083e7a2366070799cca.cubw`
11. `./despliegue/arrancar.sh aicontroller A --config config/demo/cluster.properties`

**E. AIWorker** (cuando Amir tenga el controller B corriendo)

12. `./despliegue/arrancar.sh aiworker --config config/demo/cluster.properties`

---

## Amir (PC3, 192.168.1.162, CachyOS)

**A. Compilar y firewall**

1. `(cd mainserver-java && ./build.sh)`
2. `(cd detector-rust && ./compilar.sh)`
3. `(cd aicontroller-go && ./compilar.sh)`
4. `(cd aiworker-cpp && ./compilar.sh)`
5. `sudo ufw status`; si dice activo: `sudo ufw allow 7001:7208/tcp && sudo ufw allow 7601:7603/tcp`

**B. Prueba de red**

6. Terminal 1: `java despliegue/PruebaRed.java escuchar --config config/demo/cluster.properties`
7. Terminal 2: `java despliegue/PruebaRed.java probar --config config/demo/cluster.properties` (todo OK)
8. Cerrar la terminal 1 (Ctrl+C) cuando los cuatro tengan todo OK.

**C. MainServer**

9. `./despliegue/arrancar.sh mainserver vr demo1 --config config/demo/cluster.properties`

**D. AIController B** (cuando el A de Aaron esté corriendo)

10. `./despliegue/arrancar.sh aicontroller B --config config/demo/cluster.properties`

**E. AIWorker**

11. `./despliegue/arrancar.sh aiworker --config config/demo/cluster.properties`

---

## PC4: acecom (192.168.1.116, Ubuntu)

Reemplaza a la PC de Estalin (17 dic). Es lenta: corre solo el MainServer 4. Se maneja por SSH desde la PC1:
Java con `sudo apt-get install -y openjdk-21-jdk-headless`, el repo copiado con `git archive` y
`libdetector.so` copiada de la PC1 (misma glibc). Luego, `(cd mainserver-java && ./build.sh)` y la fase C.

## Estalin (PC con Windows, 192.168.1.151): ya no se usa en esta prueba

**A. Compilar y firewall**

1. `(cd mainserver-java && ./build.sh)`
2. `(cd detector-rust && ./compilar.sh)` (o `compilar.bat` desde cmd)
3. `(cd aiworker-cpp && ./compilar.sh)` (o `compilar.bat`; necesita `g++` de MinGW-w64)
4. PowerShell **como administrador**, en la raíz del repo:
   `powershell -ExecutionPolicy Bypass -File despliegue\abrir-puertos.ps1`

**B. Prueba de red**

5. Terminal 1: `java despliegue/PruebaRed.java escuchar --config config/demo/cluster.properties`
6. Terminal 2: `java despliegue/PruebaRed.java probar --config config/demo/cluster.properties` (todo OK)
7. Cerrar la terminal 1 (Ctrl+C) cuando los cuatro tengan todo OK.

**C. MainServer**

8. `./despliegue/arrancar.sh mainserver vr demo1 --config config/demo/cluster.properties`

**E. AIWorker** (cuando Aaron y Amir tengan sus controllers corriendo)

9. `./despliegue/arrancar.sh aiworker --config config/demo/cluster.properties`

---

## Durante la demostración

- **Matar al líder:** el integrante cuyo MainServer es líder (lo dice su ventana) cierra la ventana (confirmar) o
  pulsa Ctrl+C. Para volver: repetir su comando de la fase C, igual.
- **Cambiar de algoritmo:** los cuatro, Ctrl+C en el MainServer y repetir la fase C con otro algoritmo y otra
  corrida, la misma en las cuatro PCs. Ejemplos:
  `./despliegue/arrancar.sh mainserver tendermint demo-tm --config config/demo/cluster.properties`,
  `narwhal demo-nw` o `hotstuff demo-hs`.
  Después, Jarem repite la fase F; las altas con las fotos ya tomadas: `$A alta Jarem alta-Jarem/*.jpg`.
- **Detener todo:** Ctrl+C en cada terminal, en orden inverso: pasarela, cámara, workers, controllers, MainServers.
