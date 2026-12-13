// AIController: plano de control del subsistema de IA (arquitectura.md §2.3, D-9).
//
//	aicontroller servir --id A --datos data/ai-A
//	aicontroller importar --datos data/ai-A modelo.cubw dataset.cubs ...
//	aicontroller listar --datos data/ai-A
//	aicontroller exportar --datos data/ai-A <sha256> <archivo>
package main

import (
	"flag"
	"fmt"
	"log"
	"os"
	"os/signal"
	"syscall"

	"aicontroller/almacen"
	"aicontroller/cable"
	"aicontroller/control"
	"aicontroller/cubw"
)

const uso = `uso: aicontroller <orden> [opciones]
  servir     arranca el controller
  importar   guarda modelos (CUBW v2) y datasets (CUBS v1); se puede con el controller en marcha
  listar     modelos y datasets guardados
  exportar   copia un blob a un archivo: exportar <sha256> <archivo>
aicontroller <orden> -h muestra las opciones de cada orden`

func main() {
	log.SetFlags(log.Ltime | log.Lmicroseconds)
	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, uso)
		os.Exit(2)
	}
	orden, args := os.Args[1], os.Args[2:]
	ordenes := map[string]func([]string) error{"servir": servir, "importar": importar, "listar": listar, "exportar": exportar}
	f, ok := ordenes[orden]
	if !ok {
		fmt.Fprintln(os.Stderr, uso)
		if orden == "-h" || orden == "--help" || orden == "ayuda" {
			return
		}
		os.Exit(2)
	}
	if err := f(args); err != nil {
		fmt.Fprintln(os.Stderr, "error:", err)
		os.Exit(1)
	}
}

func servir(args []string) error {
	c := control.PorDefecto()
	fs := flag.NewFlagSet("servir", flag.ExitOnError)
	fs.StringVar(&c.Id, "id", c.Id, "A o B: A entrena; B lo reemplaza si A calla (interfaces.md §8)")
	fs.StringVar(&c.Datos, "datos", "", "carpeta del almacén (por omisión data/aicontroller-<id>)")
	fs.StringVar(&c.Host, "host", c.Host, "dirección en la que escucha")
	fs.IntVar(&c.PuertoMS, "puerto-ms", c.PuertoMS, "puerto para los MainServer")
	fs.IntVar(&c.PuertoWorkers, "puerto-workers", c.PuertoWorkers, "puerto para los AIWorker")
	fs.IntVar(&c.PuertoPar, "puerto-par", c.PuertoPar, "puerto para el otro controller")
	fs.StringVar(&c.Par, "par", "", "host:puerto del otro controller; basta con ponerlo en uno de los dos")
	fs.DurationVar(&c.SilencioPar, "silencio-par", c.SilencioPar, "si el otro controller calla este tiempo, se adoptan sus entrenamientos")
	fs.IntVar(&c.ColaRecortes, "cola", c.ColaRecortes, "recortes en espera antes de responder BUSY")
	fs.IntVar(&c.LoteEmbed, "lote-embed", c.LoteEmbed, "recortes por tarea: un EMBED mayor se reparte y los chicos que esperan se juntan")
	fs.DurationVar(&c.PlazoTarea, "plazo-tarea", c.PlazoTarea, "una tarea sin respuesta en este tiempo se reenvía")
	fs.DurationVar(&c.PlazoDescarga, "plazo-descarga", c.PlazoDescarga, "un modelo viejo sin pedidos en este tiempo se descarga")
	fs.Parse(args)
	if fs.NArg() != 0 {
		return fmt.Errorf("argumento inesperado: %s", fs.Arg(0))
	}
	if c.Datos == "" {
		c.Datos = "data/aicontroller-" + c.Id
	}
	if c.LoteEmbed < 1 || c.LoteEmbed > 64 || c.ColaRecortes < 64 {
		return fmt.Errorf("--lote-embed va de 1 a 64 y --cola es al menos 64")
	}
	s, err := control.Nuevo(c)
	if err != nil {
		return err
	}
	if err := s.Iniciar(); err != nil {
		return err
	}
	fin := make(chan os.Signal, 1)
	signal.Notify(fin, os.Interrupt, syscall.SIGTERM)
	<-fin
	log.Print("cerrando")
	s.Cerrar()
	return nil
}

func abrir(nombre string, args []string) (*almacen.Almacen, []string, error) {
	fs := flag.NewFlagSet(nombre, flag.ExitOnError)
	datos := fs.String("datos", "data/aicontroller-A", "carpeta del almacén del controller")
	fs.Parse(args)
	a, err := almacen.Abrir(*datos)
	return a, fs.Args(), err
}

var nombreClase = map[almacen.Clase]string{almacen.Modelo: "modelo", almacen.Dataset: "dataset"}

func importar(args []string) error {
	a, rutas, err := abrir("importar", args)
	if err != nil {
		return err
	}
	if len(rutas) == 0 {
		return fmt.Errorf("falta el archivo a importar")
	}
	for _, r := range rutas {
		s, c, err := a.Importar(r)
		if err != nil {
			return fmt.Errorf("%s: %w", r, err)
		}
		fmt.Printf("%s %s %s\n", s, nombreClase[c], r)
	}
	return nil
}

func listar(args []string) error {
	a, _, err := abrir("listar", args)
	if err != nil {
		return err
	}
	for _, s := range a.Lista(almacen.Modelo) {
		b, err := a.Leer(almacen.Modelo, s)
		if err != nil {
			fmt.Printf("%s modelo: %v\n", s, err)
			continue
		}
		m, err := cubw.Leer(b)
		if err != nil {
			fmt.Printf("%s modelo: %v\n", s, err)
			continue
		}
		tipo := map[int32]string{cubw.Detector: "detector", cubw.Embeddings: "embeddings"}[m.Tipo]
		fmt.Printf("%s modelo %s %dx%d, %d parámetros, %d clases\n", s, tipo, m.Alto, m.Ancho, m.NumParametros(), m.Clases())
	}
	for _, s := range a.Lista(almacen.Dataset) {
		_, n, _ := a.Buscar(s)
		fmt.Printf("%s dataset %d bytes\n", s, n)
	}
	return nil
}

func exportar(args []string) error {
	a, resto, err := abrir("exportar", args)
	if err != nil {
		return err
	}
	if len(resto) != 2 {
		return fmt.Errorf("uso: exportar [--datos carpeta] <sha256> <archivo>")
	}
	s, err := cable.ShaDeHex(resto[0])
	if err != nil {
		return err
	}
	c, _, ok := a.Buscar(s)
	if !ok {
		return almacen.ErrNoEsta
	}
	b, err := a.Leer(c, s)
	if err != nil {
		return err
	}
	return os.WriteFile(resto[1], b, 0o644)
}
