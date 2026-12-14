package control

import (
	"io"
	"testing"
	"time"

	"aicontroller/almacen"
	"aicontroller/cable"
)

// pareja arranca A y B con un silencio corto. B se conecta a A.
func pareja(t *testing.T) (a, b *Servidor, ca, cb Config) {
	ca, cb = configPrueba(t, "A"), configPrueba(t, "B")
	ca.SilencioPar, cb.SilencioPar = time.Second, time.Second
	a = arrancar(t, ca)
	cb.Par = a.DirPar()
	b = arrancar(t, cb)
	esperar(t, "A y B conectados", 3*time.Second, func() bool { return a.conexionPar() != nil && b.conexionPar() != nil })
	return
}

func estadoDe(s *Servidor, k clave) trabajo { t, _ := s.trab.ver(k); return t }

func TestReplicaBlobs(t *testing.T) {
	a, b, _, _ := pareja(t)
	m1, m2 := modeloDe(t, a, 1), modeloDe(t, b, 2) // dos partes cada uno; se importan con los controllers en marcha
	d, err := a.alm.Guardar(almacen.Dataset, datasetDetector(50))
	if err != nil {
		t.Fatal(err)
	}
	esperar(t, "los dos tienen lo mismo", 5*time.Second, func() bool {
		return b.alm.Tiene(almacen.Modelo, m1) && a.alm.Tiene(almacen.Modelo, m2) && b.alm.Tiene(almacen.Dataset, d)
	})
}

func TestElTrainDeBLoEntrenaA(t *testing.T) {
	a, b, _, _ := pareja(t)
	p := entrenable(t, a) // el dataset solo está en A
	nuevoWorker(t, a, "w1", 2)
	wb := nuevoWorker(t, b, "w1", 2)
	msA, msB := mainServer(t, a, "r1"), mainServer(t, b, "r1")
	pedirTrain(msB, 1, 5, p) // C_JOB no lleva los parámetros: llegan con el checkpoint de la época 0
	sha := esperarModelo(msA, 5)
	esperar(t, "B tiene el modelo y lo da por terminado", 5*time.Second, func() bool {
		x := estadoDe(b, clave{"r1", 5})
		return x.Estado == listo && x.Modelo == sha.String() && b.alm.Tiene(almacen.Modelo, sha)
	})
	if wb.grads.Load() != 0 {
		t.Error("B no debía entrenar con A presente")
	}
	if n := len(b.alm.Lista(almacen.Checkpoint)) + len(a.alm.Lista(almacen.Checkpoint)); n != 0 {
		t.Errorf("quedaron %d checkpoints", n)
	}
}

func TestBAdoptaYANoRetoma(t *testing.T) {
	a, b, ca, _ := pareja(t)
	p := entrenable(t, a)
	w := nuevoWorker(t, a, "w1", 2)
	msA, msB := mainServer(t, a, "r1"), mainServer(t, b, "r1")
	w.demora.Store(int64(4 * time.Millisecond))
	p.Epocas = 30
	pedirTrain(msA, 2, 6, p)
	k := clave{"r1", 6}
	esperar(t, "B sigue el avance de A", 10*time.Second, func() bool { return estadoDe(b, k).Epoca >= 2 })
	ca.PuertoMS, ca.PuertoWorkers, ca.PuertoPar = puerto(a.DirMS()), puerto(a.DirWorkers()), puerto(a.DirPar())
	a.Cerrar()
	wb := nuevoWorker(t, b, "w1", 2)
	wb.demora.Store(int64(15 * time.Millisecond))
	esperar(t, "B adopta el trabajo", 5*time.Second, func() bool { return wb.grads.Load() > 0 })
	desde := estadoDe(b, k).Epoca
	if desde < 2 {
		t.Errorf("B empezó de la época %d", desde)
	}

	a2 := arrancar(t, ca) // vuelve A, con la misma carpeta
	wa := nuevoWorker(t, a2, "w1", 2)
	esperar(t, "reconexión", 5*time.Second, func() bool { return a2.conexionPar() != nil })
	time.Sleep(1500 * time.Millisecond)
	if wa.grads.Load() != 0 {
		t.Error("A retomó un trabajo que B había adoptado")
	}
	if x := estadoDe(b, k); x.Estado != entrenando && x.Estado != listo {
		t.Errorf("B dejó el trabajo: %+v", x)
	}
	wb.demora.Store(0)
	sha := esperarModelo(msB, 6)
	esperar(t, "A conoce el resultado", 5*time.Second, func() bool { return estadoDe(a2, k).Modelo == sha.String() })
}

func TestConexionesCruzadas(t *testing.T) {
	ca, cb := configPrueba(t, "A"), configPrueba(t, "B")
	ca.SilencioPar, cb.SilencioPar = time.Second, time.Second
	a := arrancar(t, ca)
	b := arrancar(t, cb)
	for _, s := range []struct{ de, a *Servidor }{{a, b}, {b, a}} { // los dos con --par
		s.de.cfg.Par = s.a.DirPar()
		s.de.lanzar(s.de.conectarPar)
	}
	m := modeloDe(t, a, 3)
	esperar(t, "réplica", 5*time.Second, func() bool { return b.alm.Tiene(almacen.Modelo, m) })
	con := b.conexionPar()
	time.Sleep(700 * time.Millisecond)
	if con == nil || b.conexionPar() != con {
		t.Error("la conexión no se estabilizó")
	}
	// Otro controller con el mismo id se rechaza.
	k := conectar(t, a.DirPar())
	k.enviar(cable.CHello, new(cable.Escritor).Str("A"))
	k.c.SetReadDeadline(time.Now().Add(3 * time.Second))
	if _, err := io.Copy(io.Discard, k.c); err != nil {
		t.Error("no cortó a otro A:", err)
	}
}
