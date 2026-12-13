package control

import (
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"math"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"time"

	"aicontroller/almacen"
	"aicontroller/cable"
	"aicontroller/cubw"
)

// Estados de un trabajo (interfaces.md §3).
const (
	enCola     = 0
	entrenando = 1
	listo      = 2
	conError   = 3
	cancelado  = 4
)

const (
	modoSecuencial  = 1
	modoDistribuido = 2
)

// parametros es el cuerpo de TRAIN_REQUEST (maquina-estados.md §2.10).
type parametros struct {
	Tipo         int
	Modo         int
	Arquitectura string
	Dataset      cable.Sha
	Base         *cable.Sha
	Epocas       int
	Lote         int
	Tasa         float32
	Momento      float32
	Decaimiento  float32
	Semilla      uint64
	WorkersMax   int
}

func leerParametros(b []byte) (parametros, error) {
	l := cable.NuevoLector(b)
	p := parametros{Tipo: int(l.U8()), Modo: int(l.U8()), Arquitectura: l.Str(), Dataset: l.Sha()}
	base := l.Bytes()
	p.Epocas, p.Lote = int(l.U32()), int(l.U32())
	p.Tasa, p.Momento, p.Decaimiento = l.F32(), l.F32(), l.F32()
	p.Semilla, p.WorkersMax = l.U64(), int(l.U16())
	if err := l.Fin(); err != nil {
		return p, err
	}
	if len(base) == 32 {
		p.Base = (*cable.Sha)(base)
	}
	finito := func(v float32) bool { return !math.IsNaN(float64(v)) && !math.IsInf(float64(v), 0) }
	switch {
	case p.Tipo != cubw.Detector && p.Tipo != cubw.Embeddings, p.Modo != modoSecuencial && p.Modo != modoDistribuido,
		len(base) != 0 && len(base) != 32, p.Epocas < 1 || p.Epocas > 1000, p.Lote < 1 || p.Lote > 4096,
		!finito(p.Tasa) || p.Tasa <= 0, !(p.Momento >= 0 && p.Momento < 1), !finito(p.Decaimiento) || p.Decaimiento < 0:
		return p, errors.New("parámetros de entrenamiento fuera de rango")
	}
	return p, nil
}

// clave de un trabajo. El jobId es un índice del log y cada corrida empieza el suyo desde 1, así que solo no basta.
type clave struct {
	Corrida string
	JobId   uint64
}

func (c clave) String() string { return fmt.Sprintf("%s/%d", c.Corrida, c.JobId) }

// checkpoint es el estado completo de un trabajo al terminar una época: con él sigue cualquier controller y da los
// mismos pesos que si no se hubiera interrumpido. El de la época 0 solo lleva los parámetros.
//
// Formato (interno entre controllers, big-endian): "CKPT" | u32 1 | str corrida | u64 jobId | bytes parámetros |
// u32 época | u32 paso | u32 n, modelo CUBW (0 = sin empezar) | u32 n, velocidad de SGD (f32 por parámetro).
type checkpoint struct {
	clave      clave
	parametros []byte
	epoca      int
	paso       uint32
	modelo     []byte
	velocidad  []byte
}

func (c *checkpoint) escribir() []byte {
	e := new(cable.Escritor).Crudo([]byte("CKPT")).U32(1).Str(c.clave.Corrida).U64(c.clave.JobId).Bytes(c.parametros)
	return e.U32(uint32(c.epoca)).U32(c.paso).Bytes(c.modelo).Bytes(c.velocidad).Carga()
}

func leerCheckpoint(b []byte) (*checkpoint, error) {
	l := cable.NuevoLector(b)
	if string(l.Crudo(4)) != "CKPT" || l.U32() != 1 {
		return nil, errors.New("no es un checkpoint")
	}
	c := &checkpoint{clave: clave{l.Str(), l.U64()}, parametros: l.Bytes(), epoca: int(l.U32()), paso: l.U32()}
	c.modelo = l.Crudo(int(l.U32()))
	c.velocidad = l.Crudo(int(l.U32()))
	if err := l.Fin(); err != nil {
		return nil, err
	}
	_, err := leerParametros(c.parametros)
	return c, err
}

func leerF32(b []byte) []float32 {
	v := make([]float32, len(b)/4)
	for i := range v {
		v[i] = math.Float32frombits(binary.BigEndian.Uint32(b[4*i:]))
	}
	return v
}

func escribirF32(v []float32) []byte {
	b := make([]byte, 0, 4*len(v))
	for _, x := range v {
		b = binary.BigEndian.AppendUint32(b, math.Float32bits(x))
	}
	return b
}

// trabajo es lo que se guarda en disco de cada TRAIN (carpeta trabajos/, un JSON por trabajo).
type trabajo struct {
	Corrida    string
	JobId      uint64
	Parametros string // hex
	Estado     uint8
	Epoca      int
	Epocas     int
	Perdida    float32
	Exactitud  float32
	Checkpoint string // SHA-256 en hex del último; vacío al terminar
	Modelo     string // SHA-256 en hex del resultado
	Motivo     string
	Cambio     time.Time

	Adoptado bool `json:"-"` // lo entrena este controller ahora
	Retomado bool `json:"-"` // quedó a medias antes de este arranque
}

func (t *trabajo) clave() clave   { return clave{t.Corrida, t.JobId} }
func (t *trabajo) final() bool    { return t.Estado >= listo }
func (t *trabajo) cuerpo() []byte { b, _ := hex.DecodeString(t.Parametros); return b }
func (t *trabajo) blob() []byte { // lo que lleva C_JOB: el resultado o el checkpoint
	h := t.Checkpoint
	if t.Estado == listo {
		h = t.Modelo
	}
	b, _ := hex.DecodeString(h)
	return b
}

// trabajos es el registro duradero de entrenamientos. Candado: mu protege el mapa y los trabajos; los métodos devuelven
// copias. Escribir el JSON se hace con mu tomado (es un archivo chico) para que disco y memoria cambien a la vez.
type trabajos struct {
	dir string
	alm *almacen.Almacen
	mu  sync.Mutex
	m   map[clave]*trabajo
}

func abrirTrabajos(datos string, alm *almacen.Almacen) (*trabajos, error) {
	r := &trabajos{dir: filepath.Join(datos, "trabajos"), alm: alm, m: map[clave]*trabajo{}}
	if err := os.MkdirAll(r.dir, 0o755); err != nil {
		return nil, err
	}
	rutas, _ := filepath.Glob(filepath.Join(r.dir, "*.json"))
	for _, ruta := range rutas {
		b, err := os.ReadFile(ruta)
		t := &trabajo{}
		if err == nil {
			err = json.Unmarshal(b, t)
		}
		if err != nil {
			log.Printf("trabajos: se ignora %s: %v", ruta, err)
			continue
		}
		if t.Estado == entrenando {
			t.Estado = enCola
		}
		t.Retomado = !t.final()
		r.m[t.clave()] = t
	}
	return r, nil
}

func (r *trabajos) guardar(t *trabajo) {
	t.Cambio = time.Now()
	b, _ := json.MarshalIndent(t, "", " ")
	ruta := filepath.Join(r.dir, fmt.Sprintf("%s-%d.json", url.QueryEscape(t.Corrida), t.JobId))
	err := os.WriteFile(ruta+".tmp", b, 0o644)
	if err == nil {
		err = os.Rename(ruta+".tmp", ruta)
	}
	if err != nil {
		log.Printf("trabajos: no se pudo guardar %s: %v", t.clave(), err)
	}
}

// crear registra un trabajo nuevo con su checkpoint de época 0. Ese checkpoint lleva los parámetros al otro controller
// (C_JOB no los tiene), así que da igual a cuál de los dos le llegó el TRAIN. Si ya existía, no cambia nada.
func (r *trabajos) crear(k clave, cuerpo []byte) (trabajo, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if t := r.m[k]; t != nil {
		return *t, nil
	}
	p, err := leerParametros(cuerpo)
	if err != nil {
		return trabajo{}, err
	}
	s, err := r.alm.Guardar(almacen.Checkpoint, (&checkpoint{clave: k, parametros: cuerpo}).escribir())
	if err != nil {
		return trabajo{}, err
	}
	t := &trabajo{Corrida: k.Corrida, JobId: k.JobId, Parametros: hex.EncodeToString(cuerpo), Epocas: p.Epocas, Checkpoint: s.String()}
	r.m[k] = t
	r.guardar(t)
	log.Printf("entrenamiento %s: en cola (%s, %d épocas, lote %d)", k, p.Arquitectura, p.Epocas, p.Lote)
	return *t, nil
}

// cambiar aplica f al trabajo y lo guarda. Al dejar un checkpoint atrás, borra su archivo.
func (r *trabajos) cambiar(k clave, f func(*trabajo)) trabajo {
	r.mu.Lock()
	defer r.mu.Unlock()
	t := r.m[k]
	if t == nil {
		return trabajo{}
	}
	antes := t.Checkpoint
	f(t)
	if t.final() {
		t.Checkpoint = ""
	}
	r.guardar(t)
	if antes != t.Checkpoint {
		if s, err := cable.ShaDeHex(antes); err == nil {
			r.alm.Borrar(almacen.Checkpoint, s)
		}
	}
	return *t
}

// soltar deja en cola un trabajo que este controller dejó de entrenar sin terminarlo.
func (r *trabajos) soltar(k clave) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if t := r.m[k]; t != nil {
		t.Adoptado = false
		if t.Estado == entrenando {
			t.Estado = enCola
			r.guardar(t)
		}
	}
}

func (r *trabajos) ver(k clave) (trabajo, bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if t := r.m[k]; t != nil {
		return *t, true
	}
	return trabajo{}, false
}

// todos, en el orden en que se registraron: primero los más viejos de cada corrida.
func (r *trabajos) todos() []trabajo {
	r.mu.Lock()
	defer r.mu.Unlock()
	l := make([]trabajo, 0, len(r.m))
	for _, t := range r.m {
		l = append(l, *t)
	}
	sort.Slice(l, func(i, j int) bool {
		if l[i].Corrida != l[j].Corrida {
			return l[i].Corrida < l[j].Corrida
		}
		return l[i].JobId < l[j].JobId
	})
	return l
}
