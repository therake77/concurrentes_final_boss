// Package almacen guarda en disco lo duradero del controller (D-9): modelos, datasets y checkpoints, inmutables y
// con su SHA-256 por nombre.
//
//	<carpeta>/modelos/<sha>.cubw   <carpeta>/datasets/<sha>.cubs   <carpeta>/checkpoints/<sha>.ckpt
//
// Concurrencia: se puede usar desde varias goroutines y desde varios procesos (aicontroller importar con el servidor
// en marcha). No hay candados: cada archivo se escribe aparte y aparece completo con un rename, que es atómico; el
// índice es el propio directorio.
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

// Almacen sobre una carpeta.
type Almacen struct{ dir string }

// Abrir crea las carpetas que falten y borra los temporales viejos de escrituras interrumpidas.
func Abrir(dir string) (*Almacen, error) {
	a := &Almacen{dir}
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
	for _, k := range clases {
		if i, err := os.Stat(a.ruta(k.clase, s)); err == nil {
			return k.clase, i.Size(), true
		}
	}
	return 0, 0, false
}

// Tiene un blob de esa clase.
func (a *Almacen) Tiene(c Clase, s cable.Sha) bool {
	_, err := os.Stat(a.ruta(c, s))
	return err == nil
}

// Leer devuelve el blob y comprueba su SHA-256: un archivo dañado no se entrega.
func (a *Almacen) Leer(c Clase, s cable.Sha) ([]byte, error) {
	b, err := os.ReadFile(a.ruta(c, s))
	if errors.Is(err, os.ErrNotExist) {
		return nil, ErrNoEsta
	}
	if err != nil {
		return nil, err
	}
	if sha256.Sum256(b) != s {
		return nil, fmt.Errorf("el blob %s está dañado en disco", s.Corto())
	}
	return b, nil
}

// Abrir un blob para enviarlo por partes.
func (a *Almacen) AbrirBlob(s cable.Sha) (io.ReadCloser, Clase, int64, error) {
	c, n, ok := a.Buscar(s)
	if !ok {
		return nil, 0, 0, ErrNoEsta
	}
	f, err := os.Open(a.ruta(c, s))
	return f, c, n, err
}

// Lista los blobs de una clase, ordenados por SHA-256.
func (a *Almacen) Lista(c Clase) []cable.Sha {
	var r []cable.Sha
	for _, k := range clases {
		if k.clase != c {
			continue
		}
		es, _ := os.ReadDir(filepath.Join(a.dir, k.carpeta))
		for _, e := range es {
			if s, err := cable.ShaDeHex(strings.TrimSuffix(e.Name(), k.ext)); err == nil && strings.HasSuffix(e.Name(), k.ext) {
				r = append(r, s)
			}
		}
	}
	sort.Slice(r, func(i, j int) bool { return string(r[i][:]) < string(r[j][:]) })
	return r
}

// Borrar un blob (solo se usa con checkpoints reemplazados).
func (a *Almacen) Borrar(c Clase, s cable.Sha) { os.Remove(a.ruta(c, s)) }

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
	if err := os.Rename(r.f.Name(), r.a.ruta(r.c, s)); err != nil {
		os.Remove(r.f.Name())
		// En Windows el rename falla si otro proceso lo publicó antes y lo tiene abierto: ya está.
		if r.a.Tiene(r.c, s) {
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
