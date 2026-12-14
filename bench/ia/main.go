// bancoia mide el subsistema de IA: inferencia contra número de workers (D-20) y entrenamiento secuencial frente a
// distribuido según el despliegue (D-32). Ver LEEME.md.
package main

import (
	"flag"
	"fmt"
	"os"
	"runtime"
	"strconv"
	"strings"
	"time"

	"aicontroller/almacen"
	"aicontroller/cable"
)

const uso = `uso: bancoia <orden> [opciones]
  inferencia         recortes por segundo y latencia contra un despliegue en marcha
  entrenar           lanza un TRAIN en un despliegue en marcha y mide el tiempo por época
  local-inferencia   arranca controller y workers en esta PC y mide secuencial, paralelo y datos
  local-entrenar     lo mismo con el entrenamiento
  sintetico          escribe un CUBS de prueba (no son caras)
bancoia <orden> -h muestra las opciones`

type lista []string

func (l *lista) String() string     { return strings.Join(*l, ",") }
func (l *lista) Set(v string) error { *l = append(*l, strings.Split(v, ",")...); return nil }

func enteros(s string) ([]int, error) {
	var r []int
	for _, x := range strings.Split(s, ",") {
		n, err := strconv.Atoi(strings.TrimSpace(x))
		if err != nil || n < 1 {
			return nil, fmt.Errorf("lista de enteros inválida: %q", s)
		}
		r = append(r, n)
	}
	return r, nil
}

func main() {
	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, uso)
		os.Exit(2)
	}
	if err := ejecutar(os.Args[1], os.Args[2:]); err != nil {
		fmt.Fprintln(os.Stderr, "error:", err)
		os.Exit(1)
	}
}

func ejecutar(orden string, args []string) error {
	fs := flag.NewFlagSet(orden, flag.ExitOnError)
	var cs lista
	salida := fs.String("salida", "data", "carpeta de los CSV")
	esLocal := strings.HasPrefix(orden, "local-")
	red, modo := new(string), new(string)
	*red = "loopback"
	if !esLocal && orden != "sintetico" {
		fs.Var(&cs, "controller", "host:puerto de MainServer del controller (7601); se puede repetir")
		red = fs.String("red", "", "red de la medición: lan, wifi o loopback (D-18: no se mezclan)")
		modo = fs.String("modo", "datos", "etiqueta de la fila")
	}
	raiz := fs.String("raiz", "../..", "raíz del repositorio (órdenes local-*)")
	cuantos := fs.String("workers", "2,4", "cantidades de workers (órdenes local-*)")
	nucleos := fs.Int("nucleos", runtime.NumCPU(), "hilos en total, repartidos entre los workers (órdenes local-*)")

	var modelo, dataset, base *string
	oi := opInferencia{}
	oe := opEntrenar{}
	switch strings.TrimPrefix(orden, "local-") {
	case "inferencia":
		modelo = fs.String("modelo", "", "SHA-256 del modelo de embeddings (o un archivo .cubw en local-inferencia)")
		fs.IntVar(&oi.lote, "lote", 1, "recortes por EMBED (1 a 64)")
		fs.IntVar(&oi.concurrencia, "concurrencia", 16, "EMBED en vuelo a la vez")
		fs.DurationVar(&oi.calienta, "calentamiento", 3*time.Second, "espera antes de medir")
		fs.DurationVar(&oi.mide, "medicion", 20*time.Second, "duración de la medición")
	case "entrenar":
		dataset = fs.String("dataset", "", "SHA-256 del dataset importado (o un archivo .cubs en local-entrenar)")
		base = fs.String("base", "", "SHA-256 del modelo del que se parte (por omisión, desde cero)")
		fs.StringVar(&oe.arq, "arquitectura", "emb-v1", "emb-v1, emb-mini o det-v1")
		fs.IntVar(&oe.epocas, "epocas", 3, "épocas")
		fs.IntVar(&oe.lote, "lote", 128, "lote global")
		fs.Float64Var(&oe.tasa, "tasa", 0.01, "tasa de aprendizaje")
		fs.Float64Var(&oe.momento, "momento", 0.9, "momento")
		fs.Float64Var(&oe.decaimiento, "decaimiento", 0.0005, "decaimiento de los pesos")
		fs.Uint64Var(&oe.semilla, "semilla", 42, "pesos iniciales y orden de las muestras")
		fs.IntVar(&oe.workersMax, "workers-max", 0, "workers que se usan; 0 = todos")
		fs.BoolVar(&oe.secuencial, "secuencial", false, "un worker con un hilo")
		fs.Uint64Var(&oe.trabajo, "trabajo", 0, "jobId (por omisión, la hora)")
	case "sintetico":
		archivo := fs.String("archivo", "sintetico.cubs", "archivo que se escribe")
		ids := fs.Int("identidades", 100, "identidades")
		fotos := fs.Int("fotos", 20, "fotos por identidad")
		semilla := fs.Int64("semilla", 1, "semilla")
		fs.Parse(args)
		return sintetico(*archivo, *ids, *fotos, *semilla)
	default:
		fmt.Fprintln(os.Stderr, uso)
		os.Exit(2)
	}
	fs.Parse(args)
	if fs.NArg() > 0 {
		return fmt.Errorf("argumento inesperado: %s", fs.Arg(0))
	}
	if !esLocal && len(cs) == 0 {
		return fmt.Errorf("falta --controller")
	}
	if !esLocal && *red == "" {
		return fmt.Errorf("falta --red (lan, wifi o loopback)")
	}
	oi.controllers, oi.red, oi.modo, oi.salida = cs, *red, *modo, *salida
	oe.controllers, oe.red, oe.modo, oe.salida = cs, *red, *modo, *salida
	oe.tipo = 2
	if strings.HasPrefix(oe.arq, "det") {
		oe.tipo = 1
	}
	if modelo != nil && (oi.lote < 1 || oi.lote > 64 || oi.concurrencia < 1) {
		return fmt.Errorf("--lote va de 1 a 64 y --concurrencia es al menos 1")
	}
	if base != nil && *base != "" {
		s, err := cable.ShaDeHex(*base)
		if err != nil {
			return err
		}
		oe.base = &s
	}
	lista, err := enteros(*cuantos)
	if err != nil {
		return err
	}

	switch orden {
	case "inferencia":
		if oi.modelo, err = cable.ShaDeHex(*modelo); err != nil {
			return err
		}
		return inferencia(oi)
	case "entrenar":
		if oe.dataset, err = cable.ShaDeHex(*dataset); err != nil {
			return err
		}
		_, err := entrenar(oe)
		return err
	case "local-inferencia":
		return local(*raiz, *salida, configuraciones(lista, *nucleos), func(d *despliegue, c configuracion, a *almacen.Almacen) error {
			o := oi
			if o.modelo, _, err = a.Importar(*modelo); err != nil {
				return err
			}
			o.controllers, o.modo = []string{d.dirMS}, c.modo
			return inferencia(o)
		})
	default: // local-entrenar
		var sec float64
		return local(*raiz, *salida, configuraciones(lista, *nucleos), func(d *despliegue, c configuracion, a *almacen.Almacen) error {
			o := oe
			if o.dataset, _, err = a.Importar(*dataset); err != nil {
				return err
			}
			o.controllers, o.modo, o.secuencial = []string{d.dirMS}, c.modo, c.secuencial
			r, err := entrenar(o)
			if err != nil {
				return err
			}
			if c.secuencial {
				sec = r.porEpoca
			}
			hilos := c.workers * c.hilos
			fmt.Printf("%s: aceleración %.2f con %d hilos, eficiencia %.2f\n\n", c.modo, sec/r.porEpoca, hilos, sec/r.porEpoca/float64(hilos))
			return nil
		})
	}
}
