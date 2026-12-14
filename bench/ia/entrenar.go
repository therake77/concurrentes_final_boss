package main

import (
	"errors"
	"fmt"
	"path/filepath"
	"strconv"
	"time"

	"aicontroller/cable"
)

type opEntrenar struct {
	controllers []string
	tipo        int
	secuencial  bool
	arq         string
	dataset     cable.Sha
	base        *cable.Sha
	epocas      int
	lote        int
	tasa        float64
	momento     float64
	decaimiento float64
	semilla     uint64
	workersMax  int
	red, modo   string
	salida      string
	trabajo     uint64
}

func (o opEntrenar) cuerpo() []byte {
	e := new(cable.Escritor).U8(uint8(o.tipo))
	if o.secuencial {
		e.U8(1)
	} else {
		e.U8(2)
	}
	e.Str(o.arq).Sha(o.dataset)
	if o.base != nil {
		e.Bytes(o.base[:])
	} else {
		e.Bytes(nil)
	}
	return e.U32(uint32(o.epocas)).U32(uint32(o.lote)).F32(float32(o.tasa)).F32(float32(o.momento)).
		F32(float32(o.decaimiento)).U64(o.semilla).U16(uint16(o.workersMax)).Carga()
}

type resultado struct {
	modelo    cable.Sha
	porEpoca  float64 // segundos; media sin la primera si hay más de una
	perdida   float32
	exactitud float32
	workers   int
}

// entrenar pide un TRAIN directamente al controller, sin pasar por el log: sirve para las mediciones de D-32. El modelo
// no queda activo en ningún MainServer por esto (salvo que haya uno conectado: recibe MODEL_READY y lo activa).
func entrenar(o opEntrenar) (resultado, error) {
	var r resultado
	if o.trabajo == 0 {
		o.trabajo = uint64(time.Now().UnixMilli())
	}
	k, err := conectar(o.controllers[0], "banco")
	if err != nil {
		return r, err
	}
	defer k.c.Close()
	if r.workers = k.workers; o.secuencial {
		r.workers = 1
	} else if o.workersMax > 0 {
		r.workers = min(k.workers, o.workersMax)
	}
	a, err := k.pedir(cable.Train, func(id uint64) *cable.Escritor {
		return new(cable.Escritor).U64(id).U64(o.trabajo).Bytes(o.cuerpo())
	}, 10*time.Second)
	if err != nil {
		return r, err
	}
	if a.tipo != cable.TrainAck {
		return r, fmt.Errorf("respuesta inesperada 0x%02x", a.tipo)
	}
	fmt.Printf("%s: trabajo %d, %d workers, lote %d\n", o.modo, o.trabajo, r.workers, o.lote)
	var inicio, primera time.Time
	for av := range k.avisos {
		l := cable.NuevoLector(av.carga)
		if l.U64() != o.trabajo {
			continue
		}
		if av.tipo == cable.ModelReady {
			l.U8()
			r.modelo = l.Sha()
			total := time.Since(inicio).Seconds()
			fmt.Printf("%s: %.2f s por época, pérdida %.4f, exactitud %.3f, modelo %s\n", o.modo, r.porEpoca, r.perdida, r.exactitud, r.modelo)
			return r, fila(filepath.Join(o.salida, "entrenamiento.csv"),
				[]string{"fecha", "red", "modo", "workers", "lote", "epocas", "segundos_total", "segundos_por_epoca", "perdida", "exactitud_validacion", "modelo", "trabajo"},
				[]string{time.Now().Format(time.RFC3339), o.red, o.modo, strconv.Itoa(r.workers), strconv.Itoa(o.lote), strconv.Itoa(o.epocas),
					f2(total), strconv.FormatFloat(r.porEpoca, 'f', 3, 64), strconv.FormatFloat(float64(r.perdida), 'f', 4, 32),
					strconv.FormatFloat(float64(r.exactitud), 'f', 4, 32), r.modelo.String(), strconv.FormatUint(o.trabajo, 10)})
		}
		estado, epoca, epocas := l.U8(), int(l.U32()), int(l.U32())
		r.perdida, r.exactitud = l.F32(), l.F32()
		switch {
		case estado == 3 || estado == 4:
			return r, errors.New("el trabajo terminó con error: ver el registro del controller")
		case estado == 1 && epoca == 0:
			inicio = time.Now()
		case estado == 1:
			// La primera no entra en la media si hay más: reparte los lotes sin conocer la velocidad de cada worker.
			if epoca == 1 {
				primera = time.Now()
				r.porEpoca = primera.Sub(inicio).Seconds()
			} else {
				r.porEpoca = time.Since(primera).Seconds() / float64(epoca-1)
			}
			fmt.Printf("  época %d de %d: pérdida %.4f, exactitud %.3f\n", epoca, epocas, r.perdida, r.exactitud)
		}
	}
	return r, errors.New("se cortó la conexión con el controller")
}
