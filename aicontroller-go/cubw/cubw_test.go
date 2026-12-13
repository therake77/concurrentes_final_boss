package cubw

import (
	"bytes"
	"encoding/hex"
	"math"
	"strings"
	"testing"
)

// interfaces.md §7.4, copiado.
const ejemplo = "43 55 42 57 00 00 00 02 00 00 00 02 00 00 00 01 00 00 00 02 00 00 00 02 00 00 00 00 00 00 00 01 00 00 00 01 00 00 00 02 00 00 00 02 00 00 00 00 00 00 00 03 00 00 00 04 00 00 00 02 3f 80 00 00 00 00 00 00 00 00 00 00 3f 80 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00"

func TestEjemplo(t *testing.T) {
	b, _ := hex.DecodeString(strings.ReplaceAll(ejemplo, " ", ""))
	m, err := Leer(b)
	if err != nil {
		t.Fatal(err)
	}
	if m.Tipo != Embeddings || m.CapaSalida != 1 || len(m.Capas) != 2 || m.Capas[1].Pesos[3] != 1 || m.NumParametros() != 10 {
		t.Errorf("modelo inesperado: %+v", m)
	}
	if !bytes.Equal(m.Escribir(), b) {
		t.Error("reescribir no da los mismos bytes")
	}
	for i := range b {
		if _, err := Leer(b[:i]); err == nil {
			t.Fatalf("truncado a %d bytes y aceptado", i)
		}
	}
	if _, err := Leer(append(b, 0)); err == nil {
		t.Error("byte sobrante aceptado")
	}
}

func TestArquitecturas(t *testing.T) {
	for _, n := range Arquitecturas() {
		tipo, clases := Embeddings, 1000
		if arquitecturas[n].tipo == Detector {
			tipo, clases = Detector, 2
		}
		m, err := Nuevo(n, tipo, clases, 42)
		if err != nil {
			t.Fatal(n, err)
		}
		if m.Clases() != clases {
			t.Errorf("%s: %d clases", n, m.Clases())
		}
		f, _ := m.Formas()
		if tipo == Embeddings && f[m.CapaSalida].Total() != 128 {
			t.Errorf("%s: embedding de %d", n, f[m.CapaSalida].Total())
		}
		leido, err := Leer(m.Escribir())
		if err != nil || !bytes.Equal(leido.Escribir(), m.Escribir()) {
			t.Errorf("%s: ida y vuelta: %v", n, err)
		}
		otro, _ := Nuevo(n, tipo, clases, 42)
		if !bytes.Equal(otro.Escribir(), m.Escribir()) {
			t.Errorf("%s: la misma semilla da otros pesos", n)
		}
	}
	// ALGORITMO.md §9: el detector de partida tiene 41 346 parámetros.
	if d, _ := Nuevo("det-v1", Detector, 2, 1); d.NumParametros() != 41346 {
		t.Errorf("det-v1: %d parámetros", d.NumParametros())
	}
	for _, c := range []struct {
		n      string
		tipo   int
		clases int
	}{{"nada", 2, 10}, {"emb-v1", 1, 2}, {"det-v1", 1, 3}, {"emb-v1", 2, 1}} {
		if _, err := Nuevo(c.n, c.tipo, c.clases, 1); err == nil {
			t.Errorf("%v aceptada", c)
		}
	}
}

// Los primeros nextDouble de new java.util.Random(42): 0.7275636800328681, 0.6832234717598454.
func TestXavierComoJava(t *testing.T) {
	c := Capa{Tipo: Lineal, Entradas: 2, Salidas: 1}
	c.iniciar(42)
	limite := math.Sqrt(6.0 / 3)
	for i, u := range []float64{0.7275636800328681, 0.6832234717598454} {
		if e := float32((u*2 - 1) * limite); c.Pesos[i] != e {
			t.Errorf("peso %d: %v, se esperaba %v", i, c.Pesos[i], e)
		}
	}
}

func TestHeredar(t *testing.T) {
	base, _ := Nuevo("emb-mini", Embeddings, 10, 1)
	m, _ := Nuevo("emb-mini", Embeddings, 12, 2)
	ultimo := m.Capas[len(m.Capas)-1].Pesos[0]
	if err := m.Heredar(base); err != nil {
		t.Fatal(err)
	}
	if m.Capas[0].Pesos[0] != base.Capas[0].Pesos[0] || m.Capas[len(m.Capas)-1].Pesos[0] != ultimo {
		t.Error("debía copiar el cuerpo y conservar el clasificador nuevo")
	}
	otro, _ := Nuevo("emb-v1", Embeddings, 12, 2)
	if otro.Heredar(base) == nil {
		t.Error("aceptó un modelo base de otra arquitectura")
	}
}
