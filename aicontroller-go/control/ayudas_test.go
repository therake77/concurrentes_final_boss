package control

import (
	"crypto/sha256"
	"encoding/binary"
	"io"
	"log"
	"math"
	"net"
	"os"
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"aicontroller/cable"
	"aicontroller/cubw"
)

func TestMain(m *testing.M) {
	if os.Getenv("DETALLE") == "" {
		log.SetOutput(io.Discard)
	}
	os.Exit(m.Run())
}

func configPrueba(t *testing.T, id string) Config {
	c := PorDefecto()
	c.Id, c.Host, c.Datos = id, "127.0.0.1", t.TempDir()
	c.PuertoMS, c.PuertoWorkers, c.PuertoPar = 0, 0, 0
	return c
}

func arrancar(t *testing.T, c Config) *Servidor {
	t.Helper()
	s, err := Nuevo(c)
	if err != nil {
		t.Fatal(err)
	}
	if err := s.Iniciar(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(s.Cerrar)
	return s
}

func esperar(t *testing.T, que string, plazo time.Duration, f func() bool) {
	t.Helper()
	for fin := time.Now().Add(plazo); time.Now().Before(fin); time.Sleep(5 * time.Millisecond) {
		if f() {
			return
		}
	}
	t.Fatalf("no ocurrió en %v: %s", plazo, que)
}

// cliente es el extremo de un MainServer de mentira.
type cliente struct {
	t *testing.T
	c net.Conn
}

func conectar(t *testing.T, dir string) *cliente {
	t.Helper()
	c, err := net.Dial("tcp", dir)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close() })
	return &cliente{t, c}
}

func mainServer(t *testing.T, s *Servidor, corrida string) *cliente {
	t.Helper()
	k := conectar(t, s.DirMS())
	k.enviar(cable.AIHello, new(cable.Escritor).U8(1).Str(corrida))
	k.leer(cable.AIWelcome)
	return k
}

func (k *cliente) enviar(tipo uint8, e *cable.Escritor) {
	k.t.Helper()
	if _, err := k.c.Write(cable.Codificar(tipo, e.Carga())); err != nil {
		k.t.Fatal(err)
	}
}

// leer espera una trama de ese tipo; TRAIN_STATUS se salta si no es lo que se espera.
func (k *cliente) leer(tipo uint8) *cable.Lector {
	k.t.Helper()
	k.c.SetReadDeadline(time.Now().Add(20 * time.Second))
	for {
		tp, carga, err := cable.Leer(k.c)
		if err != nil {
			k.t.Fatalf("esperando 0x%02x: %v", tipo, err)
		}
		if tp == tipo {
			return cable.NuevoLector(carga)
		}
		if tp != cable.TrainStatus {
			l := cable.NuevoLector(carga)
			if tp == cable.Error {
				k.t.Fatalf("esperando 0x%02x llegó ERROR %d (req %d): %s", tipo, l.U16(), l.U64(), l.Str())
			}
			k.t.Fatalf("esperando 0x%02x llegó 0x%02x", tipo, tp)
		}
	}
}

func recorte(v byte) []byte {
	r := make([]byte, cable.BytesRecorte)
	r[0] = v
	return r
}

func (k *cliente) embed(req uint64, sha cable.Sha, valores ...byte) {
	k.t.Helper()
	e := new(cable.Escritor).U64(req).Sha(sha).U16(uint16(len(valores)))
	for _, v := range valores {
		e.Bytes(recorte(v))
	}
	k.enviar(cable.Embed, e)
}

// workerFalso habla el protocolo de AIWorker. El embedding de un recorte es el vector base de su primer píxel mod 128.
// En los gradientes calcula de verdad una regresión softmax sobre modelos de una sola capa (ver gradienteLineal).
type workerFalso struct {
	id      string
	c       net.Conn
	mu      sync.Mutex
	cargado map[cable.Sha]bool
	pesos   map[uint64]*cubw.Modelo
	partes  []byte
	pide    uint64
	rol     atomic.Int32
	hilos   atomic.Int32
	embeds  atomic.Int32
	grads   atomic.Int32
	mudo    atomic.Bool // recibe tareas y no responde
	demora  atomic.Int64
}

func nuevoWorker(t *testing.T, s *Servidor, id string, credito int) *workerFalso {
	t.Helper()
	c, err := net.Dial("tcp", s.DirWorkers())
	if err != nil {
		t.Fatal(err)
	}
	w := &workerFalso{id: id, c: c, cargado: map[cable.Sha]bool{}, pesos: map[uint64]*cubw.Modelo{}}
	t.Cleanup(w.morir)
	w.enviar(cable.WRegister, new(cable.Escritor).Str(id).Str("go").Str("prueba").U16(4).U16(4).U16(uint16(credito)).U16(0))
	go func() {
		for w.enviar(cable.WHeartbeat, new(cable.Escritor).U16(0).F32(0.25)) == nil {
			time.Sleep(300 * time.Millisecond)
		}
	}()
	go w.correr()
	esperar(t, "registro de "+id, 5*time.Second, func() bool { return w.rol.Load() != 0 })
	return w
}

func (w *workerFalso) morir() { w.c.Close() }

func (w *workerFalso) enviar(tipo uint8, e *cable.Escritor) error {
	w.mu.Lock()
	defer w.mu.Unlock()
	_, err := w.c.Write(cable.Codificar(tipo, e.Carga()))
	return err
}

func (w *workerFalso) correr() {
	for {
		tipo, carga, err := cable.Leer(w.c)
		if err != nil {
			return
		}
		l := cable.NuevoLector(carga)
		switch tipo {
		case cable.WWelcome:
			l.Str()
			w.rol.Store(int32(l.U8()))
			w.hilos.Store(int32(l.U16()))
		case cable.WRole:
			w.rol.Store(int32(l.U8()))
			w.hilos.Store(int32(l.U16()))
		case cable.WLoad:
			s := l.Sha()
			w.pide++
			w.partes = nil
			w.enviar(cable.WModelReq, new(cable.Escritor).U64(w.pide).Sha(s))
		case cable.WModelPart:
			l.U64()
			s, parte, total := l.Sha(), l.U32(), l.U32()
			w.partes = append(w.partes, l.Bytes()...)
			if parte+1 == total {
				ok := uint8(0)
				if cable.Sha(sha256.Sum256(w.partes)) == s {
					ok = 1
					w.cargado[s] = true
				}
				w.enviar(cable.WLoaded, new(cable.Escritor).Sha(s).U8(ok))
			}
		case cable.WUnload:
			delete(w.cargado, l.Sha())
		case cable.WTaskEmbed:
			id, s, n := l.U64(), l.Sha(), int(l.U16())
			w.embeds.Add(1)
			if w.mudo.Load() {
				continue
			}
			if !w.cargado[s] {
				w.enviar(cable.Error, new(cable.Escritor).U16(10).U64(id).Str("sin modelo"))
				continue
			}
			time.Sleep(time.Duration(w.demora.Load()))
			e := new(cable.Escritor).U64(id).U32(1).U16(uint16(n))
			for i := 0; i < n; i++ {
				v := make([]float32, 128)
				v[l.Bytes()[0]%128] = 1
				e.Vec(v)
			}
			w.enviar(cable.WResultEmbed, e)
		case cable.WWeights:
			job := l.U64()
			l.U32()
			parte, total := l.U32(), l.U32()
			if parte == 0 {
				w.partes = nil
			}
			w.partes = append(w.partes, l.Bytes()...)
			if parte+1 == total {
				w.pesos[job], _ = cubw.Leer(w.partes)
			}
		case cable.WTaskGrad:
			w.grads.Add(1)
			if w.mudo.Load() {
				continue
			}
			time.Sleep(time.Duration(w.demora.Load()))
			w.gradiente(l)
		}
	}
}

// gradienteLineal: la entrada del clasificador es el primer bloque de píxeles / 255 (el cuerpo de la red no se usa y su
// gradiente es cero). Basta para comprobar que el controller reparte, suma y aplica SGD, y que la pérdida baja.
func (w *workerFalso) gradiente(l *cable.Lector) {
	id, job := l.U64(), l.U64()
	l.U32()
	n := int(l.U16())
	m := w.pesos[job]
	if m == nil {
		w.enviar(cable.Error, new(cable.Escritor).U16(10).U64(id).Str("sin pesos"))
		return
	}
	c := m.Capas[len(m.Capas)-1]
	in, out := int(c.Entradas), int(c.Salidas)
	gw, gb := make([]float64, in*out), make([]float64, out)
	perdida, aciertos := 0.0, 0
	for i := 0; i < n; i++ {
		y, px := int(l.U32()), l.Bytes()
		z := make([]float64, out)
		mayor, arg := math.Inf(-1), 0
		for j := range z {
			z[j] = float64(c.Sesgos[j])
			for k := 0; k < in; k++ {
				z[j] += float64(px[k]) / 255 * float64(c.Pesos[k*out+j])
			}
			if z[j] > mayor {
				mayor, arg = z[j], j
			}
		}
		suma := 0.0
		for j := range z {
			z[j] = math.Exp(z[j] - mayor)
			suma += z[j]
		}
		perdida -= math.Log(z[y] / suma)
		if arg == y {
			aciertos++
		}
		for j := range z {
			d := z[j] / suma
			if j == y {
				d--
			}
			gb[j] += d
			for k := 0; k < in; k++ {
				gw[k*out+j] += d * float64(px[k]) / 255
			}
		}
	}
	var datos []byte
	for i := 0; i < m.NumParametros()-in*out-out; i++ {
		datos = binary.BigEndian.AppendUint32(datos, 0)
	}
	for _, g := range append(gw, gb...) {
		datos = binary.BigEndian.AppendUint32(datos, math.Float32bits(float32(g)))
	}
	total := cable.Partes(int64(len(datos)))
	for p := uint32(0); p < total; p++ {
		ini := int(p) * cable.MaxParte
		w.enviar(cable.WResultGrad, new(cable.Escritor).U64(id).U32(1).U16(uint16(n)).F32(float32(perdida)).
			U32(uint32(aciertos)).U32(p).U32(total).Bytes(datos[ini:min(ini+cable.MaxParte, len(datos))]))
	}
}

func puerto(dir string) int {
	_, p, _ := net.SplitHostPort(dir)
	n, _ := strconv.Atoi(p)
	return n
}
