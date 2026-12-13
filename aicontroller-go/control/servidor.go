// Package control es el plano de control del subsistema de IA (D-9): atiende a los MainServer (interfaces.md §3) y a
// los AIWorker (§4), reparte los EMBED, coordina el entrenamiento y se sincroniza con el otro controller (§8).
//
// Goroutines: una por puerto que acepta conexiones; por conexión, una que lee y otra que escribe; una por cada
// transferencia de un modelo; la de mantenimiento (revisar, cada 100 ms), la que entrena (planificar) y las del otro
// controller (par.go).
// Candados, descritos en cada tipo: conexion.mu, despacho.mu, trabajos.mu, par.mu, buzon.mu y Servidor.mu. Nunca se toma uno
// con otro tomado, salvo conexion.mu y buzon.mu, que son siempre los últimos.
package control

import (
	"errors"
	"fmt"
	"log"
	"net"
	"path/filepath"
	"strconv"
	"sync"
	"time"

	"aicontroller/almacen"
	"aicontroller/cable"
)

// Config del controller. Los puertos en 0 eligen uno libre (pruebas).
type Config struct {
	Id            string // A o B
	Host          string
	PuertoMS      int    // MainServer, 7601
	PuertoWorkers int    // AIWorker, 7602
	PuertoPar     int    // el otro controller, 7603
	Par           string // host:puerto del otro controller; basta con que lo tenga uno de los dos
	Datos         string

	ColaRecortes  int           // recortes en espera antes de responder BUSY
	LoteEmbed     int           // recortes por tarea: un EMBED mayor se reparte entre workers y los chicos se juntan
	PlazoEmbed    time.Duration // lo que espera el MainServer (interfaces.md §3)
	PlazoTarea    time.Duration // task.timeout.ms: una tarea sin respuesta se da por perdida
	PlazoDescarga time.Duration // sin pedidos en este tiempo, un modelo viejo se descarga
	Silencio      time.Duration // sin tramas de un worker en este tiempo, se da por caído
	SilencioPar   time.Duration // sin tramas del otro controller en este tiempo, se adoptan sus trabajos (§8)
}

// PorDefecto son los valores de arquitectura.md §10 y §11.
func PorDefecto() Config {
	return Config{
		Id: "A", Host: "0.0.0.0", PuertoMS: 7601, PuertoWorkers: 7602, PuertoPar: 7603, Datos: filepath.Join("data", "aicontroller"),
		ColaRecortes: 512, LoteEmbed: 16, PlazoEmbed: time.Second, PlazoTarea: 60 * time.Second,
		PlazoDescarga: 10 * time.Minute, Silencio: 5 * time.Second, SilencioPar: 20 * time.Second,
	}
}

// Servidor es un AIController en marcha.
type Servidor struct {
	cfg  Config
	alm  *almacen.Almacen
	desp *despacho
	trab *trabajos
	fin  chan struct{}
	wg   sync.WaitGroup

	hayTrabajo chan struct{} // despierta al planificador
	par        *par
	cambio     chan struct{} // despierta a anunciar

	// mu protege escuchas, conexiones y mainservers.
	mu          sync.Mutex
	cerrado     bool
	escuchas    []net.Listener
	conexiones  map[*conexion]bool
	mainservers map[*conexion]string // MainServer saludados → su corrida
}

// Nuevo abre el almacén; Iniciar abre los puertos.
func Nuevo(cfg Config) (*Servidor, error) {
	if cfg.Id != "A" && cfg.Id != "B" {
		return nil, fmt.Errorf("el id del controller debe ser A o B, no %q", cfg.Id)
	}
	alm, err := almacen.Abrir(cfg.Datos)
	if err != nil {
		return nil, err
	}
	trab, err := abrirTrabajos(cfg.Datos, alm)
	if err != nil {
		return nil, err
	}
	s := &Servidor{cfg: cfg, alm: alm, desp: nuevoDespacho(cfg, alm), trab: trab, fin: make(chan struct{}),
		hayTrabajo: make(chan struct{}, 1), par: nuevoPar(), cambio: make(chan struct{}, 1),
		conexiones: map[*conexion]bool{}, mainservers: map[*conexion]string{}}
	return s, nil
}

// Iniciar abre los puertos y vuelve; el servidor sigue en sus goroutines.
func (s *Servidor) Iniciar() error {
	for _, p := range []struct {
		puerto  int
		lectura time.Duration
		atender func(*conexion)
	}{
		{s.cfg.PuertoMS, 0, s.atenderMainServer},
		{s.cfg.PuertoWorkers, s.cfg.Silencio, s.atenderWorker},
		{s.cfg.PuertoPar, s.cfg.SilencioPar, func(k *conexion) { s.atenderPar(k, false) }},
	} {
		if err := s.escuchar(p.puerto, p.lectura, p.atender); err != nil {
			s.Cerrar()
			return err
		}
	}
	s.lanzar(s.mantener)
	s.lanzar(s.planificar)
	s.lanzar(s.anunciar)
	if s.cfg.Par != "" {
		s.lanzar(s.conectarPar)
	}
	log.Printf("controller %s: MainServer en %s, workers en %s, el otro controller en %s", s.cfg.Id, s.DirMS(), s.DirWorkers(), s.DirPar())
	return nil
}

func (s *Servidor) lanzar(f func()) {
	s.wg.Add(1)
	go func() {
		defer s.wg.Done()
		f()
	}()
}

func (s *Servidor) escuchar(puerto int, lectura time.Duration, atender func(*conexion)) error {
	l, err := net.Listen("tcp", net.JoinHostPort(s.cfg.Host, strconv.Itoa(puerto)))
	if err != nil {
		return err
	}
	s.mu.Lock()
	s.escuchas = append(s.escuchas, l)
	s.mu.Unlock()
	s.lanzar(func() {
		for {
			c, err := l.Accept()
			if err != nil {
				if errors.Is(err, net.ErrClosed) {
					return
				}
				log.Printf("accept: %v", err)
				time.Sleep(100 * time.Millisecond) // p. ej. sin descriptores libres
				continue
			}
			s.lanzar(func() { s.conConexion(c, lectura, atender) })
		}
	})
	return nil
}

// conConexion lleva la cuenta de la conexión mientras dura atender, y la cierra al volver.
func (s *Servidor) conConexion(c net.Conn, lectura time.Duration, atender func(*conexion)) {
	k := nuevaConexion(c, lectura)
	s.mu.Lock()
	cerrado := s.cerrado
	if !cerrado {
		s.conexiones[k] = true
	}
	s.mu.Unlock()
	if !cerrado {
		atender(k)
		s.mu.Lock()
		delete(s.conexiones, k)
		s.mu.Unlock()
	}
	k.cerrar()
}

func (s *Servidor) direccion(i int) string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.escuchas[i].Addr().String()
}

// DirMS, DirWorkers y DirPar son las direcciones en las que quedó escuchando.
func (s *Servidor) DirMS() string      { return s.direccion(0) }
func (s *Servidor) DirWorkers() string { return s.direccion(1) }
func (s *Servidor) DirPar() string     { return s.direccion(2) }

// Cerrar corta todo y espera a las goroutines.
func (s *Servidor) Cerrar() {
	s.mu.Lock()
	if s.cerrado {
		s.mu.Unlock()
		return
	}
	s.cerrado = true
	close(s.fin)
	for _, l := range s.escuchas {
		l.Close()
	}
	for k := range s.conexiones {
		k.cerrar()
	}
	s.mu.Unlock()
	s.wg.Wait()
}

func (s *Servidor) mantener() {
	t := time.NewTicker(100 * time.Millisecond)
	defer t.Stop()
	n := 0
	for {
		select {
		case <-s.fin:
			return
		case ahora := <-t.C:
			s.desp.revisar(ahora)
			if n++; n%50 == 0 {
				s.desp.descargar(ahora)
			}
		}
	}
}

// ---------- MainServer (interfaces.md §3) ----------

func (s *Servidor) atenderMainServer(k *conexion) {
	defer func() {
		s.mu.Lock()
		delete(s.mainservers, k)
		s.mu.Unlock()
	}()
	quien := k.c.RemoteAddr().String()
	for {
		tipo, carga, err := k.leer()
		if err != nil {
			break
		}
		if err := s.tramaMainServer(k, &quien, tipo, carga); err != nil {
			var reqId uint64
			if len(carga) >= 8 && tipo != cable.AIHello {
				reqId = cable.NuevoLector(carga).U64()
			}
			if reqId != 0 {
				k.errorA(cable.CodMalFormada, reqId, err.Error())
			}
		}
	}
	log.Printf("mainserver: se fue %s", quien)
}

func (s *Servidor) tramaMainServer(k *conexion, quien *string, tipo uint8, carga []byte) error {
	l := cable.NuevoLector(carga)
	switch tipo {
	case cable.Ping:
		k.enviar(cable.Pong, new(cable.Escritor).Crudo(carga))
	case cable.AIHello:
		id, corrida := l.U8(), l.Str()
		if err := l.Fin(); err != nil {
			return err
		}
		s.mu.Lock()
		s.mainservers[k] = corrida
		s.mu.Unlock()
		*quien = fmt.Sprintf("la instancia %d (corrida %s)", id, corrida)
		embed, grad := s.desp.contar()
		k.enviar(cable.AIWelcome, new(cable.Escritor).Str(s.cfg.Id).U16(uint16(embed)).U16(uint16(grad)))
		log.Printf("mainserver: conectada %s", *quien)
	case cable.GetModel:
		reqId, tipoModelo, sha := l.U64(), l.U8(), l.Sha()
		if err := l.Fin(); err != nil {
			return err
		}
		s.lanzar(func() {
			s.enviarModelo(k, reqId, sha, cable.ModelPart, func() *cable.Escritor {
				return new(cable.Escritor).U64(reqId).U8(tipoModelo).Sha(sha)
			})
		})
	case cable.Embed:
		reqId, sha, n := l.U64(), l.Sha(), int(l.U16())
		if l.Err == nil && (n < 1 || n > 64) {
			return fmt.Errorf("EMBED de %d recortes", n)
		}
		recortes := make([][]byte, 0, min(n, 64))
		for i := 0; i < n && l.Err == nil; i++ {
			r := l.Bytes()
			if l.Err == nil && len(r) != cable.BytesRecorte {
				return fmt.Errorf("recorte de %d bytes", len(r))
			}
			recortes = append(recortes, r)
		}
		if err := l.Fin(); err != nil {
			return err
		}
		s.desp.embed(k, reqId, sha, recortes)
	case cable.Train:
		reqId, jobId, cuerpo := l.U64(), l.U64(), l.Bytes()
		if err := l.Fin(); err != nil {
			return err
		}
		s.mu.Lock()
		corrida := s.mainservers[k]
		s.mu.Unlock()
		// Las 4 instancias envían el mismo TRAIN: crear descarta los repetidos por su clave.
		t, err := s.trab.crear(clave{corrida, jobId}, cuerpo)
		if err != nil {
			return err
		}
		k.enviar(cable.TrainAck, new(cable.Escritor).U64(reqId).U64(jobId).U8(t.Estado))
		s.avisarPar()
		s.despertarPlanificador()
	case cable.AIStatusReq:
		reqId := l.U64()
		if err := l.Fin(); err != nil {
			return err
		}
		e := new(cable.Escritor).U64(reqId)
		s.desp.estado(e)
		modelos := s.alm.Lista(almacen.Modelo)
		e.U16(uint16(len(modelos)))
		for _, m := range modelos {
			e.Sha(m)
		}
		k.enviar(cable.AIStatus, e)
	}
	return nil // los tipos desconocidos se ignoran (§1)
}

// enviarModelo transfiere un CUBW por partes; si no está, responde ERROR 10.
func (s *Servidor) enviarModelo(k *conexion, reqId uint64, sha cable.Sha, tipo uint8, cabecera func() *cable.Escritor) {
	if !s.alm.Tiene(almacen.Modelo, sha) {
		k.errorA(cable.CodNoEncontrado, reqId, "el modelo "+sha.Corto()+" no está en este controller")
		return
	}
	f, _, n, err := s.alm.AbrirBlob(sha)
	if err == nil {
		defer f.Close()
		err = k.enviarArchivo(f, n, tipo, cabecera)
	}
	if err != nil && !errors.Is(err, net.ErrClosed) {
		log.Printf("modelos: no se pudo enviar %s: %v", sha.Corto(), err)
		k.errorA(cable.CodInterno, reqId, "no se pudo leer el modelo")
	}
}

// aMainServers envía un aviso sin reqId a todos los MainServer conectados.
func (s *Servidor) aMainServers(tipo uint8, e *cable.Escritor) {
	t := cable.Codificar(tipo, e.Carga())
	s.mu.Lock()
	defer s.mu.Unlock()
	for k := range s.mainservers {
		k.enviarTrama(t)
	}
}

// ---------- AIWorker (interfaces.md §4) ----------

func (s *Servidor) atenderWorker(k *conexion) {
	var w *worker
	s.lanzar(func() { s.latir(k) })
	for {
		tipo, carga, err := k.leer()
		if err != nil {
			if w != nil && !errors.Is(err, net.ErrClosed) {
				log.Printf("workers: %s: %v", w.id, err)
			}
			break
		}
		l := cable.NuevoLector(carga)
		if w == nil {
			if tipo != cable.WRegister {
				log.Printf("workers: %s no empezó con W_REGISTER", k.c.RemoteAddr())
				break
			}
			if w, err = registro(k, l); err != nil {
				log.Printf("workers: registro rechazado de %s: %v", k.c.RemoteAddr(), err)
				break
			}
			s.desp.alta(w)
			continue
		}
		if err := s.tramaWorker(w, tipo, l, carga); err != nil {
			log.Printf("workers: trama 0x%02x mal formada de %s: %v", tipo, w.id, err)
		}
	}
	k.cerrar()
	if w != nil {
		s.desp.baja(w)
	}
}

func registro(k *conexion, l *cable.Lector) (*worker, error) {
	w := &worker{id: l.Str(), con: k, cargados: map[cable.Sha]bool{}, cargando: map[cable.Sha]time.Time{}, enVuelo: map[uint64]*tarea{}}
	l.Str() // lenguaje
	l.Str() // so
	w.nucleos, w.hilos, w.credito = int(l.U16()), int(l.U16()), int(l.U16())
	for n := int(l.U16()); n > 0 && l.Err == nil; n-- {
		w.cargados[l.Sha()] = true
	}
	if err := l.Fin(); err != nil {
		return nil, err
	}
	if w.id == "" || w.credito < 1 {
		return nil, errors.New("id vacío o crédito 0")
	}
	return w, nil
}

func (s *Servidor) tramaWorker(w *worker, tipo uint8, l *cable.Lector, carga []byte) error {
	switch tipo {
	case cable.WHeartbeat:
		l.U16()
		c := l.F32()
		if err := l.Fin(); err != nil {
			return err
		}
		s.desp.latido(w, c)
	case cable.WModelReq:
		reqId, sha := l.U64(), l.Sha()
		if err := l.Fin(); err != nil {
			return err
		}
		s.lanzar(func() {
			s.enviarModelo(w.con, reqId, sha, cable.WModelPart, func() *cable.Escritor {
				return new(cable.Escritor).U64(reqId).Sha(sha)
			})
		})
	case cable.WLoaded:
		sha, ok := l.Sha(), l.U8()
		if err := l.Fin(); err != nil {
			return err
		}
		s.desp.cargado(w, sha, ok == 1)
	case cable.WResultEmbed:
		return s.desp.resultadoEmbed(w, l)
	case cable.WResultGrad:
		return s.desp.resultadoGrad(w, carga)
	case cable.Error:
		codigo, id, msg := l.U16(), l.U64(), l.Str()
		if err := l.Fin(); err != nil {
			return err
		}
		s.desp.errorWorker(w, codigo, id, msg)
	}
	return nil
}

// latir envía W_HEARTBEAT cada segundo hasta que la conexión se cierra.
func (s *Servidor) latir(k *conexion) {
	t := time.NewTicker(time.Second)
	defer t.Stop()
	for k.enviar(cable.WHeartbeat, new(cable.Escritor).U16(0).F32(0)) {
		select {
		case <-t.C:
		case <-s.fin:
			return
		}
	}
}
