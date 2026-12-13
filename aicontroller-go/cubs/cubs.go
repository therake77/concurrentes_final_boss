// Package cubs lee datasets CUBS v1 (interfaces.md §7.5). Un *Dataset no cambia después de leerlo: se puede usar
// desde varias goroutines.
package cubs

import (
	"encoding/binary"
	"errors"
	"fmt"
)

const cabecera = 28

// Dataset en memoria; las muestras apuntan al archivo leído.
type Dataset struct {
	Tipo, Alto, Ancho, Clases int
	n                         int
	b                         []byte
}

// Leer valida la cabecera, el largo exacto y que cada etiqueta esté en rango.
func Leer(b []byte) (*Dataset, error) {
	if len(b) < cabecera || string(b[:4]) != "CUBS" {
		return nil, errors.New("CUBS: magia incorrecta")
	}
	campo := func(i int) int { return int(int32(binary.BigEndian.Uint32(b[4+4*i:]))) }
	if v := campo(0); v != 1 {
		return nil, fmt.Errorf("CUBS: versión incompatible %d", v)
	}
	d := &Dataset{Tipo: campo(1), Alto: campo(2), Ancho: campo(3), Clases: campo(4), n: campo(5), b: b[cabecera:]}
	if d.Tipo != 1 && d.Tipo != 2 || d.Alto < 1 || d.Ancho < 1 || d.Alto > 1024 || d.Ancho > 1024 || d.Clases < 1 || d.n < 1 {
		return nil, errors.New("CUBS: cabecera inválida")
	}
	if int64(len(d.b)) != int64(d.n)*int64(d.largo()) {
		return nil, fmt.Errorf("CUBS: se esperaban %d muestras de %d bytes y hay %d bytes", d.n, d.largo(), len(d.b))
	}
	for i := 0; i < d.n; i++ {
		if e := d.Etiqueta(i); e < 0 || e >= d.Clases {
			return nil, fmt.Errorf("CUBS: la muestra %d tiene la etiqueta %d de %d clases", i, e, d.Clases)
		}
	}
	return d, nil
}

func (d *Dataset) largo() int { return 4 + d.Alto*d.Ancho }

// N es la cantidad de muestras.
func (d *Dataset) N() int { return d.n }

// Etiqueta de la muestra i.
func (d *Dataset) Etiqueta(i int) int { return int(int32(binary.BigEndian.Uint32(d.b[i*d.largo():]))) }

// Pixeles de la muestra i (no modificar).
func (d *Dataset) Pixeles(i int) []byte {
	ini := i*d.largo() + 4
	return d.b[ini : ini+d.Alto*d.Ancho : ini+d.Alto*d.Ancho]
}

// Escribir arma un archivo CUBS v1.
func Escribir(tipo, alto, ancho, clases int, etiquetas []int, pixeles [][]byte) []byte {
	b := make([]byte, 0, cabecera+len(etiquetas)*(4+alto*ancho))
	b = append(b, "CUBS"...)
	for _, v := range []int{1, tipo, alto, ancho, clases, len(etiquetas)} {
		b = binary.BigEndian.AppendUint32(b, uint32(v))
	}
	for i, e := range etiquetas {
		b = binary.BigEndian.AppendUint32(b, uint32(e))
		b = append(b, pixeles[i]...)
	}
	return b
}
