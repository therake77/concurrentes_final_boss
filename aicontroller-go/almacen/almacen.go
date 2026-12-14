// Package almacen guarda en disco lo duradero del controller (D-9): modelos, datasets y checkpoints, inmutables y
// con su SHA-256 por nombre.
//
//	<carpeta>/modelos/<sha>.cubw   <carpeta>/datasets/<sha>.cubs   <carpeta>/checkpoints/<sha>.ckpt
//
// Concurrencia: se puede usar desde varias goroutines y desde varios procesos (aicontroller importar con el servidor
// en marcha). Cada archivo se escribe aparte y aparece completo con un rename, que es atómico; el índice es el propio
// directorio.
//
// Candado: Almacen.mu protege lectores y pendientes (los dos mapas) y serializa con ellos el borrado, la apertura de
// lectores y la publicación (rename) de un blob. Nada más lo usa y bajo él solo se hacen llamadas breves al sistema
// de archivos.
//
// Borrado diferido: en Windows no se puede borrar un archivo que alguien tiene abierto (en Linux sí: el unlink
// conserva el inodo). Por eso Borrar no borra de inmediato un blob con lectores abiertos: lo marca como pendiente
// (deja de verse en Buscar, Tiene, Leer, Lista y AbrirBlob) y el último lector que cierra lo borra de verdad. La
// marca también se escribe en disco (<blob>.borrar) para que, si el proceso muere antes de que cierre el lector,
// Abrir termine el borrado en el siguiente arranque.
package almacen

import (
	"crypto/sha256"
	"errors"
	"fmt"
	"hash"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"aicontroller/cable"
	"aicontroller/cubs"
	"aicontroller/cubw"
)

// Clase de blob (u8 clase de C_BLOB_PART, interfaces.md §8).
type Clase uint8

const (
	Modelo     Clase = 1
	Dataset    Clase = 2
	Checkpoint Clase = 3
)

var clases = []struct {
	clase        Clase
	carpeta, ext string
}{{Modelo, "modelos", ".cubw"}, {Dataset, "datasets", ".cubs"}, {Checkpoint, "checkpoints", ".ckpt"}}

// ErrNoEsta: el blob no está en este almacén.
var ErrNoEsta = errors.New("el blob no está en el almacén")

// extBorrar es la extensión de la marca de borrado pendiente que se deja junto al blob.
const extBorrar = ".borrar"

// Almacen sobre una carpeta.
type Almacen struct {
	dir string

	mu         sync.Mutex      // protege lectores y pendientes
	lectores   map[string]int  // ruta -> lectores abiertos en este proceso
	pendientes map[string]bool // rutas ya borradas (Borrar) cuyo archivo sigue en disco
}

// Abrir crea las carpetas que falten, borra los temporales viejos de escrituras interrumpidas y termina los borrados
// que quedaron pendientes en una ejecución anterior.
func Abrir(dir string) (*Almacen, error) {
	a := &Almacen{dir: dir, lectores: map[string]int{}, pendientes: map[string]bool{}}
	for _, c := range clases {
		if err := os.MkdirAll(filepath.Join(dir, c.carpeta), 0o755); err != nil {
			return nil, err
		}
		restos, _ := filepath.Glob(filepath.Join(dir, c.carpeta, "parcial-*"))
		for _, r := range restos {
			if i, err := os.Stat(r); err == nil && time.Since(i.ModTime()) > time.Hour {
				os.Remove(r)
			}
		}
		marcas, _ := filepath.Glob(filepath.Join(dir, c.carpeta, "*"+c.ext+extBorrar))
		for _, m := range marcas {
			if err := os.Remove(strings.TrimSuffix(m, extBorrar)); err == nil || errors.Is(err, os.ErrNotExist) {
				os.Remove(m)
			}
		}
	}
	return a, nil
}

func (a *Almacen) ruta(c Clase, s cable.Sha) string {
	for _, k := range clases {
		if k.clase == c {
			return filepath.Join(a.dir, k.carpeta, s.String()+k.ext)
		}
	}
	return ""
}

// Buscar dice la clase y el tamaño de un blob.
func (a *Almacen) Buscar(s cable.Sha) (Clase, int64, bool) {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.buscar(s)
}

// buscar es Buscar con a.mu tomado.
func (a *Almacen) buscar(s cable.Sha) (Clase, int64, bool) {
	for _, k := range clases {
		r := a.ruta(k.clase, s)
		if a.pendientes[r] {
			continue
		}
		if i, err := os.Stat(r); err == nil {
			return k.clase, i.Size(), true
		}
	}
	return 0, 0, false
}

// Tiene un blob de esa clase.
func (a *Almacen) Tiene(c Clase, s cable.Sha) bool {
	r := a.ruta(c, s)
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.pendientes[r] {
		return false
	}
	_, err := os.Stat(r)
	return err == nil
}

// lector es un archivo abierto de un blob. Al cerrarse avisa al almacén, que termina el borrado si estaba pendiente.
type lector struct {
	*os.File
	a    *Almacen
	ruta string
	una  sync.Once
}

func (l *lector) Close() error {
	err := l.File.Close()
	l.una.Do(func() { l.a.soltar(l.ruta) })
	return err
}

// abrir abre el blob de esa clase y lo cuenta como lector hasta que se cierre.
func (a *Almacen) abrir(c Clase, s cable.Sha) (*lector, error) {
	r := a.ruta(c, s)
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.pendientes[r] {
		return nil, ErrNoEsta
	}
	f, err := os.Open(r)
	if errors.Is(err, os.ErrNotExist) {
		return nil, ErrNoEsta
	}
	if err != nil {
		return nil, err
	}
	a.lectores[r]++
	return &lector{File: f, a: a, ruta: r}, nil
}

// soltar descuenta un lector y, si era el último y el blob estaba borrado, termina el borrado.
func (a *Almacen) soltar(ruta string) {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.lectores[ruta]--; a.lectores[ruta] > 0 {
		return
	}
	delete(a.lectores, ruta)
	if a.pendientes[ruta] {
		// Si otro proceso lo tiene abierto el sistema no deja borrar: la marca en disco queda para el próximo Abrir.
		if err := os.Remove(ruta); err == nil || errors.Is(err, os.ErrNotExist) {
			delete(a.pendientes, ruta)
			os.Remove(ruta + extBorrar)
		}
	}
}

// Leer devuelve el blob y comprueba su SHA-256: un archivo dañado no se entrega.
func (a *Almacen) Leer(c Clase, s cable.Sha) ([]byte, error) {
	f, err := a.abrir(c, s)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	b, err := io.ReadAll(f)
	if err != nil {
		return nil, err
	}
	if sha256.Sum256(b) != s {
		return nil, fmt.Errorf("el blob %s está dañado en disco", s.Corto())
	}
	return b, nil
}

// AbrirBlob abre un blob para enviarlo por partes. Quien lo abre debe cerrarlo: mientras esté abierto, un Borrar del
// mismo blob queda diferido hasta el cierre.
func (a *Almacen) AbrirBlob(s cable.Sha) (io.ReadCloser, Clase, int64, error) {
	c, n, ok := a.Buscar(s)
	if !ok {
		return nil, 0, 0, ErrNoEsta
	}
	f, err := a.abrir(c, s)
	if err != nil {
		return nil, 0, 0, err
	}
	return f, c, n, nil
}

// Lista los blobs de una clase, ordenados por SHA-256.
func (a *Almacen) Lista(c Clase) []cable.Sha {
	var r []cable.Sha
	a.mu.Lock()
	defer a.mu.Unlock()
	for _, k := range clases {
		if k.clase != c {
			continue
		}
		es, _ := os.ReadDir(filepath.Join(a.dir, k.carpeta))
		for _, e := range es {
			if s, err := cable.ShaDeHex(strings.TrimSuffix(e.Name(), k.ext)); err == nil && strings.HasSuffix(e.Name(), k.ext) &&
				!a.pendientes[a.ruta(c, s)] {
				r = append(r, s)
			}
		}
	}
	sort.Slice(r, func(i, j int) bool { return string(r[i][:]) < string(r[j][:]) })
	return r
}

// Borrar un blob (solo se usa con checkpoints reemplazados). Deja de verse de inmediato. El archivo se borra ya o,
// si alguien lo está leyendo (en Windows no se puede borrar abierto), cuando cierre el último lector.
func (a *Almacen) Borrar(c Clase, s cable.Sha) {
	r := a.ruta(c, s)
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.lectores[r] == 0 {
		if err := os.Remove(r); err == nil || errors.Is(err, os.ErrNotExist) {
			return
		}
	}
	// Con lectores (o si otro proceso lo tiene abierto): pendiente, con marca en disco por si el proceso muere antes.
	a.pendientes[r] = true
	os.WriteFile(r+extBorrar, nil, 0o644)
}

// Guardar escribe un blob completo.
func (a *Almacen) Guardar(c Clase, b []byte) (cable.Sha, error) {
	s := cable.Sha(sha256.Sum256(b))
	if a.Tiene(c, s) {
		return s, nil
	}
	r, err := a.Recibir(c)
	if err != nil {
		return s, err
	}
	if _, err = r.Write(b); err != nil {
		r.Descartar()
		return s, err
	}
	return s, r.Cerrar(s)
}

// Recepcion escribe un blob que llega por partes. La usa una sola goroutine.
type Recepcion struct {
	a *Almacen
	c Clase
	f *os.File
	h hash.Hash
}

// Recibir empieza una recepción.
func (a *Almacen) Recibir(c Clase) (*Recepcion, error) {
	destino := a.ruta(c, cable.Sha{})
	if destino == "" {
		return nil, fmt.Errorf("clase de blob desconocida: %d", c)
	}
	f, err := os.CreateTemp(filepath.Dir(destino), "parcial-*")
	if err != nil {
		return nil, err
	}
	return &Recepcion{a, c, f, sha256.New()}, nil
}

func (r *Recepcion) Write(p []byte) (int, error) {
	r.h.Write(p)
	return r.f.Write(p)
}

// Descartar abandona la recepción.
func (r *Recepcion) Descartar() {
	r.f.Close()
	os.Remove(r.f.Name())
}

// Cerrar comprueba el SHA-256, lo deja en disco de forma duradera y lo publica con su nombre.
func (r *Recepcion) Cerrar(s cable.Sha) error {
	if cable.Sha(r.h.Sum(nil)) != s {
		r.Descartar()
		return fmt.Errorf("el SHA-256 del blob %s no coincide", s.Corto())
	}
	if err := r.f.Sync(); err != nil {
		r.Descartar()
		return err
	}
	if err := r.f.Close(); err != nil {
		os.Remove(r.f.Name())
		return err
	}
	destino := r.a.ruta(r.c, s)
	r.a.mu.Lock()
	defer r.a.mu.Unlock()
	if r.a.pendientes[destino] {
		// Se borró hace un momento y el archivo sigue en disco porque tiene lectores. El contenido es el mismo (el
		// nombre es su SHA-256): se anula el borrado en lugar de renombrar sobre un archivo abierto.
		delete(r.a.pendientes, destino)
		os.Remove(destino + extBorrar)
		os.Remove(r.f.Name())
		return nil
	}
	if err := os.Rename(r.f.Name(), destino); err != nil {
		os.Remove(r.f.Name())
		// En Windows el rename falla si otro proceso lo publicó antes y lo tiene abierto: ya está.
		if _, e := os.Stat(destino); e == nil {
			return nil
		}
		return err
	}
	return nil
}

// Importar valida un archivo CUBW v2 o CUBS v1 y lo guarda.
func (a *Almacen) Importar(ruta string) (cable.Sha, Clase, error) {
	b, err := os.ReadFile(ruta)
	if err != nil {
		return cable.Sha{}, 0, err
	}
	c := Modelo
	switch {
	case strings.HasPrefix(string(b[:min(4, len(b))]), "CUBW"):
		_, err = cubw.Leer(b)
	case strings.HasPrefix(string(b[:min(4, len(b))]), "CUBS"):
		c = Dataset
		_, err = cubs.Leer(b)
	default:
		err = errors.New("no es un archivo CUBW ni CUBS")
	}
	if err != nil {
		return cable.Sha{}, 0, err
	}
	s, err := a.Guardar(c, b)
	return s, c, err
}
