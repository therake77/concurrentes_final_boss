package control

import (
	"bytes"
	"encoding/hex"
	"math"
	"math/rand"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"aicontroller/almacen"
	"aicontroller/cable"
	"aicontroller/cubs"
	"aicontroller/cubw"
)

// maquina-estados.md §2.10, copiado.
const cuerpoEjemplo = "02 02 00 06 65 6d 62 2d 76 31 00 00 00 20 b7 77 e4 6a b3 02 83 00 f2 70 54 31 d4 39 50 35 1b b1 6c 8a 3a 6b 12 9c 22 bf eb 1a 50 9b e1 db 00 00 00 00 00 00 00 14 00 00 00 80 3c 23 d7 0a 3f 66 66 66 3a 03 12 6f 00 00 00 00 00 00 00 2a 00 00"

func TestParametros(t *testing.T) {
	b, _ := hex.DecodeString(strings.ReplaceAll(cuerpoEjemplo, " ", ""))
	p, err := leerParametros(b)
	if err != nil || p.Tipo != 2 || p.Modo != modoDistribuido || p.Arquitectura != "emb-v1" || p.Base != nil || p.Epocas != 20 ||
		p.Lote != 128 || p.Tasa != 0.01 || p.Momento != 0.9 || p.Decaimiento != 0.0005 || p.Semilla != 42 || p.WorkersMax != 0 {
		t.Errorf("%+v %v", p, err)
	}
	if _, err := leerParametros(b[:len(b)-1]); err == nil {
		t.Error("truncado aceptado")
	}
	ck := &checkpoint{clave{"r ó", 14}, b, 3, 77, []byte("modelo"), []byte("velo")}
	c2, err := leerCheckpoint(ck.escribir())
	if err != nil || c2.clave != ck.clave || c2.epoca != 3 || c2.paso != 77 || string(c2.modelo) != "modelo" || string(c2.velocidad) != "velo" {
		t.Errorf("checkpoint: %+v %v", c2, err)
	}
}

func cuerpo(p parametros) []byte {
	e := new(cable.Escritor).U8(uint8(p.Tipo)).U8(uint8(p.Modo)).Str(p.Arquitectura).Sha(p.Dataset)
	if p.Base != nil {
		e.Bytes(p.Base[:])
	} else {
		e.Bytes(nil)
	}
	return e.U32(uint32(p.Epocas)).U32(uint32(p.Lote)).F32(p.Tasa).F32(p.Momento).F32(p.Decaimiento).
		U64(p.Semilla).U16(uint16(p.WorkersMax)).Carga()
}

// datasetDetector: dos clases separables por sus primeros píxeles, con ruido.
func datasetDetector(n int) []byte {
	r := rand.New(rand.NewSource(1))
	var es []int
	var ps [][]byte
	for i := 0; i < n; i++ {
		p := make([]byte, 24*24)
		for j := range p {
			p[j] = byte(r.Intn(120))
			if (j/4)%2 == i%2 {
				p[j] += 60
			}
		}
		es, ps = append(es, i%2), append(ps, p)
	}
	return cubs.Escribir(1, 24, 24, 2, es, ps)
}

func entrenable(t *testing.T, s *Servidor) parametros {
	t.Helper()
	sha, err := s.alm.Guardar(almacen.Dataset, datasetDetector(400))
	if err != nil {
		t.Fatal(err)
	}
	return parametros{Tipo: 1, Modo: modoDistribuido, Arquitectura: "det-v1", Dataset: sha, Epocas: 4, Lote: 32,
		Tasa: 0.02, Momento: 0.9, Decaimiento: 0.0005, Semilla: 42}
}

func pedirTrain(k *cliente, req, job uint64, p parametros) uint8 {
	k.t.Helper()
	k.enviar(cable.Train, new(cable.Escritor).U64(req).U64(job).Bytes(cuerpo(p)))
	l := k.leer(cable.TrainAck)
	if l.U64() != req || l.U64() != job {
		k.t.Fatal("TRAIN_ACK de otra petición")
	}
	return l.U8()
}

func esperarModelo(k *cliente, job uint64) cable.Sha {
	k.t.Helper()
	l := k.leer(cable.ModelReady)
	if l.U64() != job {
		k.t.Fatal("MODEL_READY de otro trabajo")
	}
	l.U8()
	return l.Sha()
}

func pesosDe(t *testing.T, s *Servidor, sha cable.Sha) []float32 {
	t.Helper()
	b, err := s.alm.Leer(almacen.Modelo, sha)
	if err != nil {
		t.Fatal(err)
	}
	m, err := cubw.Leer(b)
	if err != nil {
		t.Fatal(err)
	}
	var v []float32
	for _, p := range m.Parametros() {
		v = append(v, p...)
	}
	return v
}

func parecidos(t *testing.T, a, b []float32) {
	t.Helper()
	mayor := 0.0
	for i := range a {
		mayor = max(mayor, math.Abs(float64(a[i]-b[i])))
	}
	if len(a) != len(b) || mayor > 1e-4 {
		t.Errorf("los pesos difieren hasta %g", mayor)
	}
}

func TestEntrenamientoDistribuidoIgualAlSecuencial(t *testing.T) {
	s := arrancar(t, configPrueba(t, "A"))
	ms := mainServer(t, s, "r1")
	p := entrenable(t, s)
	w1, w2, w3 := nuevoWorker(t, s, "w1", 2), nuevoWorker(t, s, "w2", 2), nuevoWorker(t, s, "w3", 1)

	sec := p
	sec.Modo = modoSecuencial
	if e := pedirTrain(ms, 1, 10, sec); e != enCola {
		t.Errorf("TRAIN_ACK con estado %d", e)
	}
	pedirTrain(ms, 2, 10, sec) // repetido: no crea otro
	esperar(t, "W_ROLE secuencial", 5*time.Second, func() bool { return w1.rol.Load() == rolGradientes && w1.hilos.Load() == 1 })
	a := esperarModelo(ms, 10)
	if w2.grads.Load()+w3.grads.Load() != 0 {
		t.Error("el modo secuencial usa un solo worker")
	}
	esperar(t, "los workers vuelven a inferencia", 2*time.Second, func() bool { return w1.rol.Load() == rolEmbeddings })
	if e := pedirTrain(ms, 3, 10, sec); e != listo {
		t.Errorf("repetido de un trabajo terminado: estado %d", e)
	}

	// Distribuido, con un worker que muere y otro que deja de responder a mitad de camino.
	s.cfg.PlazoTarea = 700 * time.Millisecond
	w1.demora.Store(int64(2 * time.Millisecond))
	pedirTrain(ms, 4, 11, p)
	esperar(t, "los tres calculan", 5*time.Second, func() bool { return w2.grads.Load() > 5 && w3.grads.Load() > 5 })
	w2.morir()
	w3.mudo.Store(true)
	time.Sleep(50 * time.Millisecond)
	b := esperarModelo(ms, 11)
	parecidos(t, pesosDe(t, s, a), pesosDe(t, s, b))

	x, _ := s.trab.ver(clave{"r1", 11})
	if x.Estado != listo || x.Epoca != 4 || x.Exactitud < 0.9 || x.Checkpoint != "" {
		t.Errorf("trabajo terminado: %+v", x)
	}
	if n := len(s.alm.Lista(almacen.Checkpoint)); n != 0 {
		t.Errorf("quedaron %d checkpoints", n)
	}
	csv, err := os.ReadFile(filepath.Join(s.cfg.Datos, "metricas", "entrenamiento-r1-11.csv"))
	if err != nil || bytes.Count(csv, []byte("\n")) != 5 {
		t.Errorf("métricas: %v\n%s", err, csv)
	}
}

func TestRetomaDesdeElCheckpoint(t *testing.T) {
	c := configPrueba(t, "A")
	s := arrancar(t, c)
	p := entrenable(t, s)
	nuevoWorker(t, s, "w1", 2)
	ms := mainServer(t, s, "r1")
	pedirTrain(ms, 1, 1, p)
	entero := pesosDe(t, s, esperarModelo(ms, 1))

	w := nuevoWorker(t, s, "w1", 2)
	w.demora.Store(int64(3 * time.Millisecond))
	pedirTrain(ms, 2, 2, p)
	esperar(t, "dos épocas", 10*time.Second, func() bool { x, _ := s.trab.ver(clave{"r1", 2}); return x.Epoca >= 2 })
	s.Cerrar()
	c.SilencioPar = time.Second // al reiniciar se espera a saber si el otro controller lo adoptó
	s2 := arrancar(t, c)        // misma carpeta
	if x, _ := s2.trab.ver(clave{"r1", 2}); x.Estado == listo || x.Epoca < 2 {
		t.Fatalf("tras reiniciar: %+v", x)
	}
	ms2 := mainServer(t, s2, "r1")
	nuevoWorker(t, s2, "w1", 2)
	parecidos(t, entero, pesosDe(t, s2, esperarModelo(ms2, 2)))
}

func TestEmbedMientrasEntrena(t *testing.T) {
	s := arrancar(t, configPrueba(t, "A"))
	p := entrenable(t, s)
	p.Epocas = 1000
	ms := mainServer(t, s, "r1")
	sha := modeloDe(t, s, 1)
	w := nuevoWorker(t, s, "w1", 1) // el único worker, con un solo crédito
	esperarCarga(t, s, sha, 1)
	pedirTrain(ms, 1, 1, p)
	esperar(t, "entrenando", 5*time.Second, func() bool { return w.grads.Load() > 3 })
	for i := uint64(0); i < 20; i++ {
		ms.embed(100+i, sha, byte(i))
		comprobar(t, ms.leer(cable.EmbedResult), 100+i, sha, byte(i))
	}
	n := w.grads.Load()
	esperar(t, "sigue entrenando", 5*time.Second, func() bool { return w.grads.Load() > n+3 })
}

func TestTrabajosConError(t *testing.T) {
	s := arrancar(t, configPrueba(t, "A"))
	ms := mainServer(t, s, "r1")
	nuevoWorker(t, s, "w1", 2)
	p := entrenable(t, s)
	// Parámetros ilegibles: ERROR 1.
	ms.enviar(cable.Train, new(cable.Escritor).U64(1).U64(1).Bytes([]byte{1, 2, 3}))
	if l := ms.leer(cable.Error); l.U16() != cable.CodMalFormada || l.U64() != 1 {
		t.Error("parámetros ilegibles")
	}
	// Sin el dataset espera, y no bloquea a los siguientes.
	sin := p
	sin.Dataset = cable.Sha{7}
	pedirTrain(ms, 2, 2, sin)
	mala := p
	mala.Arquitectura = "no-existe"
	pedirTrain(ms, 3, 3, mala)
	p.Epocas = 1
	pedirTrain(ms, 4, 4, p)
	esperarModelo(ms, 4)
	if x, _ := s.trab.ver(clave{"r1", 2}); x.Estado != enCola {
		t.Errorf("sin dataset: estado %d", x.Estado)
	}
	if x, _ := s.trab.ver(clave{"r1", 3}); x.Estado != conError || !strings.Contains(x.Motivo, "emb-v1") {
		t.Errorf("arquitectura desconocida: %+v", x)
	}
	// El mismo jobId en otra corrida es otro trabajo.
	otra := mainServer(t, s, "r2")
	if e := pedirTrain(otra, 1, 4, p); e != enCola {
		t.Errorf("jobId de otra corrida: estado %d", e)
	}
	esperarModelo(otra, 4)
}

func TestDividirYAumentar(t *testing.T) {
	d, err := cubs.Leer(datasetDetector(400))
	if err != nil {
		t.Fatal(err)
	}
	e, v := dividir(d, 1)
	if len(v) != 40 || len(e) != 360 {
		t.Errorf("%d de entrenamiento y %d de validación", len(e), len(v))
	}
	vistos := map[int]bool{}
	for _, i := range append(e, v...) {
		vistos[i] = true
	}
	if len(vistos) != 400 {
		t.Error("una muestra está en las dos partes o en ninguna")
	}
	px := bytes.Repeat([]byte{100}, 64*64)
	for i := 0; i < 50; i++ {
		a := aumentar(px, 64, 64, rand.New(rand.NewSource(int64(i))))
		if len(a) != len(px) || a[0] < 85 || a[0] > 115 || !bytes.Equal(a, bytes.Repeat(a[:1], len(a))) {
			t.Fatal("una imagen lisa debe seguir lisa, con el brillo a ±15 %")
		}
	}
}
