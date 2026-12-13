package control

import (
	"context"
	"encoding/binary"
	"fmt"
	"log"
	"math"
	"sort"
	"time"

	"aicontroller/cable"
)

// ---------- la parte del despacho que usa el entrenamiento ----------

// abrirEntrenamiento dirige a b los eventos de gradientes.
func (d *despacho) abrirEntrenamiento(b *buzon) {
	d.mu.Lock()
	d.oyente = b
	d.mu.Unlock()
}

// cerrarEntrenamiento devuelve los workers a la inferencia y les hace olvidar el trabajo.
func (d *despacho) cerrarEntrenamiento(jobId uint64) {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.oyente = nil
	for _, w := range d.ordenados() {
		if w.rol != rolGradientes {
			continue
		}
		w.grad = nil
		for id, t := range w.enVuelo {
			if t.trozos == nil {
				delete(w.enVuelo, id)
			}
		}
		w.rol = rolEmbeddings
		w.con.enviar(cable.WCancel, new(cable.Escritor).U64(jobId))
		w.con.enviar(cable.WRole, new(cable.Escritor).U8(w.rol).U16(0))
	}
	d.repartir()
}

// reservar completa hasta max workers con rol de gradientes (0 = todos) y los devuelve ordenados por id. Los que ya
// entrenan siguen; entre los libres, primero los de más hilos. Un worker que entrena sigue atendiendo EMBED si no
// queda ninguno dedicado: entrenar no detiene el reconocimiento (D-11).
func (d *despacho) reservar(max, hilos int) []*worker {
	d.mu.Lock()
	defer d.mu.Unlock()
	var r, libres []*worker
	for _, w := range d.ordenados() {
		if w.rol == rolGradientes {
			r = append(r, w)
		} else {
			libres = append(libres, w)
		}
	}
	sort.SliceStable(libres, func(i, j int) bool { return libres[i].hilos > libres[j].hilos })
	for _, w := range libres {
		if max > 0 && len(r) >= max {
			break
		}
		w.rol = rolGradientes
		w.con.enviar(cable.WRole, new(cable.Escritor).U8(w.rol).U16(uint16(hilos)))
		r = append(r, w)
	}
	sort.Slice(r, func(i, j int) bool { return r[i].id < r[j].id })
	return r
}

// enviarGrad encola las tramas para el worker; salen cuando tenga un crédito. armar recibe el taskId.
func (d *despacho) enviarGrad(w *worker, armar func(id uint64) [][]byte) (uint64, bool) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if !w.vivo {
		return 0, false
	}
	id := d.siguiente()
	w.grad = append(w.grad, &tarea{id: id, tramas: armar(id)})
	d.repartir()
	return id, true
}

// abandonar una tarea de gradientes: su resultado, si llega, se descarta.
func (d *despacho) abandonar(w *worker, id uint64) {
	d.mu.Lock()
	defer d.mu.Unlock()
	delete(w.enVuelo, id)
	for i, t := range w.grad {
		if t.id == id {
			w.grad = append(w.grad[:i:i], w.grad[i+1:]...)
			break
		}
	}
	d.repartir()
}

func (d *despacho) resultadoGrad(w *worker, carga []byte) error {
	l := cable.NuevoLector(carga)
	id := l.U64()
	l.U32()
	l.U16()
	l.F32()
	l.U32()
	parte, total := l.U32(), l.U32()
	l.Bytes()
	if err := l.Fin(); err != nil {
		return err
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	if t := w.enVuelo[id]; t == nil || t.trozos != nil {
		return nil
	}
	if parte+1 >= total {
		delete(w.enVuelo, id)
		d.repartir()
	}
	if d.oyente != nil {
		d.oyente.poner(eventoGrad{taskId: id, w: w, carga: carga})
	}
	return nil
}

// ---------- un paso del paralelismo de datos ----------

// muestra de entrenamiento ya aumentada.
type muestra struct {
	etiqueta uint32
	pixeles  []byte
}

// equipo calcula gradientes sobre un lote con los workers reservados. Lo usa solo la goroutine del entrenamiento.
type equipo struct {
	d         *despacho
	buzon     *buzon
	jobId     uint64
	max       int // workers; 0 = todos
	hilos     int // por worker; 0 = todos
	plazo     time.Duration
	parametro int // cantidad de parámetros

	pasoDe    map[*worker]uint32 // pesos que ya tiene cada uno
	velocidad map[string]float64 // muestras por ms, medida en pasos anteriores
	avisado   bool
}

// medidas de un paso, para la comparación de D-32.
type medidas struct {
	perdida   float64
	aciertos  int
	workers   int
	espera    time.Duration // media de lo que cada worker esperó al más lento (la barrera)
	gradBytes int64
	pesoBytes int64
}

type sublote struct {
	muestras []muestra
	para     *worker
	grad     []byte
	perdida  float64
	aciertos int
	fin      time.Time
}

type envio struct {
	lote  *sublote
	w     *worker
	desde time.Time
	parte uint32
	grad  []byte
}

// repartirLote divide el lote en proporción a la velocidad de cada worker (la primera vez, a sus hilos), sin pasar de
// lo que cabe en una trama.
func (q *equipo) repartirLote(ms []muestra, ws []*worker) []*sublote {
	v, total := make([]float64, len(ws)), 0.0
	conocidos, suma := 0, 0.0
	for _, w := range ws {
		if x := q.velocidad[w.id]; x > 0 {
			conocidos++
			suma += x / float64(max(1, w.hilos))
		}
	}
	for i, w := range ws {
		if v[i] = q.velocidad[w.id]; v[i] == 0 {
			v[i] = float64(max(1, w.hilos))
			if conocidos > 0 { // en las mismas unidades que los medidos
				v[i] *= suma / float64(conocidos)
			}
		}
		total += v[i]
	}
	tope := (cable.MaxCarga - 64) / (8 + len(ms[0].pixeles))
	var r []*sublote
	ini, acum := 0, 0.0
	for i, w := range ws {
		acum += v[i]
		fin := int(math.Round(float64(len(ms)) * acum / total))
		if i == len(ws)-1 {
			fin = len(ms)
		}
		for ini < fin {
			n := min(fin-ini, tope)
			r = append(r, &sublote{muestras: ms[ini : ini+n], para: w})
			ini += n
		}
	}
	return r
}

// calcular reparte el lote, espera a todos los sublotes y deja en grad la suma de los gradientes (si no es nil). Lo que
// tenía un worker que cae o no responde pasa a otro. La suma recorre los sublotes en orden, así no depende de quién
// termine primero.
func (q *equipo) calcular(ctx context.Context, paso uint32, pesos [][]byte, ms []muestra, grad []float64) (medidas, error) {
	var m medidas
	var ws []*worker
	for {
		if ws = q.d.reservar(q.max, q.hilos); len(ws) > 0 {
			break
		}
		if !q.avisado {
			log.Printf("entrenamiento: no hay workers; se espera a que se conecte alguno")
			q.avisado = true
		}
		select {
		case <-ctx.Done():
			return m, ctx.Err()
		case <-time.After(200 * time.Millisecond):
		}
	}
	q.avisado = false
	m.workers = len(ws)
	lotes := q.repartirLote(ms, ws)
	pendientes := append([]*sublote(nil), lotes...)
	activos := map[uint64]*envio{}
	fallos, hechos := 0, 0
	reloj := time.NewTicker(250 * time.Millisecond)
	defer reloj.Stop()

	for hechos < len(lotes) {
		ocupado := map[*worker]bool{}
		for _, e := range activos {
			ocupado[e.w] = true
		}
		for _, w := range ws {
			if ocupado[w] || len(pendientes) == 0 {
				continue
			}
			// El suyo, o uno que haya quedado sin dueño.
			i := 0
			for j, l := range pendientes {
				if l.para == w {
					i = j
					break
				}
			}
			l := pendientes[i]
			conPesos := q.pasoDe[w] != paso
			id, ok := q.d.enviarGrad(w, func(id uint64) [][]byte {
				e := new(cable.Escritor).U64(id).U64(q.jobId).U32(paso).U16(uint16(len(l.muestras)))
				for _, x := range l.muestras {
					e.U32(x.etiqueta).Bytes(x.pixeles)
				}
				t := cable.Codificar(cable.WTaskGrad, e.Carga())
				if conPesos {
					return append(pesos[:len(pesos):len(pesos)], t)
				}
				return [][]byte{t}
			})
			if !ok {
				continue // cayó: ws se renueva abajo
			}
			if conPesos {
				q.pasoDe[w] = paso
				for _, p := range pesos {
					m.pesoBytes += int64(len(p))
				}
			}
			pendientes = append(pendientes[:i:i], pendientes[i+1:]...)
			activos[id] = &envio{lote: l, w: w, desde: time.Now()}
		}

		select {
		case <-ctx.Done():
			for id, e := range activos {
				q.d.abandonar(e.w, id)
			}
			return m, ctx.Err()
		case <-q.buzon.hay:
		case ahora := <-reloj.C:
			for id, e := range activos {
				if ahora.Sub(e.desde) > q.plazo {
					log.Printf("entrenamiento: %s no respondió en %v; su sublote se reenvía", e.w.id, q.plazo)
					q.d.abandonar(e.w, id)
					delete(activos, id)
					pendientes = append(pendientes, e.lote)
					q.velocidad[e.w.id] /= 4
				}
			}
			ws = q.d.reservar(q.max, q.hilos)
		}
		for _, ev := range q.buzon.sacar() {
			if ev.caido {
				delete(q.pasoDe, ev.w)
				for id, e := range activos {
					if e.w == ev.w {
						delete(activos, id)
						pendientes = append(pendientes, e.lote)
					}
				}
				ws = q.d.reservar(q.max, q.hilos)
				continue
			}
			e := activos[ev.taskId]
			if e == nil {
				continue
			}
			motivo := ev.msg
			if ev.codigo == 0 {
				completo, err := e.recibir(ev.carga, 4*q.parametro)
				if err == nil {
					if completo {
						delete(activos, ev.taskId)
						hechos++
						m.gradBytes += int64(len(e.grad))
						q.medir(e)
					}
					continue
				}
				motivo = err.Error()
				q.d.abandonar(e.w, ev.taskId)
			}
			delete(activos, ev.taskId)
			pendientes = append(pendientes, e.lote)
			delete(q.pasoDe, e.w)
			if fallos++; fallos >= 5 {
				for id, e := range activos {
					q.d.abandonar(e.w, id)
				}
				return m, fmt.Errorf("el worker %s no pudo calcular: %s", e.w.id, motivo)
			}
		}
	}

	var ultimo time.Time
	for _, l := range lotes {
		if l.fin.After(ultimo) {
			ultimo = l.fin
		}
	}
	for _, l := range lotes {
		m.espera += ultimo.Sub(l.fin) / time.Duration(len(lotes))
		m.perdida += l.perdida
		m.aciertos += l.aciertos
		if grad != nil {
			for i := range grad {
				grad[i] += float64(math.Float32frombits(binary.BigEndian.Uint32(l.grad[4*i:])))
			}
		}
	}
	return m, nil
}

// recibir una parte de W_RESULT_GRAD; true con la última.
func (e *envio) recibir(carga []byte, esperados int) (bool, error) {
	l := cable.NuevoLector(carga)
	l.U64()
	l.U32()
	n, perdida, aciertos := int(l.U16()), l.F32(), l.U32()
	parte, total := l.U32(), l.U32()
	datos := l.Bytes()
	if l.Err != nil || parte != e.parte || parte >= total || n != len(e.lote.muestras) || len(e.grad)+len(datos) > esperados {
		return false, fmt.Errorf("W_RESULT_GRAD inconsistente (parte %d de %d)", parte, total)
	}
	e.parte++
	if total == 1 {
		e.grad = datos
	} else {
		e.grad = append(e.grad, datos...)
	}
	if e.parte < total {
		return false, nil
	}
	if len(e.grad) != esperados {
		return false, fmt.Errorf("gradiente de %d bytes y se esperaban %d", len(e.grad), esperados)
	}
	e.lote.grad, e.lote.perdida, e.lote.aciertos, e.lote.fin = e.grad, float64(perdida), int(aciertos), time.Now()
	return true, nil
}

func (q *equipo) medir(e *envio) {
	v := float64(len(e.lote.muestras)) / max(0.05, float64(time.Since(e.desde).Microseconds())/1000)
	if a := q.velocidad[e.w.id]; a > 0 {
		v = 0.7*a + 0.3*v
	}
	q.velocidad[e.w.id] = v
}
