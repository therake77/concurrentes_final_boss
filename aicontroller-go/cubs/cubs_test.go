package cubs

import (
	"bytes"
	"testing"
)

func TestIdaYVuelta(t *testing.T) {
	px := [][]byte{{1, 2, 3, 4, 5, 6}, {7, 8, 9, 10, 11, 12}}
	b := Escribir(2, 2, 3, 5, []int{4, 0}, px)
	d, err := Leer(b)
	if err != nil {
		t.Fatal(err)
	}
	if d.N() != 2 || d.Clases != 5 || d.Etiqueta(0) != 4 || d.Etiqueta(1) != 0 || !bytes.Equal(d.Pixeles(1), px[1]) {
		t.Errorf("dataset inesperado: %+v", d)
	}
	if _, err := Leer(b[:len(b)-1]); err == nil {
		t.Error("truncado aceptado")
	}
	if _, err := Leer(Escribir(2, 2, 3, 5, []int{5, 0}, px)); err == nil {
		t.Error("etiqueta fuera de rango aceptada")
	}
}
