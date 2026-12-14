package control

import (
	"testing"
	"time"

	"aicontroller/almacen"
	"aicontroller/cable"
	"aicontroller/cubw"
)

func modeloDe(t *testing.T, s *Servidor, semilla uint64) cable.Sha {
	t.Helper()
	m, err := cubw.Nuevo("emb-v1", cubw.Embeddings, 300, semilla)
	if err != nil {
		t.Fatal(err)
	}
	sha, err := s.alm.Guardar(almacen.Modelo, m.Escribir())
	if err != nil {
		t.Fatal(err)
	}
	return sha
}

func esperarCarga(t *testing.T, s *Servidor, sha cable.Sha, n int) {
	t.Helper()
	s.desp.CargarEnTodos(sha)
	esperar(t, "modelo cargado", 5*time.Second, func() bool {
		s.desp.mu.Lock()
		defer s.desp.mu.Unlock()
		k := 0
		for _, w := range s.desp.workers {
			if w.cargados[sha] {
				k++
			}
		}
		return k == n
	})
}

func comprobar(t *testing.T, l *cable.Lector, req uint64, sha cable.Sha, valores ...byte) {
	t.Helper()
	if r := l.U64(); r != req {
		t.Fatalf("reqId %d, se esperaba %d", r, req)
	}
	if l.Sha() != sha || int(l.U16()) != len(valores) {
		t.Fatal("modelo o cantidad de vectores")
	}
	for i, v := range valores {
		if x := l.Vec(); len(x) != 128 || x[v%128] != 1 {
			t.Fatalf("el vector %d no corresponde a su recorte", i)
		}
	}
	if l.Fin() != nil {
		t.Fatal("EMBED_RESULT mal formado")
	}
}

func TestEmbed(t *testing.T) {
	s := arrancar(t, configPrueba(t, "A"))
	ms := mainServer(t, s, "r1")
	sha := modeloDe(t, s, 1)

	ms.embed(1, sha, 1)
	if l := ms.leer(cable.Error); l.U16() != cable.CodInterno {
		t.Error("sin workers se esperaba ERROR 99")
	}
	w := nuevoWorker(t, s, "w1", 2)
	ms.embed(2, cable.Sha{9}, 1)
	if l := ms.leer(cable.Error); l.U16() != cable.CodNoEncontrado || l.U64() != 2 {
		t.Error("modelo desconocido: se esperaba ERROR 10")
	}
	ms.embed(3, sha, 1)
	if l := ms.leer(cable.VersionNotLoaded); l.U64() != 3 || l.Sha() != sha {
		t.Error("VERSION_NOT_LOADED")
	}
	esperarCarga(t, s, sha, 1) // el modelo mide más de una parte
	ms.embed(4, sha, 7)
	comprobar(t, ms.leer(cable.EmbedResult), 4, sha, 7)

	// 64 recortes se parten en tareas de 16 y vuelven en orden, entre dos workers.
	w2 := nuevoWorker(t, s, "w2", 2)
	esperarCarga(t, s, sha, 2)
	w.embeds.Store(0)
	var vs []byte
	for i := 0; i < 64; i++ {
		vs = append(vs, byte(i))
	}
	ms.embed(5, sha, vs...)
	comprobar(t, ms.leer(cable.EmbedResult), 5, sha, vs...)
	if w.embeds.Load()+w2.embeds.Load() != 4 || w2.embeds.Load() == 0 {
		t.Errorf("reparto: %d y %d tareas", w.embeds.Load(), w2.embeds.Load())
	}

	// Mal formada: ERROR 1 con el reqId.
	ms.enviar(cable.Embed, new(cable.Escritor).U64(6).Sha(sha).U16(1).Bytes(make([]byte, 10)))
	if l := ms.leer(cable.Error); l.U16() != cable.CodMalFormada || l.U64() != 6 {
		t.Error("recorte corto: se esperaba ERROR 1")
	}

	ms.enviar(cable.AIStatusReq, new(cable.Escritor).U64(7))
	l := ms.leer(cable.AIStatus)
	if l.U64() != 7 || l.U16() != 2 || l.Str() != "w1" || l.U8() != 1 {
		t.Error("AI_STATUS: workers")
	}
	l.U16()
	l.F32()
	l.Str()
	l.U8()
	l.U16()
	l.F32()
	if l.U16() != 1 || l.Sha() != sha || l.Fin() != nil {
		t.Error("AI_STATUS: modelos")
	}
}

func TestWorkerCaidoYOcupado(t *testing.T) {
	c := configPrueba(t, "A")
	c.ColaRecortes = 64
	s := arrancar(t, c)
	ms := mainServer(t, s, "r1")
	sha := modeloDe(t, s, 1)
	malo := nuevoWorker(t, s, "w1", 2)
	esperarCarga(t, s, sha, 1)
	malo.mudo.Store(true)
	ms.embed(1, sha, 5)
	esperar(t, "la tarea llega al worker", time.Second, func() bool { return malo.embeds.Load() == 1 })
	nuevoWorker(t, s, "w2", 2)
	esperarCarga(t, s, sha, 2)
	malo.morir()
	comprobar(t, ms.leer(cable.EmbedResult), 1, sha, 5) // la termina el otro

	// Cola llena: BUSY. Con el único worker ocupado (2 créditos de 16) entran 64 más.
	s.desp.mu.Lock()
	for _, w := range s.desp.workers {
		w.credito = 0
	}
	s.desp.mu.Unlock()
	ms.embed(2, sha, make([]byte, 64)...)
	ms.embed(3, sha, 1)
	if l := ms.leer(cable.Busy); l.U64() != 3 {
		t.Error("BUSY")
	}
	// Lo que el MainServer ya no espera se descarta de la cola.
	esperar(t, "la cola se vacía", 3*time.Second, func() bool {
		s.desp.mu.Lock()
		defer s.desp.mu.Unlock()
		return s.desp.enCola == 0 && len(s.desp.cola) == 0
	})
}

func TestWorkerMudoSeDaPorCaido(t *testing.T) {
	c := configPrueba(t, "A")
	c.Silencio = 300 * time.Millisecond
	s := arrancar(t, c)
	k := conectar(t, s.DirWorkers())
	k.enviar(cable.WRegister, new(cable.Escritor).Str("w").Str("x").Str("y").U16(1).U16(1).U16(1).U16(0))
	esperar(t, "registro", time.Second, func() bool { n, _ := s.desp.contar(); return n == 1 })
	esperar(t, "baja por silencio", 2*time.Second, func() bool { n, _ := s.desp.contar(); return n == 0 })
}

func TestGetModelYDescarga(t *testing.T) {
	c := configPrueba(t, "A")
	c.PlazoDescarga = 50 * time.Millisecond
	s := arrancar(t, c)
	ms := mainServer(t, s, "r1")
	viejo, nuevo := modeloDe(t, s, 1), modeloDe(t, s, 2)
	ms.enviar(cable.GetModel, new(cable.Escritor).U64(1).U8(2).Sha(viejo))
	var b []byte
	for parte, total := uint32(0), uint32(1); parte < total; parte++ {
		l := ms.leer(cable.ModelPart)
		if l.U64() != 1 || l.U8() != 2 || l.Sha() != viejo || l.U32() != parte {
			t.Fatal("MODEL_PART")
		}
		total = l.U32()
		b = append(b, l.Bytes()...)
		if total < 2 {
			t.Fatal("el modelo de prueba debía ocupar varias partes")
		}
	}
	if sha, _ := s.alm.Guardar(almacen.Modelo, b); sha != viejo {
		t.Error("el archivo llegó distinto")
	}
	ms.enviar(cable.GetModel, new(cable.Escritor).U64(2).U8(2).Sha(cable.Sha{1}))
	if l := ms.leer(cable.Error); l.U16() != cable.CodNoEncontrado || l.U64() != 2 {
		t.Error("GET_MODEL desconocido")
	}

	nuevoWorker(t, s, "w1", 2)
	esperarCarga(t, s, viejo, 1)
	esperarCarga(t, s, nuevo, 1)
	time.Sleep(60 * time.Millisecond)
	s.desp.descargar(time.Now())
	s.desp.mu.Lock()
	defer s.desp.mu.Unlock()
	if w := s.desp.workers["w1"]; w.cargados[viejo] || !w.cargados[nuevo] {
		t.Error("debía soltar el viejo y conservar el más reciente")
	}
}

func TestJuntaLosQueEsperan(t *testing.T) {
	s := arrancar(t, configPrueba(t, "A"))
	a, b := mainServer(t, s, "r1"), mainServer(t, s, "r1")
	sha := modeloDe(t, s, 1)
	w := nuevoWorker(t, s, "w1", 1)
	esperarCarga(t, s, sha, 1)
	w.demora.Store(int64(100 * time.Millisecond))
	// Dos MainServer con los mismos reqId: el primero ocupa el crédito y los otros 20 recortes esperan.
	for i := 0; i < 10; i++ {
		a.embed(uint64(i+1), sha, byte(i))
		b.embed(uint64(i+1), sha, byte(50+i))
		time.Sleep(time.Millisecond)
	}
	for i := 0; i < 10; i++ {
		comprobar(t, a.leer(cable.EmbedResult), uint64(i+1), sha, byte(i))
		comprobar(t, b.leer(cable.EmbedResult), uint64(i+1), sha, byte(50+i))
	}
	if n := w.embeds.Load(); n > 4 {
		t.Errorf("20 recortes en %d tareas", n)
	}
}
