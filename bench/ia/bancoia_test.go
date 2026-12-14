package main

import (
	"encoding/hex"
	"os"
	"path/filepath"
	"testing"

	"aicontroller/cable"
	"aicontroller/cubs"
)

// El cuerpo de TRAIN es el de TRAIN_REQUEST: ejemplo de maquina-estados.md §2.10.
func TestCuerpo(t *testing.T) {
	d, _ := cable.ShaDeHex("b777e46ab3028300f2705431d43950351bb16c8a3a6b129c22bfeb1a509be1db")
	o := opEntrenar{tipo: 2, arq: "emb-v1", dataset: d, epocas: 20, lote: 128, tasa: 0.01, momento: 0.9, decaimiento: 0.0005, semilla: 42}
	const esperado = "02020006656d622d763100000020b777e46ab3028300f2705431d43950351bb16c8a3a6b129c22bfeb1a509be1db" +
		"0000000000000014000000803c23d70a3f6666663a03126f000000000000002a0000"
	if got := hex.EncodeToString(o.cuerpo()); got != esperado {
		t.Errorf("\n%s\n%s", got, esperado)
	}
}

func TestPercentil(t *testing.T) {
	v := []float64{1, 2, 3, 4}
	if percentil(v, 0.5) != 2 || percentil(v, 0.99) != 4 || percentil(nil, 0.5) != 0 {
		t.Error("percentiles")
	}
}

func TestSintetico(t *testing.T) {
	ruta := filepath.Join(t.TempDir(), "s.cubs")
	if err := sintetico(ruta, 3, 4, 1); err != nil {
		t.Fatal(err)
	}
	b, _ := os.ReadFile(ruta)
	d, err := cubs.Leer(b)
	if err != nil || d.N() != 12 || d.Clases != 3 || d.Etiqueta(11) != 2 {
		t.Error(d, err)
	}
}
