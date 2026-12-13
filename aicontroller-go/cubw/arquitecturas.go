package cubw

import (
	"fmt"
	"math"
	"sort"
	"strings"
)

// Arquitecturas que acepta TRAIN_REQUEST (maquina-estados.md §2.10: "preset del controller"). Notación, la misma de
// detector-rust/ALGORITMO.md §9, separada por comas:
//
//	c<filtros>k<k>[s<paso>][r<relleno>]  convolución con ReLU
//	p<k>                                 max pooling de k×k y paso k
//	f                                    aplanar
//	l<n>                                 densa con ReLU
//	e<n>                                 capa de embedding: densa sin activación; es la capaSalida
//	l*                                   densa de clasificación sin activación: una salida por clase del dataset
//
// PROVISIONAL: emb-v1 es una arquitectura de partida. Falta validarla con PyTorch sobre CelebA (D-23, D-35).
// Cambiarla es cambiar esta tabla: no toca ni el protocolo ni a los workers.
var arquitecturas = map[string]struct {
	tipo int32
	red  string
}{
	"emb-v1":   {Embeddings, "c16k3r1,p2,c32k3r1,p2,c64k3r1,p2,c128k3r1,p2,f,e128,l*"},
	"emb-mini": {Embeddings, "c8k5s2r2,p2,c16k3r1,p2,f,e128,l*"}, // para pruebas y demostraciones rápidas
	"det-v1":   {Detector, "c16k3,p2,c32k4,p2,f,l64,l*"},         // ALGORITMO.md §9
}

// Arquitecturas lista los nombres conocidos.
func Arquitecturas() []string {
	var n []string
	for k := range arquitecturas {
		n = append(n, k)
	}
	sort.Strings(n)
	return n
}

// Nuevo crea un modelo de la arquitectura dada con pesos iniciales (Xavier con java.util.Random, como
// cc4p1.nn.Model): la misma semilla da siempre los mismos pesos.
func Nuevo(arquitectura string, tipo, clases int, semilla uint64) (*Modelo, error) {
	a, ok := arquitecturas[arquitectura]
	if !ok {
		return nil, fmt.Errorf("arquitectura desconocida %q; hay %s", arquitectura, strings.Join(Arquitecturas(), ", "))
	}
	if int(a.tipo) != tipo {
		return nil, fmt.Errorf("la arquitectura %s es de tipo %d y se pidió %d", arquitectura, a.tipo, tipo)
	}
	if clases < 2 || clases > maxDim || tipo == Detector && clases != 2 {
		return nil, fmt.Errorf("cantidad de clases inválida: %d", clases)
	}
	m := &Modelo{Tipo: a.tipo, Canales: 1, Alto: 64, Ancho: 64, SalidaNormalizada: 1}
	if a.tipo == Detector {
		m.Alto, m.Ancho, m.SalidaNormalizada = 24, 24, 0
		m.CaraMinPx, m.FactorEscala, m.NmsIoU = 40, 1.25, 0.3
	}
	if err := m.construir(a.red, clases); err != nil {
		return nil, fmt.Errorf("arquitectura %s: %w", arquitectura, err)
	}
	for i := range m.Capas {
		m.Capas[i].iniciar(subSemilla(int32(semilla^semilla>>32), i))
	}
	return m, nil
}

func (m *Modelo) construir(red string, clases int) error {
	f := Forma{C: int(m.Canales), H: int(m.Alto), W: int(m.Ancho)}
	for i, t := range strings.Split(red, ",") {
		c := Capa{Entradas: int32(f.C), Alto: int32(f.H), Ancho: int32(f.W), Paso: 1}
		switch t[0] {
		case 'c':
			c.Tipo = Conv
			for resto := t; resto != ""; {
				var n int32
				if _, err := fmt.Sscanf(resto[1:], "%d", &n); err != nil {
					return fmt.Errorf("no se entiende %q", t)
				}
				switch resto[0] {
				case 'c':
					c.Salidas = n
				case 'k':
					c.K = n
				case 's':
					c.Paso = n
				case 'r':
					c.Relleno = n
				default:
					return fmt.Errorf("no se entiende %q", t)
				}
				resto = strings.TrimLeft(resto[1:], "0123456789")
			}
		case 'p':
			c.Tipo = MaxPool
			if _, err := fmt.Sscanf(t, "p%d", &c.K); err != nil {
				return fmt.Errorf("no se entiende %q", t)
			}
			c.Paso = c.K
		case 'f':
			c = Capa{Tipo: Aplanar}
		case 'l', 'e':
			c = Capa{Tipo: Lineal, Entradas: int32(f.C)}
			if t == "l*" {
				c.Salidas, c.Act = int32(clases), Identidad
			} else if _, err := fmt.Sscanf(t[1:], "%d", &c.Salidas); err != nil {
				return fmt.Errorf("no se entiende %q", t)
			}
			if t[0] == 'e' {
				c.Act = Identidad
				m.CapaSalida = int32(i)
			}
		default:
			return fmt.Errorf("no se entiende %q", t)
		}
		m.Capas = append(m.Capas, c)
		fs, err := m.Formas()
		if err != nil {
			return err
		}
		f = fs[i]
	}
	if m.Tipo == Detector {
		m.CapaSalida = int32(len(m.Capas) - 1)
	}
	return nil
}

// Como Model.subSemilla de Java (y Modelo::subSemilla en C++): aritmética de int con desborde.
func subSemilla(semilla int32, capa int) int32 {
	h := uint32(semilla) + uint32(capa)*0x9E3779B9
	h = (h ^ h>>16) * 0x85EBCA6B
	h = (h ^ h>>13) * 0xC2B2AE35
	return int32(h ^ h>>16)
}

// iniciar: Xavier uniforme en los pesos y sesgos en cero.
func (c *Capa) iniciar(semilla int32) {
	var filas, cols int
	switch c.Tipo {
	case Conv:
		filas, cols = int(c.Salidas), int(c.Entradas*c.K*c.K)
	case Lineal:
		filas, cols = int(c.Entradas), int(c.Salidas)
	default:
		return
	}
	c.Pesos, c.Sesgos = make([]float32, filas*cols), make([]float32, c.Salidas)
	const mult, mascara = 0x5DEECE66D, 1<<48 - 1 // java.util.Random
	s := (uint64(int64(semilla)) ^ mult) & mascara
	next := func(bits uint) int64 {
		s = (s*mult + 0xB) & mascara
		return int64(int32(s >> (48 - bits)))
	}
	limite := math.Sqrt(6 / float64(filas+cols))
	for i := range c.Pesos {
		alto := next(26) << 27
		u := float64(alto+next(27)) * (1.0 / (1 << 53))
		c.Pesos[i] = float32((u*2 - 1) * limite)
	}
}

// Heredar copia de base los parámetros para seguir entrenando. Las capas deben tener las mismas formas, salvo la de
// clasificación: si cambia la cantidad de identidades, esa se queda con sus pesos iniciales.
func (m *Modelo) Heredar(base *Modelo) error {
	if m.Tipo != base.Tipo || len(m.Capas) != len(base.Capas) || m.CapaSalida != base.CapaSalida ||
		m.Alto != base.Alto || m.Ancho != base.Ancho {
		return fmt.Errorf("el modelo base no es de la misma arquitectura")
	}
	for i := range m.Capas {
		a, b := &m.Capas[i], &base.Capas[i]
		ultima := i == len(m.Capas)-1 && m.Tipo == Embeddings
		igual := a.Tipo == b.Tipo && a.Act == b.Act && a.K == b.K && a.Paso == b.Paso && a.Relleno == b.Relleno &&
			len(a.Pesos) == len(b.Pesos) && len(a.Sesgos) == len(b.Sesgos)
		if igual {
			copy(a.Pesos, b.Pesos)
			copy(a.Sesgos, b.Sesgos)
		} else if !ultima {
			return fmt.Errorf("el modelo base no es de la misma arquitectura: difiere la capa %d", i)
		}
	}
	return nil
}
