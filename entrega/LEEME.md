# entrega/: lo que se entrega y cómo se arma

El zip lleva **solo** `informe.pdf` y `presentacion.pdf` de esta carpeta (`AGENTS.md`: se excluyen `*.md`, `build/` y cualquier otro PDF).

| Archivo | Quién | Cómo se produce | Estado |
| --- | --- | --- | --- |
| `informe.md` (fuente del informe) | cada uno su parte; Aaron integra | `./compilar-informe.sh` (borrador con casillas amarillas); `./compilar-informe.sh final` escribe `informe.pdf` solo si no queda ninguna marca `[[RELLENAR …]]` | redactado con las mediciones del 17 dic; 8 marcas de datos que solo el equipo sabe (abajo) |
| `presentacion.pdf` | cada uno su parte | `cd ../presentacion && ./compilar.sh final`; se niega mientras quede una casilla `FILL` o la palabra "pending" (qué falta: `../presentacion/RELLENAR.md`) | 91 casillas por rellenar |
| APK | Amir y Aaron | `cd ../cliente-android && ./build.sh apk`; hay que dejarlo donde el zip lo conserve, porque `build/` se excluye | por decidir dónde |
| Video vertical de un minuto (D-27) | Jose | aparte | por hacer |

Necesitan `pandoc`, `typst` y la fuente Fira Sans (el mazo y el informe usan la misma). Las figuras del informe van en `figuras/`.

## Lo que falta para que `./compilar-informe.sh final` escriba `informe.pdf`

Las 8 marcas que quedan (`grep -n 'RELLENAR' informe.md`):

| Quién | Qué |
| --- | --- |
| Aaron | contrastar la lista de requisitos con el enunciado (el PDF no está en el repo) |
| Aaron | resultado de compilar y correr cada módulo en Windows |
| Aaron | router, reservas DHCP, cámaras del profesor y cómo se sincronizaron los relojes |
| Aaron | cómo se registró el consentimiento (D-21) y confirmar el borrado de secuencias y fotos |
| Jarem | recálculo independiente de `hashEstado` (o decir que no se hizo) |
| Jarem | títulos y lugares de publicación de las cinco referencias bibliográficas |
| Amir | de qué dispositivo salieron las altas de `demo1` (celular, emulador u otro); si fue un celular, corregir también el apartado «En un celular real» |
| todos | confirmar el reparto final y el nombre completo de Estalin |

## El día de la entrega

- Cada uno confirma su viñeta de «Limitaciones» y la tabla de código reutilizado de «Fuentes» con lo que corrió después del 17 dic.
- Añadir, si los hay, los problemas propios que no consten en los documentos («Problemas encontrados»).
- Capturas de pantalla (monitor de video, cliente Android, cliente web): opcionales, no hay ninguna en el informe.
- Mediciones que no se hicieron y el informe dice «sin medir»: c = 48, c = 24 con filtro, 4 AIWorker, modos secuencial, datos con 4 workers y tensor, entrenamiento en 2 y 4 PCs, corrida en LAN. Si se miden, actualizar la tabla.
- Reconstruir el APK y dejarlo donde el zip lo conserve (`build/` se excluye).
