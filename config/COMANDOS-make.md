# Comandos por integrante con el Makefile (prueba con 4 PCs)

Lo mismo que `config/COMANDOS.md`, pero con los objetivos del `Makefile` de la raíz. Todo desde la raíz del repo,
después de `git pull`. El Makefile reconoce la PC por su IP (`node.<id>` de `config/cluster.properties`) y sabe qué
corre cada una; `make` sin argumentos muestra la PC detectada y los objetivos. Estalin: Git Bash con `make`
(sin probar en Windows; si falla, usar `config/COMANDOS.md`).

Dos formas de correr cada proceso:

- **Primer plano** (`make mainserver`, `make aiworker`, ...): uno por terminal, Ctrl+C lo detiene. Es lo que se usa abajo.
- **Segundo plano** (`make arriba-<rol>` o `make arriba` para todos los de la PC): pid y log en `data/run/`;
  `make estado`, `make log-<rol>`, `make parar-<rol>` y `make parar`.

Mismas fases que `COMANDOS.md`; nadie empieza una fase hasta que los cuatro terminaron la anterior.

| Fase | Qué |
| --- | --- |
| A | compilar y abrir el firewall |
| B | prueba de red (los cuatro a la vez) |
| C | MainServer (los cuatro, en menos de un minuto) |
| D | AIController A (Aaron), luego B (Amir) |
| E | AIWorker (Aaron, Amir, Estalin) y cámara y pasarela (Jarem) |
| F | modelos, cámara y altas (Jarem) |

Variables útiles: `ALG=vr|tendermint|narwhal|hotstuff` (por omisión `vr`), `CORRIDA=demo1` (por omisión), `SIN_VENTANA=1`.

---

## Jarem (PC1, 192.168.1.187, Fedora)

**A.** `make compilar firewall APLICAR=1`

**B.** Terminal 1: `make red-escuchar`; terminal 2: `make red-probar` (todo OK); luego Ctrl+C en la terminal 1.

**C.** `make mainserver`

**E.** (cuando Aaron y Amir tengan sus controllers) terminal nueva: `make camara`; otra: `make pasarela`

**F.** (cuando los workers corran)

1. `make estado-cluster` (las 4 activas y con el mismo hash)
2. `make modelos` (detector y embeddings)
3. `make camara-propia CAM=1 NOMBRE="Laptop Jarem"`
4. Por cada integrante, frente a la cámara: `make alta PERSONA=Jarem CAMARA=http://192.168.1.187:8081`
   (luego `PERSONA=Aaron`, `PERSONA=Amir`, `PERSONA=Estalin`, misma URL)
5. `make catalogo`
6. Ver: ventana del MainServer 1, pestaña Video; y `http://192.168.1.187:8080/` en el navegador.

Todo de una vez en segundo plano (en vez de C y E): `make arriba` (MainServer, cámara y pasarela).

---

## Aaron (PC2, 192.168.1.210, Fedora)

**A.** `make compilar firewall APLICAR=1`

**B.** Terminal 1: `make red-escuchar`; terminal 2: `make red-probar`; luego Ctrl+C en la terminal 1.

**C.** `make mainserver`

**D.** (primero que Amir) terminal nueva: `make aicontroller` (es el A; importa antes los modelos)

**E.** (cuando Amir tenga el B) terminal nueva: `make aiworker`

Todo de una vez en segundo plano (C, D y E): `make arriba`.

---

## Amir (PC3, 192.168.1.162, CachyOS)

**A.** `make compilar firewall APLICAR=1`

**B.** Terminal 1: `make red-escuchar`; terminal 2: `make red-probar`; luego Ctrl+C en la terminal 1.

**C.** `make mainserver`

**D.** (cuando el A de Aaron corra) terminal nueva: `make aicontroller` (es el B)

**E.** terminal nueva: `make aiworker`

Todo de una vez, con su cámara web y desde cero (compilar, firewall, arriba, estado): `make amire-deploy`.

---

## Estalin (PC4, 192.168.1.151, Windows, Git Bash)

**A.** `make compilar`; firewall en PowerShell **como administrador**:
`powershell -ExecutionPolicy Bypass -File despliegue\abrir-puertos.ps1`

**B.** Terminal 1: `make red-escuchar`; terminal 2: `make red-probar`; luego Ctrl+C en la terminal 1.

**C.** `make mainserver`

**E.** (cuando Aaron y Amir tengan sus controllers) terminal nueva: `make aiworker`

---

## Durante la demostración

- **Matar al líder:** quien tenga el MainServer líder cierra su ventana o pulsa Ctrl+C (en segundo plano:
  `make parar-mainserver`). Para volver: `make mainserver` (o `make arriba-mainserver`).
- **Cambiar de algoritmo:** los cuatro detienen el MainServer y repiten la fase C con otro algoritmo y otra corrida,
  la misma en las cuatro PCs; `make corrida` imprime un nombre nuevo. Ejemplo:
  `make mainserver ALG=tendermint CORRIDA=demo-tm`. Después, Jarem repite la fase F; altas con fotos ya tomadas:
  `make alta PERSONA=Jarem FOTOS="alta-Jarem/*.jpg"`.
- **Detener todo:** Ctrl+C en cada terminal, en orden inverso; lo que se arrancó con `make arriba`: `make parar`.
