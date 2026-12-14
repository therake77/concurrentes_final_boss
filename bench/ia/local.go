package main

import (
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"time"

	"aicontroller/almacen"
)

// despliegue es un controller y n workers en esta PC, para las filas de una sola PC de D-32 y para probar las
// herramientas. Con varias PCs se arrancan con la consola y se usan las órdenes inferencia y entrenar.
type despliegue struct {
	dirMS    string
	procesos []*exec.Cmd
}

func ejecutable(ruta string) string {
	if runtime.GOOS == "windows" {
		ruta += ".exe"
	}
	return ruta
}

func puertoLibre() (int, error) {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return 0, err
	}
	defer l.Close()
	return l.Addr().(*net.TCPAddr).Port, nil
}

func (d *despliegue) lanzar(registro, programa string, args ...string) error {
	f, err := os.Create(registro)
	if err != nil {
		return err
	}
	defer f.Close()
	c := exec.Command(programa, args...)
	c.Stdout, c.Stderr = f, f
	if err := c.Start(); err != nil {
		return err
	}
	d.procesos = append(d.procesos, c)
	return nil
}

func (d *despliegue) cerrar() {
	for _, p := range d.procesos {
		p.Process.Kill()
		p.Wait()
	}
}

// arrancarLocal lanza el controller y workers procesos de hilos hilos, y espera a que se registren.
func arrancarLocal(raiz, datos string, workers, hilos int) (*despliegue, error) {
	d := &despliegue{}
	var p [3]int
	for i := range p {
		var err error
		if p[i], err = puertoLibre(); err != nil {
			return nil, err
		}
	}
	d.dirMS = fmt.Sprintf("127.0.0.1:%d", p[0])
	err := d.lanzar(filepath.Join(datos, "controller.log"), ejecutable(filepath.Join(raiz, "aicontroller-go", "build", "aicontroller")),
		"servir", "--id", "A", "--datos", datos, "--host", "127.0.0.1", "--puerto-ms", strconv.Itoa(p[0]),
		"--puerto-workers", strconv.Itoa(p[1]), "--puerto-par", strconv.Itoa(p[2]))
	for i := 1; err == nil && i <= workers; i++ {
		err = d.lanzar(filepath.Join(datos, fmt.Sprintf("worker-%d.log", i)), ejecutable(filepath.Join(raiz, "aiworker-cpp", "build", "aiworker")),
			"--id", fmt.Sprintf("local-w%d", i), "--hilos", strconv.Itoa(hilos), "--controlador", fmt.Sprintf("127.0.0.1:%d", p[1]))
	}
	if err != nil {
		d.cerrar()
		return nil, fmt.Errorf("%w (¿están compilados aicontroller-go y aiworker-cpp?)", err)
	}
	for fin := time.Now().Add(15 * time.Second); time.Now().Before(fin); time.Sleep(100 * time.Millisecond) {
		if k, err := conectar(d.dirMS, "banco"); err == nil {
			n := k.workers
			k.c.Close()
			if n == workers {
				return d, nil
			}
		}
	}
	d.cerrar()
	return nil, fmt.Errorf("no se registraron los %d workers: ver %s", workers, datos)
}

// configuracion es una fila de D-32 o del benchmark de inferencia en una PC.
type configuracion struct {
	modo           string
	workers, hilos int
	secuencial     bool
}

// configuraciones de una PC: los hilos se reparten entre los workers, para que todas usen los mismos núcleos.
func configuraciones(cuantos []int, nucleos int) []configuracion {
	r := []configuracion{{"secuencial", 1, 1, true}, {"paralelo", 1, nucleos, false}}
	for _, n := range cuantos {
		r = append(r, configuracion{"datos-" + strconv.Itoa(n), n, max(1, nucleos/n), false})
	}
	return r
}

func local(raiz, salida string, cs []configuracion, usar func(d *despliegue, c configuracion, a *almacen.Almacen) error) error {
	for _, c := range cs {
		datos := filepath.Join(salida, "local", c.modo)
		a, err := almacen.Abrir(datos)
		if err != nil {
			return err
		}
		d, err := arrancarLocal(raiz, datos, c.workers, c.hilos)
		if err != nil {
			return err
		}
		err = usar(d, c, a)
		d.cerrar()
		if err != nil {
			return fmt.Errorf("%s: %w", c.modo, err)
		}
	}
	return nil
}
