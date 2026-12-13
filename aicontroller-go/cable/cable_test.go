package cable

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"strings"
	"testing"
)

func sha(s string) Sha { return sha256.Sum256([]byte(s)) }

func hx(t *testing.T, s string) []byte {
	t.Helper()
	b, err := hex.DecodeString(strings.ReplaceAll(s, " ", ""))
	if err != nil {
		t.Fatal(err)
	}
	return b
}

const emb2 = "00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5"
const det = "00 00 00 20 3c 2d 49 3a 01 a7 5b fe cc 82 d8 6c eb 18 0a 13 18 d5 0f 3e c9 ae 1a 8c a9 ec a8 d2 6e 52 79 06"

// Ejemplos de interfaces.md §1.2, §3, §4 y §8, copiados.
func TestEjemplos(t *testing.T) {
	e := func() *Escritor { return &Escritor{} }
	uno := make([]float32, 128)
	uno[0] = 1
	grad := e().F32(0.5).F32(-0.25).Carga()
	casos := []struct {
		nombre string
		tipo   uint8
		carga  *Escritor
		hex    string
	}{
		{"ERROR", Error, e().U16(20).U64(3).Str("la foto 2 no tiene rostro"),
			"00 00 00 26 01 00 14 00 00 00 00 00 00 00 03 00 19 6c 61 20 66 6f 74 6f 20 32 20 6e 6f 20 74 69 65 6e 65 20 72 6f 73 74 72 6f"},
		{"AI_HELLO", AIHello, e().U8(1).Str("demo1"), "00 00 00 09 90 01 00 05 64 65 6d 6f 31"},
		{"AI_WELCOME", AIWelcome, e().Str("A").U16(3).U16(1), "00 00 00 08 91 00 01 41 00 03 00 01"},
		{"GET_MODEL", GetModel, e().U64(5).U8(1).Sha(sha("det")), "00 00 00 2e 92 00 00 00 00 00 00 00 05 01 " + det},
		{"MODEL_PART", ModelPart, e().U64(5).U8(1).Sha(sha("det")).U32(0).U32(1).Bytes([]byte("CUBW")),
			"00 00 00 3e 93 00 00 00 00 00 00 00 05 01 " + det + " 00 00 00 00 00 00 00 01 00 00 00 04 43 55 42 57"},
		{"EMBED_RESULT", EmbedResult, e().U64(6).Sha(sha("emb2")).U16(1).Vec(uno),
			"00 00 02 33 95 00 00 00 00 00 00 00 06 " + emb2 + " 00 01 00 00 00 80 3f 80 00 00" + strings.Repeat("00 00 00 00", 127)},
		{"VERSION_NOT_LOADED", VersionNotLoaded, e().U64(6).Sha(sha("emb2")), "00 00 00 2d 96 00 00 00 00 00 00 00 06 " + emb2},
		{"BUSY", Busy, e().U64(6), "00 00 00 09 97 00 00 00 00 00 00 00 06"},
		{"TRAIN_ACK", TrainAck, e().U64(7).U64(14).U8(0), "00 00 00 12 99 00 00 00 00 00 00 00 07 00 00 00 00 00 00 00 0e 00"},
		{"TRAIN_STATUS", TrainStatus, e().U64(14).U8(1).U32(3).U32(20).F32(2.5).F32(0.4),
			"00 00 00 1a 9a 00 00 00 00 00 00 00 0e 01 00 00 00 03 00 00 00 14 40 20 00 00 3e cc cc cd"},
		{"MODEL_READY", ModelReady, e().U64(14).U8(2).Sha(sha("emb2")), "00 00 00 2e 9b 00 00 00 00 00 00 00 0e 02 " + emb2},
		{"W_REGISTER", WRegister, e().Str("pc2-w1").Str("cpp").Str("linux").U16(8).U16(8).U16(2).U16(0),
			"00 00 00 1d a0 00 06 70 63 32 2d 77 31 00 03 63 70 70 00 05 6c 69 6e 75 78 00 08 00 08 00 02 00 00"},
		{"W_WELCOME", WWelcome, e().Str("A").U8(1).U16(0), "00 00 00 07 a1 00 01 41 01 00 00"},
		{"W_LOAD", WLoad, e().Sha(sha("emb2")), "00 00 00 25 a5 " + emb2},
		{"W_LOADED", WLoaded, e().Sha(sha("emb2")).U8(1), "00 00 00 26 a6 " + emb2 + " 01"},
		{"W_RESULT_GRAD", WResultGrad, e().U64(9).U32(120).U16(1).F32(2).U32(0).U32(0).U32(1).Bytes(grad),
			"00 00 00 2b ab 00 00 00 00 00 00 00 09 00 00 00 78 00 01 40 00 00 00 00 00 00 00 00 00 00 00 00 00 00 01 00 00 00 08 3f 00 00 00 be 80 00 00"},
		{"W_HEARTBEAT", WHeartbeat, e().U16(1).F32(0.5), "00 00 00 07 ad 00 01 3f 00 00 00"},
		{"W_CANCEL", WCancel, e().U64(14), "00 00 00 09 ae 00 00 00 00 00 00 00 0e"},
		{"C_HAVE", CHave, e().U32(1).Sha(sha("emb2")), "00 00 00 29 b1 00 00 00 01 " + emb2},
		{"C_JOB", CJob, e().U64(14).U8(2).U32(20).Sha(sha("emb2")),
			"00 00 00 32 b4 00 00 00 00 00 00 00 0e 02 00 00 00 14 " + emb2},
	}
	for _, c := range casos {
		esperado := hx(t, c.hex)
		if got := Codificar(c.tipo, c.carga.Carga()); !bytes.Equal(got, esperado) {
			t.Errorf("%s:\n  %x\nse esperaba\n  %x", c.nombre, got, esperado)
		}
		tipo, carga, err := Leer(bytes.NewReader(esperado))
		if err != nil || tipo != c.tipo || !bytes.Equal(carga, c.carga.Carga()) {
			t.Errorf("%s: al leer: tipo %x, error %v", c.nombre, tipo, err)
		}
	}
	embed := Codificar(Embed, e().U64(6).Sha(sha("emb2")).U16(1).Bytes(make([]byte, BytesRecorte)).Carga())
	if p := hx(t, "00 00 10 33 94 00 00 00 00 00 00 00 06 "+emb2+" 00 01 00 00 10 00"); !bytes.HasPrefix(embed, p) || len(embed) != 4+0x1033 {
		t.Errorf("EMBED: %x", embed[:60])
	}
	tarea := Codificar(WTaskGrad, e().U64(9).U64(14).U32(3).U16(1).U32(5).Bytes(make([]byte, BytesRecorte)).Carga())
	if p := hx(t, "00 00 10 1f aa 00 00 00 00 00 00 00 09 00 00 00 00 00 00 00 0e 00 00 00 03 00 01 00 00 00 05 00 00 10 00"); !bytes.HasPrefix(tarea, p) || len(tarea) != 4+0x101f {
		t.Errorf("W_TASK_GRAD: %x", tarea[:40])
	}
}

func TestLectorRechaza(t *testing.T) {
	l := NuevoLector([]byte{0, 0, 0, 9, 1})
	if l.Bytes(); l.Err == nil {
		t.Error("bytes truncado aceptado")
	}
	l = NuevoLector([]byte{0xff, 0xff, 0xff, 0xff})
	if l.Vec(); l.Err == nil {
		t.Error("vec con largo absurdo aceptado")
	}
	l = NuevoLector([]byte{1, 2})
	l.U8()
	if l.Fin() == nil {
		t.Error("bytes sobrantes aceptados")
	}
	l = NuevoLector((&Escritor{}).Bytes(make([]byte, 31)).Carga())
	if l.Sha(); l.Err == nil {
		t.Error("sha de 31 bytes aceptado")
	}
	for _, c := range []string{"00000000", "00100002 01"} {
		if _, _, err := Leer(bytes.NewReader(append(hx(t, c), 0, 0))); err == nil {
			t.Errorf("largo %s aceptado", c)
		}
	}
}

func TestPartes(t *testing.T) {
	for n, p := range map[int64]uint32{0: 1, 1: 1, MaxParte: 1, MaxParte + 1: 2} {
		if Partes(n) != p {
			t.Errorf("Partes(%d) = %d", n, Partes(n))
		}
	}
}
