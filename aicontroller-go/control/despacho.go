package control

import (
	"log"
	"sort"
	"sync"
	"time"

	"aicontroller/almacen"
	"aicontroller/cable"
)

// Roles de un worker (interfaces.md §4). El 3, detector centralizado, no tiene mensajes de tarea en el contrato v1.
const (
	rolEmbeddings = 1
	rolGradientes = 2
)

const intentosEmbed = 3

// worker es un AIWorker registrado. Sus campos los protege despacho.mu.
type worker struct {
	id       string
	con      *conexion
	nucleos  int
	hilos    int
	credito  int
	rol      uint8
	carga    float32
	cargados map[cable.Sha]bool
	cargando map[cable.Sha]time.Time // W_LOAD enviado; si falla, hora hasta la que no se vuelve a pedir
	enVuelo  map[uint64]*tarea
	grad     []*tarea // gradientes que esperan un crédito de este worker
	vivo     bool
}

// tarea enviada o por enviar a un worker: parte de un EMBED, o un sublote de gradientes.
type tarea struct {
	id       uint64
	desde    time.Time // llegada del EMBED
	enviada  time.Time
	intentos int

	pet      *peticion
	ini      int // posición del primer recorte dentro de la petición
	recortes [][]byte

	tramas [][]byte // gradientes: pesos, si le hacen falta, y la tarea
}

// peticion es un EMBED de un MainServer, repartido en una o más tareas.
type peticion struct {
	con    *conexion
	reqId  uint64
	sha    cable.Sha
	vec    [][]float32
	faltan int
	hecha  bool
}

// eventoGrad avisa al entrenador de lo que pasa con sus tareas.
type eventoGrad struct {
	taskId uint64
	w      *worker
	// Resultado: una parte del gradiente.
	carga []byte
	// O una falla: ERROR del worker (codigo) o worker caído (caido).
	codigo uint16
	msg    string
	caido  bool
}

// buzon es una cola sin tope de eventos hacia el entrenador: el despacho pone con su candado tomado, así que poner no
// puede esperar. Candado: mu; hay avisa que llegó algo.
type buzon struct {
	mu  sync.Mutex
	ev  []eventoGrad
	hay chan struct{}
}

func nuevoBuzon() *buzon { return &buzon{hay: make(chan struct{}, 1)} }

func (b *buzon) poner(e eventoGrad) {
	b.mu.Lock()
	b.ev = append(b.ev, e)
	b.mu.Unlock()
	select {
	case b.hay <- struct{}{}:
	default:
	}
}

func (b *buzon) sacar() []eventoGrad {
	b.mu.Lock()
	defer b.mu.Unlock()
	e := b.ev
	b.ev = nil
	return e
}

// despacho reparte el trabajo entre los workers con un crédito por worker (D-8): recibe, encola y se libera; la
// respuesta vuelve por el taskId.
//
// Goroutines: no crea ninguna propia salvo revisar (lanzada por Servidor); lo llaman las de las conexiones y la del
// entrenador. Candado: mu protege workers, colas y peticiones. Con mu tomado solo se encolan tramas, nunca se espera
// a la red ni al disco (salvo un stat cuando un modelo no está cargado).
type despacho struct {
	cfg Config
	alm *almacen.Almacen

	mu       sync.Mutex
	workers  map[string]*worker
	cola     []*tarea
	enCola   int // recortes en cola
	taskId   uint64
	usados   map[cable.Sha]time.Time // último EMBED (o carga) de cada modelo
	oyente   *buzon                  // del entrenamiento en curso; nil si no hay
	atendido uint64                  // recortes respondidos, para el registro
}

func nuevoDespacho(cfg Config, alm *almacen.Almacen) *despacho {
	return &despacho{cfg: cfg, alm: alm, workers: map[string]*worker{}, usados: map[cable.Sha]time.Time{}}
}

func (d *despacho) siguiente() uint64 { d.taskId++; return d.taskId }

// ordenados por id, para que las decisiones no dependan del orden del mapa.
func (d *despacho) ordenados() []*worker {
	r := make([]*worker, 0, len(d.workers))
	for _, w := range d.workers {
		r = append(r, w)
	}
	sort.Slice(r, func(i, j int) bool { return r[i].id < r[j].id })
	return r
}

// ---------- workers ----------

// alta de un worker que acaba de registrarse. Si ya había uno con el mismo id, es que reconectó: se cierra el viejo.
func (d *despacho) alta(w *worker) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if viejo := d.workers[w.id]; viejo != nil {
		log.Printf("workers: %s se registra otra vez; se cierra la conexión anterior (¿dos workers con el mismo --id?)", w.id)
		viejo.con.cerrar()
		d.baja_(viejo)
	}
	w.vivo, w.rol = true, rolEmbeddings
	d.workers[w.id] = w
	w.con.enviar(cable.WWelcome, new(cable.Escritor).Str(d.cfg.Id).U8(w.rol).U16(0))
	for s := range w.cargados {
		if _, ok := d.usados[s]; !ok {
			d.usados[s] = time.Now()
		}
	}
	for s := range d.usados {
		d.cargar(w, s)
	}
	log.Printf("workers: %s registrado (%d núcleos, %d hilos, crédito %d); hay %d", w.id, w.nucleos, w.hilos, w.credito, len(d.workers))
	d.repartir()
}

func (d *despacho) baja(w *worker) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if w.vivo {
		d.baja_(w)
		log.Printf("workers: se fue %s; quedan %d", w.id, len(d.workers))
		d.repartir()
	}
}

// baja_ con mu tomado: lo que tenía en vuelo se reintenta en otro.
func (d *despacho) baja_(w *worker) {
	w.vivo = false
	delete(d.workers, w.id)
	ids := make([]uint64, 0, len(w.enVuelo))
	for id := range w.enVuelo {
		ids = append(ids, id)
	}
	sort.Slice(ids, func(i, j int) bool { return ids[i] > ids[j] })
	for _, id := range ids {
		if t := w.enVuelo[id]; t.pet != nil {
			d.reintentar(t, "el worker cayó")
		}
	}
	w.enVuelo, w.grad = nil, nil
	if d.oyente != nil {
		d.oyente.poner(eventoGrad{w: w, caido: true})
	}
}

// cargar ordena W_LOAD si el worker no lo tiene ni lo está cargando.
func (d *despacho) cargar(w *worker, s cable.Sha) {
	if w.cargados[s] || time.Now().Before(w.cargando[s]) || !d.alm.Tiene(almacen.Modelo, s) {
		return
	}
	w.cargando[s] = time.Now().Add(30 * time.Second)
	w.con.enviar(cable.WLoad, new(cable.Escritor).Sha(s))
}

// CargarEnTodos ordena cargar un modelo junto a los que ya tienen (D-11, paso 3).
func (d *despacho) CargarEnTodos(s cable.Sha) {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.usados[s] = time.Now()
	for _, w := range d.ordenados() {
		d.cargar(w, s)
	}
}

func (d *despacho) cargado(w *worker, s cable.Sha, ok bool) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if ok {
		delete(w.cargando, s)
		w.cargados[s] = true
		d.repartir()
	} else {
		w.cargando[s] = time.Now().Add(5 * time.Second)
		log.Printf("workers: %s no pudo cargar el modelo %s", w.id, s.Corto())
	}
}

func (d *despacho) latido(w *worker, carga float32) {
	d.mu.Lock()
	w.carga = carga
	d.mu.Unlock()
}

// Cantidades de workers por rol, para AI_WELCOME.
func (d *despacho) contar() (embed, grad int) {
	d.mu.Lock()
	defer d.mu.Unlock()
	for _, w := range d.workers {
		if w.rol == rolGradientes {
			grad++
		} else {
			embed++
		}
	}
	return
}

// estado arma la lista de workers de AI_STATUS.
func (d *despacho) estado(e *cable.Escritor) {
	d.mu.Lock()
	defer d.mu.Unlock()
	e.U16(uint16(len(d.workers)))
	for _, w := range d.ordenados() {
		e.Str(w.id).U8(w.rol).U16(uint16(len(w.enVuelo))).F32(w.carga)
	}
}

// ---------- EMBED ----------

func (d *despacho) embed(con *conexion, reqId uint64, sha cable.Sha, recortes [][]byte) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if len(d.workers) == 0 {
		con.errorA(cable.CodInterno, reqId, "no hay workers conectados")
		return
	}
	hay := false
	for _, w := range d.workers {
		hay = hay || w.cargados[sha]
	}
	if !hay {
		if !d.alm.Tiene(almacen.Modelo, sha) {
			con.errorA(cable.CodNoEncontrado, reqId, "el modelo "+sha.Corto()+" no está en este controller")
			return
		}
		d.usados[sha] = time.Now()
		for _, w := range d.ordenados() {
			d.cargar(w, sha)
		}
		con.enviar(cable.VersionNotLoaded, new(cable.Escritor).U64(reqId).Sha(sha))
		return
	}
	d.usados[sha] = time.Now()
	if d.enCola+len(recortes) > d.cfg.ColaRecortes {
		con.enviar(cable.Busy, new(cable.Escritor).U64(reqId))
		return
	}
	p := &peticion{con: con, reqId: reqId, sha: sha, vec: make([][]float32, len(recortes)), faltan: len(recortes)}
	for ini := 0; ini < len(recortes); ini += d.cfg.LoteEmbed {
		fin := min(ini+d.cfg.LoteEmbed, len(recortes))
		d.cola = append(d.cola, &tarea{id: d.siguiente(), desde: time.Now(), pet: p, ini: ini, recortes: recortes[ini:fin]})
	}
	d.enCola += len(recortes)
	d.repartir()
}

// repartir entrega todo lo que los créditos permitan. Los gradientes de un worker van primero en su crédito; los EMBED
// van al worker libre menos cargado y prefieren a los que no están entrenando.
func (d *despacho) repartir() {
	for _, w := range d.workers {
		for len(w.grad) > 0 && len(w.enVuelo) < w.credito {
			t := w.grad[0]
			w.grad = w.grad[1:]
			t.enviada = time.Now()
			w.enVuelo[t.id] = t
			for _, x := range t.tramas {
				w.con.enviarTrama(x)
			}
			t.tramas = nil
		}
	}
	quedan := d.cola[:0]
	for _, t := range d.cola {
		if t.pet.hecha {
			d.enCola -= len(t.recortes)
			continue
		}
		w := d.elegir(t.pet.sha)
		if w == nil {
			quedan = append(quedan, t)
			continue
		}
		d.enCola -= len(t.recortes)
		t.enviada = time.Now()
		w.enVuelo[t.id] = t
		e := new(cable.Escritor).U64(t.id).Sha(t.pet.sha).U16(uint16(len(t.recortes)))
		for _, r := range t.recortes {
			e.Bytes(r)
		}
		w.con.enviar(cable.WTaskEmbed, e)
	}
	for i := len(quedan); i < len(d.cola); i++ {
		d.cola[i] = nil
	}
	d.cola = quedan
}

func (d *despacho) elegir(sha cable.Sha) *worker {
	var mejor *worker
	hayDedicado := false
	for _, w := range d.workers {
		hayDedicado = hayDedicado || w.rol == rolEmbeddings && w.cargados[sha]
	}
	for _, w := range d.ordenados() {
		ocupado := len(w.enVuelo) + len(w.grad)
		if !w.cargados[sha] || ocupado >= w.credito || hayDedicado && w.rol != rolEmbeddings {
			continue
		}
		// Menos tareas en vuelo; a igualdad, más hilos.
		if mejor == nil || ocupado < len(mejor.enVuelo)+len(mejor.grad) ||
			ocupado == len(mejor.enVuelo)+len(mejor.grad) && w.hilos > mejor.hilos {
			mejor = w
		}
	}
	return mejor
}

// reintentar devuelve la tarea al principio de la cola, o termina la petición con ERROR.
func (d *despacho) reintentar(t *tarea, motivo string) {
	if t.pet.hecha {
		return
	}
	if t.intentos++; t.intentos >= intentosEmbed {
		t.pet.hecha = true
		t.pet.con.errorA(cable.CodInterno, t.pet.reqId, "no se pudo calcular: "+motivo)
		return
	}
	// taskId nuevo: si el worker anterior respondiera tarde, su resultado se descarta.
	t.id = d.siguiente()
	d.cola = append([]*tarea{t}, d.cola...)
	d.enCola += len(t.recortes)
}

func (d *despacho) resultadoEmbed(w *worker, l *cable.Lector) error {
	id := l.U64()
	l.U32() // computeMs
	n := int(l.U16())
	var vec [][]float32
	for i := 0; i < n && l.Err == nil; i++ {
		vec = append(vec, l.Vec())
	}
	if err := l.Fin(); err != nil {
		return err
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	t := w.enVuelo[id]
	if t == nil || t.pet == nil {
		return nil // repetido o de una tarea abandonada
	}
	delete(w.enVuelo, id)
	if n != len(t.recortes) {
		d.reintentar(t, "respuesta incompleta")
	} else if p := t.pet; !p.hecha {
		copy(p.vec[t.ini:], vec)
		if p.faltan -= n; p.faltan == 0 {
			p.hecha = true
			d.atendido += uint64(len(p.vec))
			e := new(cable.Escritor).U64(p.reqId).Sha(p.sha).U16(uint16(len(p.vec)))
			for _, v := range p.vec {
				e.Vec(v)
			}
			p.con.enviar(cable.EmbedResult, e)
		}
	}
	d.repartir()
	return nil
}

// errorWorker atiende un ERROR con el taskId de una tarea.
func (d *despacho) errorWorker(w *worker, codigo uint16, id uint64, msg string) {
	d.mu.Lock()
	defer d.mu.Unlock()
	t := w.enVuelo[id]
	if t == nil {
		return
	}
	delete(w.enVuelo, id)
	log.Printf("workers: %s respondió ERROR %d: %s", w.id, codigo, msg)
	if t.pet == nil {
		if d.oyente != nil {
			d.oyente.poner(eventoGrad{taskId: id, w: w, codigo: codigo, msg: msg})
		}
	} else {
		if codigo == cable.CodNoEncontrado { // ya no tiene el modelo
			delete(w.cargados, t.pet.sha)
			d.cargar(w, t.pet.sha)
		}
		d.reintentar(t, msg)
	}
	d.repartir()
}

// revisar corre cada 100 ms: descarta lo que el MainServer ya no espera y los créditos perdidos.
func (d *despacho) revisar(ahora time.Time) {
	d.mu.Lock()
	defer d.mu.Unlock()
	quedan := d.cola[:0]
	for _, t := range d.cola {
		if t.pet.hecha || ahora.Sub(t.desde) > d.cfg.PlazoEmbed {
			t.pet.hecha = true
			d.enCola -= len(t.recortes)
		} else {
			quedan = append(quedan, t)
		}
	}
	d.cola = quedan
	for _, w := range d.workers {
		for id, t := range w.enVuelo {
			if t.pet != nil && ahora.Sub(t.enviada) > d.cfg.PlazoTarea {
				log.Printf("workers: %s no respondió la tarea %d en %v", w.id, id, d.cfg.PlazoTarea)
				delete(w.enVuelo, id)
				t.pet.hecha = true
			}
		}
	}
	d.repartir()
}

// descargar corre cada tanto: suelta los modelos que nadie pidió en PlazoDescarga, si hay otro más reciente (D-11).
func (d *despacho) descargar(ahora time.Time) {
	d.mu.Lock()
	defer d.mu.Unlock()
	var ultimo time.Time
	for _, t := range d.usados {
		if t.After(ultimo) {
			ultimo = t
		}
	}
	for s, t := range d.usados {
		if ahora.Sub(t) < d.cfg.PlazoDescarga || !t.Before(ultimo) {
			continue
		}
		log.Printf("modelos: nadie pide %s hace %v; se descarga de los workers", s.Corto(), d.cfg.PlazoDescarga)
		delete(d.usados, s)
		for _, w := range d.workers {
			if w.cargados[s] {
				delete(w.cargados, s)
				w.con.enviar(cable.WUnload, new(cable.Escritor).Sha(s))
			}
		}
	}
}
