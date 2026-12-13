package control

import (
	"errors"
	"log"
	"net"
	"sync"
	"time"

	"aicontroller/almacen"
	"aicontroller/cable"
	"aicontroller/cubs"
	"aicontroller/cubw"
)

// par es la relación con el otro controller (interfaces.md §8): intercambio de blobs que faltan y quién entrena. Sin
// consenso, porque los blobs son inmutables (D-9).
//
// Quién entrena: A. B sigue los C_JOB y adopta un trabajo si A calla Config.SilencioPar; desde entonces es de B, y A no
// lo retoma al volver. Si B calla después, A lo adopta igual (la regla, al revés).
//
// Goroutines: la que atiende la conexión (lee), una por cada C_WANT recibido (envía los blobs) y anunciar (C_HAVE y
// C_JOB periódicos). Candado: mu protege todos los campos; no se toma otro candado con él tomado, salvo el de la
// conexión. recepciones solo la usa la goroutine que lee.
type par struct {
	mu        sync.Mutex
	con       *conexion
	preferida bool            // con la abrió B (ver atenderPar)
	desde     time.Time       // conexión actual
	ultima    time.Time       // última trama recibida; al arrancar, la hora de arranque
	estados   map[clave]uint8 // último C_JOB de cada trabajo
	pedidos   map[cable.Sha]time.Time
}

type recepcion struct {
	r     *almacen.Recepcion
	clase almacen.Clase
	parte uint32
}

func nuevoPar() *par {
	return &par{ultima: time.Now(), estados: map[clave]uint8{}, pedidos: map[cable.Sha]time.Time{}}
}

// meToca dice si este controller debe entrenar (o seguir entrenando) el trabajo.
func (s *Servidor) meToca(t trabajo) bool {
	p := s.par
	p.mu.Lock()
	defer p.mu.Unlock()
	calla := time.Since(p.ultima) >= s.cfg.SilencioPar
	if calla {
		return true
	}
	if s.cfg.Id == "B" {
		// Con A presente, B solo sigue lo que ya había adoptado.
		return t.Estado == entrenando && t.Adoptado
	}
	if p.estados[t.clave()] == entrenando {
		return false // lo adoptó B
	}
	// Un trabajo a medias de antes de reiniciar: quizá B lo adoptó mientras tanto. Se espera a saberlo.
	if t.Retomado && p.con == nil {
		return false
	}
	return !t.Retomado || time.Since(p.desde) >= s.cfg.SilencioPar/8
}

// conectarPar mantiene la conexión saliente hacia Config.Par.
func (s *Servidor) conectarPar() {
	espera := 250 * time.Millisecond
	for {
		if s.conexionPar() == nil {
			c, err := net.DialTimeout("tcp", s.cfg.Par, 2*time.Second)
			if err == nil {
				espera = 250 * time.Millisecond
				s.conConexion(c, s.cfg.SilencioPar, func(k *conexion) { s.atenderPar(k, true) })
			}
		}
		select {
		case <-s.fin:
			return
		case <-time.After(espera):
		}
		espera = min(2*espera, 3*time.Second)
	}
}

// atenderPar lleva una conexión con el otro controller, abierta desde aquí (saliente) o desde allá. Si los dos tienen
// --par pueden cruzarse dos conexiones: los dos lados se quedan con la que abrió B.
func (s *Servidor) atenderPar(k *conexion, saliente bool) {
	p := s.par
	preferida := saliente == (s.cfg.Id == "B")
	k.enviar(cable.CHello, new(cable.Escritor).Str(s.cfg.Id))
	recepciones := map[cable.Sha]*recepcion{}
	nombre := ""
	for {
		tipo, carga, err := k.leer()
		if err != nil {
			break
		}
		l := cable.NuevoLector(carga)
		if nombre == "" {
			id := l.Str()
			if tipo != cable.CHello || l.Fin() != nil || id == s.cfg.Id {
				log.Printf("par: %s no es el otro controller (tipo 0x%02x, id %q): revisar --id y --par", k.c.RemoteAddr(), tipo, id)
				k.cerrar()
				return
			}
			nombre = id
			p.mu.Lock()
			vieja := p.con
			if vieja != nil && p.preferida && !preferida {
				p.mu.Unlock()
				return
			}
			p.preferida = preferida
			p.con, p.desde, p.ultima = k, time.Now(), time.Now()
			p.estados, p.pedidos = map[clave]uint8{}, map[cable.Sha]time.Time{}
			p.mu.Unlock()
			if vieja != nil {
				vieja.cerrar()
			}
			log.Printf("par: conectado con el controller %s", nombre)
			s.anunciarTrabajos(true)
			s.anunciarBlobs()
			continue
		}
		p.mu.Lock()
		p.ultima = time.Now()
		p.mu.Unlock()
		if err := s.tramaPar(k, recepciones, tipo, l); err != nil {
			log.Printf("par: trama 0x%02x de %s: %v", tipo, nombre, err)
		}
	}
	for _, r := range recepciones {
		r.r.Descartar()
	}
	p.mu.Lock()
	if p.con == k {
		p.con = nil
		log.Printf("par: se perdió la conexión con el controller %s", nombre)
	}
	p.mu.Unlock()
}

func (s *Servidor) tramaPar(k *conexion, recepciones map[cable.Sha]*recepcion, tipo uint8, l *cable.Lector) error {
	switch tipo {
	case cable.CHave, cable.CWant:
		n := int(l.U32())
		var shas []cable.Sha
		for i := 0; i < n && l.Err == nil; i++ {
			shas = append(shas, l.Sha())
		}
		if err := l.Fin(); err != nil {
			return err
		}
		if tipo == cable.CHave {
			s.pedir(k, shas)
		} else {
			s.lanzar(func() { s.enviarBlobs(k, shas) })
		}
	case cable.CBlobPart:
		sha, clase := l.Sha(), almacen.Clase(l.U8())
		parte, total, datos := l.U32(), l.U32(), l.Bytes()
		if err := l.Fin(); err != nil {
			return err
		}
		return s.recibirBlob(recepciones, sha, clase, parte, total, datos)
	case cable.CJob:
		jobId, estado, epoca, blob := l.U64(), l.U8(), int(l.U32()), l.Bytes()
		if err := l.Fin(); err != nil {
			return err
		}
		if len(blob) != 0 && len(blob) != 32 {
			return cable.ErrMalFormada
		}
		s.trabajoDelPar(k, jobId, estado, epoca, blob)
	}
	return nil
}

// pedir los blobs que faltan, sin repetir los que ya están en camino.
func (s *Servidor) pedir(k *conexion, shas []cable.Sha) {
	p := s.par
	var faltan []cable.Sha
	for _, x := range shas {
		if _, _, ok := s.alm.Buscar(x); ok {
			continue
		}
		p.mu.Lock()
		if time.Since(p.pedidos[x]) > 30*time.Second {
			p.pedidos[x] = time.Now()
			faltan = append(faltan, x)
		}
		p.mu.Unlock()
	}
	if len(faltan) > 0 {
		e := new(cable.Escritor).U32(uint32(len(faltan)))
		for _, x := range faltan {
			e.Sha(x)
		}
		k.enviar(cable.CWant, e)
	}
}

func (s *Servidor) enviarBlobs(k *conexion, shas []cable.Sha) {
	for _, x := range shas {
		f, clase, n, err := s.alm.AbrirBlob(x)
		if err != nil {
			continue // p. ej. un checkpoint que ya se reemplazó: viene otro C_JOB con el nuevo
		}
		err = k.enviarArchivo(f, n, cable.CBlobPart, func() *cable.Escritor {
			return new(cable.Escritor).Sha(x).U8(uint8(clase))
		})
		f.Close()
		if err != nil {
			if !errors.Is(err, net.ErrClosed) {
				log.Printf("par: no se pudo enviar %s: %v", x.Corto(), err)
			}
			return
		}
	}
}

func (s *Servidor) recibirBlob(rs map[cable.Sha]*recepcion, sha cable.Sha, clase almacen.Clase, parte, total uint32, datos []byte) error {
	p := s.par
	if parte == 0 {
		if v := rs[sha]; v != nil {
			v.r.Descartar()
		}
		r, err := s.alm.Recibir(clase)
		if err != nil {
			return err
		}
		rs[sha] = &recepcion{r: r, clase: clase}
	}
	r := rs[sha]
	if r == nil {
		return nil // de una recepción descartada
	}
	falla := func(err error) error {
		r.r.Descartar()
		delete(rs, sha)
		return err
	}
	if parte != r.parte || parte >= total || clase != r.clase {
		return falla(errors.New("parte fuera de orden"))
	}
	if _, err := r.r.Write(datos); err != nil {
		return falla(err)
	}
	p.mu.Lock()
	p.pedidos[sha] = time.Now()
	p.mu.Unlock()
	if r.parte++; r.parte < total {
		return nil
	}
	delete(rs, sha)
	if err := r.r.Cerrar(sha); err != nil {
		return err
	}
	b, err := s.alm.Leer(clase, sha)
	switch {
	case err != nil:
	case clase == almacen.Modelo:
		_, err = cubw.Leer(b)
	case clase == almacen.Dataset:
		_, err = cubs.Leer(b)
	case clase == almacen.Checkpoint:
		err = s.ckptDelPar(sha, b)
	}
	if err != nil {
		s.alm.Borrar(clase, sha)
		return err
	}
	if clase != almacen.Checkpoint {
		log.Printf("par: recibido %s (%d bytes)", sha.Corto(), len(b))
	}
	s.despertarPlanificador() // quizá un trabajo esperaba este dataset
	return nil
}

// ckptDelPar registra el avance (o el trabajo entero, si no se conocía) a partir de un checkpoint recibido.
func (s *Servidor) ckptDelPar(sha cable.Sha, b []byte) error {
	ck, err := leerCheckpoint(b)
	if err != nil {
		return err
	}
	t, err := s.trab.crear(ck.clave, ck.parametros)
	if err != nil {
		return err
	}
	if t.final() || t.Estado == entrenando || ck.epoca < t.Epoca || t.Checkpoint == sha.String() {
		if t.Checkpoint != sha.String() {
			s.alm.Borrar(almacen.Checkpoint, sha)
		}
		return nil
	}
	s.trab.cambiar(ck.clave, func(x *trabajo) { x.Checkpoint, x.Epoca = sha.String(), ck.epoca })
	return nil
}

// trabajoDelPar atiende un C_JOB. Solo trae el jobId; la corrida se deduce: la del checkpoint que nombra o, si ya
// terminó, la del trabajo pendiente más reciente con ese jobId.
func (s *Servidor) trabajoDelPar(k *conexion, jobId uint64, estado uint8, epoca int, blob []byte) {
	var sha cable.Sha
	copy(sha[:], blob)
	var t *trabajo
	if estado < listo && len(blob) == 32 {
		b, err := s.alm.Leer(almacen.Checkpoint, sha)
		if err != nil {
			s.pedir(k, []cable.Sha{sha})
		} else if ck, err := leerCheckpoint(b); err == nil {
			if x, ok := s.trab.ver(ck.clave); ok {
				t = &x
			}
		}
	}
	if t == nil {
		for _, x := range s.trab.todos() {
			if x := x; x.JobId == jobId && !x.final() && (t == nil || x.Cambio.After(t.Cambio)) {
				t = &x
			}
		}
	}
	if t == nil {
		return // si es nuevo, se registra al llegar su checkpoint
	}
	c := t.clave()
	s.par.mu.Lock()
	s.par.estados[c] = estado
	s.par.mu.Unlock()
	switch {
	case t.final() || estado < listo:
		// meToca decide con estados.
	case estado == listo && len(blob) == 32 && !s.alm.Tiene(almacen.Modelo, sha):
		s.pedir(k, []cable.Sha{sha}) // se marca listo con el C_JOB siguiente, cuando el modelo ya esté aquí
	default:
		s.trab.cambiar(c, func(x *trabajo) {
			x.Estado, x.Epoca = estado, epoca
			if estado == listo {
				x.Modelo = sha.String()
			} else {
				x.Motivo = "lo informó el otro controller"
			}
		})
		log.Printf("entrenamiento %s: terminó en el otro controller (estado %d)", c, estado)
		if estado == listo {
			s.desp.CargarEnTodos(sha)
		}
	}
}

func (s *Servidor) conexionPar() *conexion {
	s.par.mu.Lock()
	defer s.par.mu.Unlock()
	return s.par.con
}

// anunciarBlobs envía C_HAVE: modelos, datasets y el checkpoint vigente de cada trabajo sin terminar.
func (s *Servidor) anunciarBlobs() {
	k := s.conexionPar()
	if k == nil {
		return
	}
	shas := append(s.alm.Lista(almacen.Modelo), s.alm.Lista(almacen.Dataset)...)
	for _, t := range s.trab.todos() {
		if x, err := cable.ShaDeHex(t.Checkpoint); err == nil && !t.final() {
			shas = append(shas, x)
		}
	}
	const tope = (cable.MaxCarga - 4) / 36
	for ini := 0; ini == 0 || ini < len(shas); ini += tope {
		tramo := shas[ini:min(ini+tope, len(shas))]
		e := new(cable.Escritor).U32(uint32(len(tramo)))
		for _, x := range tramo {
			e.Sha(x)
		}
		k.enviar(cable.CHave, e)
	}
}

// anunciarTrabajos envía C_JOB de los trabajos sin terminar y de los que terminaron hace poco (o de todos).
func (s *Servidor) anunciarTrabajos(todos bool) {
	k := s.conexionPar()
	if k == nil {
		return
	}
	for _, t := range s.trab.todos() {
		if t.final() && !todos && time.Since(t.Cambio) > 2*time.Minute {
			continue
		}
		k.enviar(cable.CJob, new(cable.Escritor).U64(t.JobId).U8(t.Estado).U32(uint32(t.Epoca)).Bytes(t.blob()))
	}
}

// anunciar es la goroutine de los avisos periódicos; avisarPar adelanta el siguiente.
func (s *Servidor) anunciar() {
	trabajos, blobs := time.NewTicker(s.cfg.SilencioPar/4), time.NewTicker(s.cfg.SilencioPar/2)
	defer trabajos.Stop()
	defer blobs.Stop()
	for {
		select {
		case <-s.fin:
			return
		case <-s.cambio:
			s.anunciarTrabajos(false)
			s.anunciarBlobs()
		case <-trabajos.C:
			s.anunciarTrabajos(false)
		case <-blobs.C:
			s.anunciarBlobs()
		}
	}
}

func (s *Servidor) avisarPar() {
	select {
	case s.cambio <- struct{}{}:
	default:
	}
}
