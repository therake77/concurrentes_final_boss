# Glosario

Usa estos términos (y los identificadores en `código`) en el código, los mensajes, los logs y los documentos.

| Término | Significado |
| --- | --- |
| Sistema | Todo lo que no es cliente ni cámara: `ConsensusSubsystem` + `AISubsystem` |
| `ConsensusSubsystem` | Conjunto de instancias de `MainServer`; dueño del registro, el almacén y las cámaras |
| `MainServer` | Instancia del subsistema de consenso: nodo de consenso + módulo de cámaras + detector + almacén + puerto de clientes. Un proceso Java por instancia. Es el "nodo" y el "worker n" del enunciado |
| Instancia | Un `MainServer` identificado por `idInstancia` (1..N) |
| N | Número máximo de instancias, fijo por configuración; base de la asignación de cámaras |
| Nodo de consenso | La parte de `MainServer` que ejecuta el algoritmo de consenso, el WAL y la máquina de estados |
| Motor de consenso | Implementación de `ConsensusEngine`: VR, Tendermint, Narwhal, HotStuff |
| Log / registro | Secuencia ordenada de entradas confirmadas por consenso |
| Entrada | Elemento del log (`DETECTION`, `PERSON_ADD`, …) |
| Máquina de estados | Código determinista que aplica las entradas en orden y produce el estado |
| Almacén | Almacenamiento de blobs por SHA-256 replicado en quórum (3 de 4), sin orden ni consenso |
| Módulo de cámaras | Parte de `MainServer` que lee las cámaras asignadas y propone detecciones |
| Detector | CNN cara/no cara; biblioteca Rust cargada en `MainServer` |
| Recorte | Imagen 64×64 en gris de una cara, normalizada por el detector |
| `AISubsystem` | `AIController` + `AIWorker`; calcula embeddings y entrena; no conoce personas ni cámaras |
| `AIController` | Plano de control del subsistema de IA (Go): despacho asíncrono, modelos, entrenamiento |
| `AIWorker` | Proceso C++ con la red completa; calcula embeddings o gradientes según su rol |
| Rol | Lo que hace un worker en un momento: embeddings, gradientes o detector centralizado |
| Crédito | Cantidad de tareas que un worker acepta en vuelo |
| Embedding | Vector de 128 `f32` de longitud 1 que representa una cara; salida de la capa densa previa a la softmax |
| Prototipo | Promedio normalizado de los embeddings de las fotos de alta de una persona |
| Galería | Conjunto de pares (persona, prototipo) contra el que se compara |
| Similitud | Coseno entre dos embeddings (producto punto, por estar normalizados) |
| Umbral | Similitud mínima para aceptar a una persona; por debajo, desconocido |
| Alta | Registrar a una persona nueva en la galería (sin reentrenar) |
| Versión de modelo | Número creciente que identifica unos pesos; el id del trabajo que los produjo |
| Detección | Un evento "persona p (o desconocido) en cámara c a la hora t" registrado en el log |
| Filtro temporal | Regla que evita registrar a la misma persona en cada frame |
| Corrida | Una ejecución del clúster con un algoritmo fijo, identificada por nombre |
| Consola / agente | Herramienta de despliegue (no es parte del sistema) |
| Entorno | `lan` o `wifi`; cada uno con su archivo de configuración |
