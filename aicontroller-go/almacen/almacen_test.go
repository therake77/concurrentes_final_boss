package almacen

import (
	"bytes"
	"crypto/sha256"
	"errors"
	"os"
	"path/filepath"
	"testing"

	"aicontroller/cable"
	"aicontroller/cubs"
	"aicontroller/cubw"
)

func TestGuardarYLeer(t *testing.T) {
	a, err := Abrir(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	s, err := a.Guardar(Checkpoint, []byte("hola"))
	if err != nil || s != sha256.Sum256([]byte("hola")) {
		t.Fatal(s, err)
	}
	if b, err := a.Leer(Checkpoint, s); err != nil || string(b) != "hola" {
		t.Error(string(b), err)
	}
	if _, err := a.Leer(Modelo, s); !errors.Is(err, ErrNoEsta) {
		t.Error("otra clase:", err)
	}
	if c, n, ok := a.Buscar(s); !ok || c != Checkpoint || n != 4 {
		t.Error(c, n, ok)
	}
	// Un archivo dañado no se entrega.
	os.WriteFile(a.ruta(Checkpoint, s), []byte("hole"), 0o644)
	if _, err := a.Leer(Checkpoint, s); err == nil {
		t.Error("entregó un blob dañado")
	}
	a.Borrar(Checkpoint, s)
	if len(a.Lista(Checkpoint)) != 0 {
		t.Error("no se borró")
	}
	r, _ := a.Recibir(Modelo)
	r.Write([]byte("x"))
	if r.Cerrar(cable.Sha{1}) == nil || len(a.Lista(Modelo)) != 0 {
		t.Error("aceptó un blob con otro SHA-256")
	}
	if restos, _ := filepath.Glob(filepath.Join(a.dir, "*", "parcial-*")); len(restos) != 0 {
		t.Error("quedaron temporales", restos)
	}
}

func TestImportar(t *testing.T) {
	a, _ := Abrir(t.TempDir())
	dir := t.TempDir()
	m, _ := cubw.Nuevo("emb-mini", cubw.Embeddings, 3, 1)
	datos := cubs.Escribir(2, 1, 1, 2, []int{1}, [][]byte{{9}})
	for i, c := range []struct {
		b     []byte
		clase Clase
	}{{m.Escribir(), Modelo}, {datos, Dataset}} {
		ruta := filepath.Join(dir, string(rune('a'+i)))
		os.WriteFile(ruta, c.b, 0o644)
		s, clase, err := a.Importar(ruta)
		if err != nil || clase != c.clase {
			t.Fatal(clase, err)
		}
		if b, _ := a.Leer(clase, s); !bytes.Equal(b, c.b) {
			t.Error("contenido distinto")
		}
	}
	for _, b := range [][]byte{nil, []byte("hola"), []byte("CUBW1234"), datos[:20]} {
		ruta := filepath.Join(dir, "malo")
		os.WriteFile(ruta, b, 0o644)
		if _, _, err := a.Importar(ruta); err == nil {
			t.Errorf("importó %q", b)
		}
	}
}
