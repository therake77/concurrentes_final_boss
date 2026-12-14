package almacen

import (
	"bytes"
	"crypto/sha256"
	"errors"
	"io"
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

// En Windows no se puede borrar un archivo abierto: Borrar con un lector abierto deja el borrado para el cierre.
func TestBorrarConLectorAbierto(t *testing.T) {
	dir := t.TempDir()
	a, _ := Abrir(dir)
	s, err := a.Guardar(Checkpoint, []byte("checkpoint"))
	if err != nil {
		t.Fatal(err)
	}
	f, _, _, err := a.AbrirBlob(s)
	if err != nil {
		t.Fatal(err)
	}
	a.Borrar(Checkpoint, s)
	if a.Tiene(Checkpoint, s) || len(a.Lista(Checkpoint)) != 0 {
		t.Error("el blob borrado sigue visible")
	}
	if _, _, _, err := a.AbrirBlob(s); !errors.Is(err, ErrNoEsta) {
		t.Error("abrió un blob borrado:", err)
	}
	// El lector que ya lo tenía abierto sigue leyendo completo.
	if b, err := io.ReadAll(f); err != nil || string(b) != "checkpoint" {
		t.Error(string(b), err)
	}
	f.Close()
	f.Close() // cerrar dos veces no descuenta dos lectores
	if _, err := os.Stat(a.ruta(Checkpoint, s)); !errors.Is(err, os.ErrNotExist) {
		t.Error("el archivo sigue en disco tras cerrar el último lector:", err)
	}
	if marcas, _ := filepath.Glob(filepath.Join(dir, "checkpoints", "*"+extBorrar)); len(marcas) != 0 {
		t.Error("quedó la marca de borrado", marcas)
	}
}

// El archivo solo se borra al cerrar el último de varios lectores.
func TestBorrarEsperaAlUltimoLector(t *testing.T) {
	a, _ := Abrir(t.TempDir())
	s, _ := a.Guardar(Checkpoint, []byte("x"))
	f1, _, _, _ := a.AbrirBlob(s)
	f2, _, _, _ := a.AbrirBlob(s)
	a.Borrar(Checkpoint, s)
	f1.Close()
	if _, err := os.Stat(a.ruta(Checkpoint, s)); err != nil {
		t.Error("se borró con otro lector abierto:", err)
	}
	f2.Close()
	if _, err := os.Stat(a.ruta(Checkpoint, s)); !errors.Is(err, os.ErrNotExist) {
		t.Error("no se borró al cerrar el último:", err)
	}
}

// Volver a guardar un blob que se borró con lectores abiertos anula el borrado.
func TestGuardarAnulaBorradoPendiente(t *testing.T) {
	a, _ := Abrir(t.TempDir())
	s, _ := a.Guardar(Checkpoint, []byte("otra vez"))
	f, _, _, _ := a.AbrirBlob(s)
	a.Borrar(Checkpoint, s)
	if _, err := a.Guardar(Checkpoint, []byte("otra vez")); err != nil {
		t.Fatal(err)
	}
	f.Close()
	if b, err := a.Leer(Checkpoint, s); err != nil || string(b) != "otra vez" {
		t.Error("el blob guardado de nuevo se perdió:", err)
	}
}

// Si el proceso muere con un borrado pendiente, el siguiente Abrir lo termina.
func TestAbrirTerminaBorradosPendientes(t *testing.T) {
	dir := t.TempDir()
	a, _ := Abrir(dir)
	s, _ := a.Guardar(Checkpoint, []byte("huérfano"))
	f, _, _, _ := a.AbrirBlob(s)
	a.Borrar(Checkpoint, s)
	f.Close() // en la prueba se cierra; se recrea el estado de "murió antes de cerrar" a mano
	os.WriteFile(a.ruta(Checkpoint, s), []byte("huérfano"), 0o644)
	os.WriteFile(a.ruta(Checkpoint, s)+extBorrar, nil, 0o644)
	b, _ := Abrir(dir)
	if b.Tiene(Checkpoint, s) {
		t.Error("el checkpoint huérfano sigue en disco")
	}
	if marcas, _ := filepath.Glob(filepath.Join(dir, "checkpoints", "*"+extBorrar)); len(marcas) != 0 {
		t.Error("quedó la marca", marcas)
	}
}
