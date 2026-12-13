package main

import (
	"math"
	"math/rand"
	"os"

	"aicontroller/cubs"
)

// sintetico escribe un CUBS de embeddings con "identidades" inventadas: NO SON CARAS. Cada identidad es un patrón suave
// (suma de manchas) y cada foto lo mueve, le cambia el brillo y le agrega ruido, que es lo que una red convolucional
// tiene que aprender a ignorar. Sirve para medir tiempos y comprobar que el entrenamiento aprende; sus exactitudes no
// van al informe como resultado de reconocimiento.
func sintetico(ruta string, identidades, fotos int, semilla int64) error {
	const lado, manchas = 64, 10
	r := rand.New(rand.NewSource(semilla))
	var etiquetas []int
	var pixeles [][]byte
	for id := 0; id < identidades; id++ {
		var m [manchas][4]float64 // x, y, radio, altura
		for i := range m {
			m[i] = [4]float64{8 + 48*r.Float64(), 8 + 48*r.Float64(), 3 + 7*r.Float64(), 60 * (2*r.Float64() - 1)}
		}
		for f := 0; f < fotos; f++ {
			dx, dy, escala, brillo := 6*r.Float64()-3, 6*r.Float64()-3, 0.92+0.16*r.Float64(), 0.85+0.3*r.Float64()
			px := make([]byte, lado*lado)
			for y := 0; y < lado; y++ {
				for x := 0; x < lado; x++ {
					u, v := (float64(x)-32-dx)/escala+32, (float64(y)-32-dy)/escala+32
					s := 120.0
					for _, q := range m {
						d := ((u-q[0])*(u-q[0]) + (v-q[1])*(v-q[1])) / (2 * q[2] * q[2])
						if d < 12 {
							s += q[3] * math.Exp(-d)
						}
					}
					px[y*lado+x] = byte(min(255, max(0, s*brillo+10*r.NormFloat64())))
				}
			}
			etiquetas = append(etiquetas, id)
			pixeles = append(pixeles, px)
		}
	}
	return os.WriteFile(ruta, cubs.Escribir(2, lado, lado, identidades, etiquetas, pixeles), 0o644)
}
