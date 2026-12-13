// Package cubw lee, escribe y crea modelos en el formato de pesos CUBW v2 (interfaces.md §7). No calcula la red:
// eso lo hacen los AIWorker. Un *Modelo no es seguro para escribirlo desde varias goroutines.
package cubw

import (
	"encoding/binary"
	"errors"
	"fmt"
	"math"
)

// Tipos de modelo.
const (
	Detector   = 1
	Embeddings = 2
)

// Tipos de capa y activaciones, con los números del formato.
const (
	Lineal  = 0
	Conv    = 1
	Aplanar = 2
	MaxPool = 3

	Relu      = 0
	Sigmoide  = 1
	Tanh      = 2
	Identidad = 3
)

const (
	maxDim       = 1 << 16
	maxCapas     = 1024
	maxElementos = 1 << 28
)

// Capa de la red. En Conv, Entradas son los canales de entrada y Salidas los filtros.
type Capa struct {
	Tipo, Act         int32
	Entradas, Salidas int32
	Alto, Ancho       int32 // forma de entrada (Conv y MaxPool)
	K, Paso, Relleno  int32
	Pesos, Sesgos     []float32
}

// Modelo es un archivo CUBW v2.
type Modelo struct {
	Tipo, Canales, Alto, Ancho      int32
	Normalizacion                   int32
	SalidaNormalizada               int32
	CapaSalida                      int32
	CaraMinPx, FactorEscala, NmsIoU float32 // solo detector
	Capas                           []Capa
}

// Forma es canales × alto × ancho; tras APLANAR, N × 1 × 1 con Plana.
type Forma struct {
	C, H, W int
	Plana   bool
}

// Total de elementos.
func (f Forma) Total() int { return f.C * f.H * f.W }

type lector struct {
	b   []byte
	err error
}

func (l *lector) falla(f string, a ...any) {
	if l.err == nil {
		l.err = fmt.Errorf("CUBW: "+f, a...)
	}
}

func (l *lector) i32() int32 {
	if l.err != nil {
		return 0
	}
	if len(l.b) < 4 {
		l.falla("archivo truncado")
		return 0
	}
	v := binary.BigEndian.Uint32(l.b)
	l.b = l.b[4:]
	return int32(v)
}

func (l *lector) f32() float32 { return math.Float32frombits(uint32(l.i32())) }

func (l *lector) dim(campo string) int32 {
	v := l.i32()
	if l.err == nil && (v <= 0 || v > maxDim) {
		l.falla("%s fuera de rango: %d", campo, v)
	}
	return v
}

func (l *lector) floats(n int64) []float32 {
	if l.err != nil {
		return nil
	}
	if n > maxElementos || int64(len(l.b)) < 4*n {
		l.falla("archivo truncado o capa demasiado grande")
		return nil
	}
	v := make([]float32, n)
	for i := range v {
		v[i] = math.Float32frombits(binary.BigEndian.Uint32(l.b[4*i:]))
	}
	l.b = l.b[4*n:]
	return v
}

// Leer decodifica y valida un CUBW v2: cabecera, capas, formas encadenadas y bytes sobrantes.
func Leer(b []byte) (*Modelo, error) {
	if len(b) < 8 || string(b[:4]) != "CUBW" {
		return nil, errors.New("CUBW: magia incorrecta")
	}
	l := &lector{b: b[4:]}
	if v := l.i32(); v != 2 {
		return nil, fmt.Errorf("CUBW: se esperaba la versión 2 y es %d", v)
	}
	m := &Modelo{}
	m.Tipo = l.i32()
	m.Canales, m.Alto, m.Ancho = l.dim("canales"), l.dim("alto"), l.dim("ancho")
	m.Normalizacion, m.SalidaNormalizada, m.CapaSalida = l.i32(), l.i32(), l.i32()
	if l.err == nil && (m.Tipo != Detector && m.Tipo != Embeddings || m.Normalizacion != 0 ||
		m.SalidaNormalizada != 0 && m.SalidaNormalizada != 1) {
		l.falla("cabecera inválida")
	}
	if m.Tipo == Detector {
		m.CaraMinPx, m.FactorEscala, m.NmsIoU = l.f32(), l.f32(), l.f32()
	}
	n := l.i32()
	if l.err == nil && (n < 1 || n > maxCapas) {
		l.falla("número de capas fuera de rango: %d", n)
	}
	for i := int32(0); i < n && l.err == nil; i++ {
		m.Capas = append(m.Capas, l.capa())
	}
	if l.err == nil && len(l.b) != 0 {
		l.falla("sobran %d bytes", len(l.b))
	}
	if l.err != nil {
		return nil, l.err
	}
	if m.CapaSalida < 0 || m.CapaSalida >= n {
		return nil, fmt.Errorf("CUBW: capaSalida fuera de rango: %d", m.CapaSalida)
	}
	if _, err := m.Formas(); err != nil {
		return nil, err
	}
	return m, nil
}

func (l *lector) capa() Capa {
	c := Capa{Tipo: l.i32()}
	act := func() {
		c.Act = l.i32()
		if c.Act < Relu || c.Act > Identidad {
			l.falla("activación desconocida: %d", c.Act)
		}
	}
	switch c.Tipo {
	case Conv:
		act()
		c.Entradas, c.Alto, c.Ancho = l.dim("canales"), l.dim("alto"), l.dim("ancho")
		c.Salidas, c.K, c.Paso = l.dim("salidas"), l.dim("k"), l.dim("paso")
		c.Relleno = l.i32()
		if c.Relleno < 0 || c.Relleno > maxDim {
			l.falla("relleno fuera de rango: %d", c.Relleno)
		}
		canales := int64(c.Salidas) * int64(c.Entradas)
		if canales > maxElementos || canales*int64(c.K) > maxElementos {
			l.falla("capa demasiado grande")
			return c
		}
		c.Pesos = l.floats(canales * int64(c.K) * int64(c.K))
		c.Sesgos = l.floats(int64(c.Salidas))
	case Lineal:
		act()
		c.Entradas, c.Salidas = l.dim("entradas"), l.dim("salidas")
		c.Pesos = l.floats(int64(c.Entradas) * int64(c.Salidas))
		c.Sesgos = l.floats(int64(c.Salidas))
	case MaxPool:
		c.Entradas, c.Alto, c.Ancho = l.dim("canales"), l.dim("alto"), l.dim("ancho")
		c.K, c.Paso = l.dim("k"), l.dim("paso")
	case Aplanar:
	default:
		l.falla("tipo de capa desconocido: %d", c.Tipo)
	}
	return c
}

// Escribir codifica el modelo.
func (m *Modelo) Escribir() []byte {
	b := make([]byte, 0, 64+48*len(m.Capas)+4*m.NumParametros())
	i32 := func(vs ...int32) {
		for _, v := range vs {
			b = binary.BigEndian.AppendUint32(b, uint32(v))
		}
	}
	f32 := func(vs ...float32) {
		for _, v := range vs {
			b = binary.BigEndian.AppendUint32(b, math.Float32bits(v))
		}
	}
	b = append(b, "CUBW"...)
	i32(2, m.Tipo, m.Canales, m.Alto, m.Ancho, m.Normalizacion, m.SalidaNormalizada, m.CapaSalida)
	if m.Tipo == Detector {
		f32(m.CaraMinPx, m.FactorEscala, m.NmsIoU)
	}
	i32(int32(len(m.Capas)))
	for i := range m.Capas {
		c := &m.Capas[i]
		i32(c.Tipo)
		switch c.Tipo {
		case Conv:
			i32(c.Act, c.Entradas, c.Alto, c.Ancho, c.Salidas, c.K, c.Paso, c.Relleno)
		case Lineal:
			i32(c.Act, c.Entradas, c.Salidas)
		case MaxPool:
			i32(c.Entradas, c.Alto, c.Ancho, c.K, c.Paso)
		}
		f32(c.Pesos...)
		f32(c.Sesgos...)
	}
	return b
}

// Parametros devuelve los tramos de parámetros en el orden de interfaces.md §7.3 (el de los gradientes). Son los del
// modelo, no copias.
func (m *Modelo) Parametros() [][]float32 {
	var p [][]float32
	for i := range m.Capas {
		if m.Capas[i].Pesos != nil {
			p = append(p, m.Capas[i].Pesos, m.Capas[i].Sesgos)
		}
	}
	return p
}

// NumParametros es la cantidad de f32 de un gradiente.
func (m *Modelo) NumParametros() int {
	n := 0
	for _, p := range m.Parametros() {
		n += len(p)
	}
	return n
}

// Formas devuelve la forma de salida de cada capa, o un error si una no encaja con la anterior.
func (m *Modelo) Formas() ([]Forma, error) {
	f := Forma{C: int(m.Canales), H: int(m.Alto), W: int(m.Ancho)}
	var r []Forma
	for i := range m.Capas {
		c := &m.Capas[i]
		mal := func(q string) error { return fmt.Errorf("CUBW: la capa %d %s", i, q) }
		switch c.Tipo {
		case Conv, MaxPool:
			if f.Plana || int(c.Entradas) != f.C || int(c.Alto) != f.H || int(c.Ancho) != f.W {
				return nil, mal("no encaja con la salida de la anterior")
			}
			h, w := f.H+2*int(c.Relleno)-int(c.K), f.W+2*int(c.Relleno)-int(c.K)
			if h < 0 || w < 0 {
				return nil, mal("tiene una ventana más grande que su entrada")
			}
			f.H, f.W = h/int(c.Paso)+1, w/int(c.Paso)+1
			if c.Tipo == Conv {
				f.C = int(c.Salidas)
			}
		case Aplanar:
			f = Forma{C: f.Total(), H: 1, W: 1, Plana: true}
		case Lineal:
			if !f.Plana || int(c.Entradas) != f.C {
				return nil, mal("no encaja con la salida de la anterior")
			}
			f.C = int(c.Salidas)
		}
		r = append(r, f)
	}
	return r, nil
}

// Clases es la cantidad de salidas de la última capa.
func (m *Modelo) Clases() int {
	f, err := m.Formas()
	if err != nil {
		return 0
	}
	return f[len(f)-1].Total()
}
