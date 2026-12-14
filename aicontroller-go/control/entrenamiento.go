package control

import (
	"context"
	"errors"
	"fmt"
	"log"
	"math"
	"math/rand"
	"net/url"
	"os"
	"path/filepath"
	"time"

	"aicontroller/almacen"
	"aicontroller/cable"
	"aicontroller/cubs"
	"aicontroller/cubw"
)

const topeValidacion = 2000 // muestras

// errFalta: todavía no está el dataset o el modelo base; puede llegar por importar o desde el otro controller.
var errFalta = errors.New("falta un archivo")

// planificar es la goroutine que entrena: un trabajo por vez, en orden.
func (s *Servidor) planificar() {
	t := time.NewTicker(500 * time.Millisecond)
	defer t.Stop()
	avisado := map[clave]bool{}
	for {
		select {
		case <-s.fin:
			return
		case <-s.hayTrabajo:
		case <-t.C:
		}
		for _, x := range s.trab.todos() {
			if x.final() || !s.meToca(x) {
				continue
			}
			k := x.clave()
			err := s.entrenar(k)
			if errors.Is(err, errFalta) {
				if !avisado[k] {
					avisado[k] = true
					log.Printf("entrenamiento %s: en espera: %v", k, err)
				}
				continue // que no bloquee a los demás
			}
			if err != nil && !errors.Is(err, context.Canceled) {
				log.Printf("entrenamiento %s: error: %v", k, err)
				s.avisarEstado(s.trab.cambiar(k, func(t *trabajo) { t.Estado, t.Motivo = conError, err.Error() }))
				s.avisarPar()
			}
			break // la lista pudo cambiar
		}
	}
}

func (s *Servidor) despertarPlanificador() {
	select {
	case s.hayTrabajo <- struct{}{}:
	default:
	}
}

// entrenar sigue el trabajo desde su último checkpoint hasta el final. Devuelve context.Canceled si el servidor se
// cierra o el trabajo pasa al otro controller.
func (s *Servidor) entrenar(k clave) error {
	x, _ := s.trab.ver(k)
	ck, err := s.leerCkpt(x)
	if err != nil {
		return err
	}
	p, err := leerParametros(ck.parametros)
	if err != nil {
		return err
	}
	b, err := s.alm.Leer(almacen.Dataset, p.Dataset)
	if errors.Is(err, almacen.ErrNoEsta) {
		return fmt.Errorf("%w: el dataset %s", errFalta, p.Dataset)
	}
	if err != nil {
		return err
	}
	datos, err := cubs.Leer(b)
	if err != nil {
		return err
	}
	m, err := s.modeloInicial(ck, p, datos.Clases)
	if err != nil {
		return err
	}
	if datos.Tipo != int(m.Tipo) || datos.Alto != int(m.Alto) || datos.Ancho != int(m.Ancho) || datos.Clases != m.Clases() {
		return fmt.Errorf("el dataset (tipo %d, %dx%d, %d clases) no corresponde a %s", datos.Tipo, datos.Alto, datos.Ancho, datos.Clases, p.Arquitectura)
	}

	ctx, cancelar := context.WithCancel(context.Background())
	defer cancelar()
	go func() { // corta el entrenamiento al cerrar o al ceder el trabajo
		for t := time.NewTicker(100 * time.Millisecond); ; {
			select {
			case <-ctx.Done():
				t.Stop()
				return
			case <-s.fin:
				cancelar()
			case <-t.C:
				if y, ok := s.trab.ver(k); !ok || y.final() || !s.meToca(y) {
					log.Printf("entrenamiento %s: lo sigue el otro controller", k)
					cancelar()
				}
			}
		}
	}()

	q := &equipo{d: s.desp, buzon: nuevoBuzon(), jobId: k.JobId, max: p.WorkersMax, plazo: s.cfg.PlazoTarea,
		parametro: m.NumParametros(), pasoDe: map[*worker]uint32{}, velocidad: map[string]float64{}}
	if p.Modo == modoSecuencial {
		q.max, q.hilos = 1, 1
	}
	s.desp.abrirEntrenamiento(q.buzon)
	defer s.desp.cerrarEntrenamiento(k.JobId)

	e := &entreno{s: s, k: k, p: p, datos: datos, m: m, q: q, paso: ck.paso, vel: leerF32(ck.velocidad)}
	if len(e.vel) == 0 {
		e.vel = make([]float32, m.NumParametros())
	}
	if len(e.vel) != m.NumParametros() {
		return errors.New("el checkpoint no corresponde al modelo")
	}
	e.entrena, e.valida = dividir(datos, p.Semilla)
	log.Printf("entrenamiento %s: %s, %d parámetros, %d muestras y %d de validación, desde la época %d de %d",
		k, p.Arquitectura, m.NumParametros(), len(e.entrena), len(e.valida), ck.epoca, p.Epocas)
	s.avisarEstado(s.trab.cambiar(k, func(t *trabajo) { t.Estado, t.Motivo, t.Adoptado, t.Retomado = entrenando, "", true, false }))
	s.avisarPar()
	defer s.trab.soltar(k)

	for epoca := ck.epoca + 1; epoca <= p.Epocas; epoca++ {
		if err := e.epoca(ctx, epoca); err != nil {
			return err
		}
	}
	sha, err := s.alm.Guardar(almacen.Modelo, m.Escribir())
	if err != nil {
		return err
	}
	fin := s.trab.cambiar(k, func(t *trabajo) { t.Estado, t.Modelo = listo, sha.String() })
	log.Printf("entrenamiento %s: listo, modelo %s", k, sha)
	if p.Tipo == cubw.Embeddings {
		s.desp.CargarEnTodos(sha)
	}
	s.avisarPar()
	s.avisarEstado(fin)
	s.aMainServers(cable.ModelReady, new(cable.Escritor).U64(k.JobId).U8(uint8(p.Tipo)).Sha(sha))
	return nil
}

func (s *Servidor) leerCkpt(x trabajo) (*checkpoint, error) {
	sha, err := cable.ShaDeHex(x.Checkpoint)
	if err != nil {
		return nil, err
	}
	b, err := s.alm.Leer(almacen.Checkpoint, sha)
	if err != nil {
		return nil, fmt.Errorf("checkpoint: %w", err)
	}
	return leerCheckpoint(b)
}

func (s *Servidor) modeloInicial(ck *checkpoint, p parametros, clases int) (*cubw.Modelo, error) {
	if len(ck.modelo) > 0 {
		return cubw.Leer(ck.modelo)
	}
	m, err := cubw.Nuevo(p.Arquitectura, p.Tipo, clases, p.Semilla)
	if err != nil || p.Base == nil {
		return m, err
	}
	b, err := s.alm.Leer(almacen.Modelo, *p.Base)
	if errors.Is(err, almacen.ErrNoEsta) {
		return nil, fmt.Errorf("%w: el modelo base %s", errFalta, *p.Base)
	}
	if err != nil {
		return nil, err
	}
	base, err := cubw.Leer(b)
	if err != nil {
		return nil, err
	}
	return m, m.Heredar(base)
}

func (s *Servidor) avisarEstado(t trabajo) {
	s.aMainServers(cable.TrainStatus, new(cable.Escritor).U64(t.JobId).U8(t.Estado).U32(uint32(t.Epoca)).
		U32(uint32(t.Epocas)).F32(t.Perdida).F32(t.Exactitud))
}

// entreno es un entrenamiento en curso: SGD síncrono con momento y decaimiento. Todo su estado es de la goroutine que
// entrena.
type entreno struct {
	s               *Servidor
	k               clave
	p               parametros
	datos           *cubs.Dataset
	m               *cubw.Modelo
	q               *equipo
	vel             []float32
	paso            uint32
	entrena, valida []int
}

// azar da un generador propio de cada (semilla, época, uso): al retomar desde un checkpoint se repiten los mismos lotes.
func azar(semilla uint64, epoca, uso int) *rand.Rand {
	x := semilla + uint64(epoca)*0x9E3779B97F4A7C15 + uint64(uso)*0xD1B54A32D192ED03
	x = (x ^ x>>30) * 0xBF58476D1CE4E5B9
	x = (x ^ x>>27) * 0x94D049BB133111EB
	return rand.New(rand.NewSource(int64(x ^ x>>31)))
}

// dividir aparta para validación un 10 % de cada clase (al menos una muestra si hay dos o más), hasta topeValidacion.
func dividir(d *cubs.Dataset, semilla uint64) (entrena, valida []int) {
	porClase := make([][]int, d.Clases)
	for i := 0; i < d.N(); i++ {
		e := d.Etiqueta(i)
		porClase[e] = append(porClase[e], i)
	}
	parte := min(0.1, topeValidacion/float64(d.N()))
	r := azar(semilla, 0, 1)
	for _, c := range porClase {
		r.Shuffle(len(c), func(i, j int) { c[i], c[j] = c[j], c[i] })
		n := int(math.Round(parte * float64(len(c))))
		if n == 0 && len(c) >= 2 && len(valida) < topeValidacion {
			n = 1
		}
		valida = append(valida, c[:n]...)
		entrena = append(entrena, c[n:]...)
	}
	return entrena, valida
}

// aumentar aplica los aumentos de D-33 (solo a los rostros de embeddings): espejo horizontal, desplazamiento de ±4 px
// con los bordes replicados y brillo ±15 %.
func aumentar(px []byte, alto, ancho int, r *rand.Rand) []byte {
	espejo, dx, dy, brillo := r.Intn(2) == 1, r.Intn(9)-4, r.Intn(9)-4, 0.85+0.3*r.Float64()
	var tabla [256]byte
	for i := range tabla {
		tabla[i] = byte(min(255, math.Round(float64(i)*brillo)))
	}
	sal := make([]byte, len(px))
	for y := 0; y < alto; y++ {
		fila := px[min(alto-1, max(0, y+dy))*ancho:]
		for x := 0; x < ancho; x++ {
			o := x
			if espejo {
				o = ancho - 1 - x
			}
			sal[y*ancho+x] = tabla[fila[min(ancho-1, max(0, o+dx))]]
		}
	}
	return sal
}

// tramasPesos codifica una vez W_WEIGHTS; las mismas tramas van a todos los workers.
func (e *entreno) tramasPesos() [][]byte {
	b := e.m.Escribir()
	total := cable.Partes(int64(len(b)))
	var t [][]byte
	for i := uint32(0); i < total; i++ {
		ini := int(i) * cable.MaxParte
		t = append(t, cable.Codificar(cable.WWeights, new(cable.Escritor).U64(e.k.JobId).U32(e.paso).U32(i).U32(total).
			Bytes(b[ini:min(ini+cable.MaxParte, len(b))]).Carga()))
	}
	return t
}

func (e *entreno) epoca(ctx context.Context, epoca int) error {
	t0 := time.Now()
	orden := append([]int(nil), e.entrena...)
	r := azar(e.p.Semilla, epoca, 2)
	r.Shuffle(len(orden), func(i, j int) { orden[i], orden[j] = orden[j], orden[i] })
	grad := make([]float64, e.m.NumParametros())
	var suma medidas
	pasos := 0
	for ini := 0; ini < len(orden); ini += e.p.Lote {
		var lote []muestra
		for _, i := range orden[ini:min(ini+e.p.Lote, len(orden))] {
			px := e.datos.Pixeles(i)
			if e.p.Tipo == cubw.Embeddings {
				px = aumentar(px, e.datos.Alto, e.datos.Ancho, r)
			}
			lote = append(lote, muestra{uint32(e.datos.Etiqueta(i)), px})
		}
		clear(grad)
		e.paso++
		m, err := e.q.calcular(ctx, e.paso, e.tramasPesos(), lote, grad)
		if err != nil {
			return err
		}
		if math.IsNaN(m.perdida) || math.IsInf(m.perdida, 0) {
			return fmt.Errorf("la pérdida dejó de ser finita en la época %d: bajar la tasa", epoca)
		}
		e.sgd(grad, len(lote))
		pasos++
		suma.perdida += m.perdida
		suma.workers = m.workers
		suma.espera += m.espera
		suma.gradBytes += m.gradBytes
		suma.pesoBytes += m.pesoBytes
	}
	tEntrena := time.Since(t0)

	// Validación con los mismos mensajes: el gradiente se descarta y se usan los aciertos.
	aciertos := 0
	e.paso++
	pesos := e.tramasPesos()
	for ini := 0; ini < len(e.valida); ini += 512 {
		var lote []muestra
		for _, i := range e.valida[ini:min(ini+512, len(e.valida))] {
			lote = append(lote, muestra{uint32(e.datos.Etiqueta(i)), e.datos.Pixeles(i)})
		}
		m, err := e.q.calcular(ctx, e.paso, pesos, lote, nil)
		if err != nil {
			return err
		}
		aciertos += m.aciertos
	}
	perdida := float32(suma.perdida / float64(len(orden)))
	exactitud := float32(aciertos) / float32(max(1, len(e.valida)))

	ck := &checkpoint{clave: e.k, epoca: epoca, paso: e.paso, modelo: e.m.Escribir(), velocidad: escribirF32(e.vel)}
	x, _ := e.s.trab.ver(e.k)
	ck.parametros = x.cuerpo()
	sha, err := e.s.alm.Guardar(almacen.Checkpoint, ck.escribir())
	if err != nil {
		return err
	}
	if ctx.Err() != nil { // el trabajo pasó al otro controller mientras tanto
		return ctx.Err()
	}
	e.s.avisarEstado(e.s.trab.cambiar(e.k, func(t *trabajo) {
		t.Epoca, t.Perdida, t.Exactitud, t.Checkpoint = epoca, perdida, exactitud, sha.String()
	}))
	e.s.avisarPar()
	log.Printf("entrenamiento %s: época %d de %d en %.1f s: pérdida %.4f, exactitud %.3f (%d workers)",
		e.k, epoca, e.p.Epocas, tEntrena.Seconds(), perdida, exactitud, suma.workers)
	e.anotar(epoca, pasos, suma, tEntrena, time.Since(t0)-tEntrena, perdida, exactitud)
	return nil
}

// sgd: v = momento·v − tasa·(g/n + decaimiento·p); p += v. Igual que cc4p1.train.SGD, también en los sesgos.
func (e *entreno) sgd(grad []float64, n int) {
	tasa, momento, decaimiento := float64(e.p.Tasa), float64(e.p.Momento), float64(e.p.Decaimiento)
	i := 0
	for _, tramo := range e.m.Parametros() {
		for j := range tramo {
			v := momento*float64(e.vel[i]) - tasa*(grad[i]/float64(n)+decaimiento*float64(tramo[j]))
			e.vel[i] = float32(v)
			tramo[j] = float32(float64(tramo[j]) + v)
			i++
		}
	}
}

// anotar agrega una fila por época a metricas/entrenamiento-<corrida>-<job>.csv (D-32).
func (e *entreno) anotar(epoca, pasos int, m medidas, entrena, valida time.Duration, perdida, exactitud float32) {
	dir := filepath.Join(e.s.cfg.Datos, "metricas")
	ruta := filepath.Join(dir, fmt.Sprintf("entrenamiento-%s-%d.csv", url.QueryEscape(e.k.Corrida), e.k.JobId))
	err := os.MkdirAll(dir, 0o755)
	nuevo := false
	if _, e := os.Stat(ruta); e != nil {
		nuevo = true
	}
	f, err2 := os.OpenFile(ruta, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o644)
	if err = errors.Join(err, err2); err != nil {
		log.Printf("métricas: %v", err)
		return
	}
	defer f.Close()
	if nuevo {
		fmt.Fprintln(f, "epoca,segundos,pasos,muestras,workers,lote,ms_paso,espera_barrera_ms,bytes_gradientes_paso,bytes_pesos_paso,segundos_validacion,perdida,exactitud_validacion")
	}
	n := float64(max(1, pasos))
	fmt.Fprintf(f, "%d,%.3f,%d,%d,%d,%d,%.2f,%.2f,%.0f,%.0f,%.3f,%.5f,%.4f\n", epoca, entrena.Seconds(), pasos, len(e.entrena),
		m.workers, e.p.Lote, entrena.Seconds()*1000/n, float64(m.espera.Microseconds())/1000/n,
		float64(m.gradBytes)/n, float64(m.pesoBytes)/n, valida.Seconds(), perdida, exactitud)
}
