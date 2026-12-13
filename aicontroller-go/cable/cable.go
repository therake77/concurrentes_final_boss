// Package cable codifica y decodifica las tramas del sistema (interfaces.md §1): u32 largo | u8 tipo | carga, todo
// big-endian. No tiene estado compartido ni goroutines.
package cable

import (
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"math"
)

const (
	MaxCarga     = 1 << 20 // 1 MiB
	MaxParte     = 900000  // datos de una transferencia por partes
	BytesRecorte = 64 * 64
)

// Tipos de trama (interfaces.md §1.1).
const (
	Error = 0x01
	Ping  = 0x02
	Pong  = 0x03

	AIHello          = 0x90
	AIWelcome        = 0x91
	GetModel         = 0x92
	ModelPart        = 0x93
	Embed            = 0x94
	EmbedResult      = 0x95
	VersionNotLoaded = 0x96
	Busy             = 0x97
	Train            = 0x98
	TrainAck         = 0x99
	TrainStatus      = 0x9A
	ModelReady       = 0x9B
	AIStatusReq      = 0x9C
	AIStatus         = 0x9D

	WRegister    = 0xA0
	WWelcome     = 0xA1
	WRole        = 0xA2
	WModelReq    = 0xA3
	WModelPart   = 0xA4
	WLoad        = 0xA5
	WLoaded      = 0xA6
	WUnload      = 0xA7
	WTaskEmbed   = 0xA8
	WResultEmbed = 0xA9
	WTaskGrad    = 0xAA
	WResultGrad  = 0xAB
	WWeights     = 0xAC
	WHeartbeat   = 0xAD
	WCancel      = 0xAE

	CHello    = 0xB0
	CHave     = 0xB1
	CWant     = 0xB2
	CBlobPart = 0xB3
	CJob      = 0xB4
)

// Códigos de ERROR (interfaces.md §1.2).
const (
	CodMalFormada   = 1
	CodNoEncontrado = 10
	CodInterno      = 99
)

// Sha es un SHA-256.
type Sha [32]byte

func (s Sha) String() string { return hex.EncodeToString(s[:]) }

// Corto son los primeros 12 dígitos, para los mensajes.
func (s Sha) Corto() string { return s.String()[:12] }

// ShaDeHex lee un SHA-256 en hexadecimal.
func ShaDeHex(h string) (Sha, error) {
	var s Sha
	b, err := hex.DecodeString(h)
	if err != nil || len(b) != 32 {
		return s, fmt.Errorf("no es un SHA-256 en hexadecimal: %q", h)
	}
	copy(s[:], b)
	return s, nil
}

// ErrMalFormada: la carga no se puede decodificar o le sobran bytes.
var ErrMalFormada = errors.New("carga mal formada")

// Escritor arma una carga. Los métodos se encadenan.
type Escritor struct{ b []byte }

func (e *Escritor) U8(v uint8) *Escritor   { e.b = append(e.b, v); return e }
func (e *Escritor) U16(v uint16) *Escritor { e.b = binary.BigEndian.AppendUint16(e.b, v); return e }
func (e *Escritor) U32(v uint32) *Escritor { e.b = binary.BigEndian.AppendUint32(e.b, v); return e }
func (e *Escritor) U64(v uint64) *Escritor { e.b = binary.BigEndian.AppendUint64(e.b, v); return e }
func (e *Escritor) F32(v float32) *Escritor {
	return e.U32(math.Float32bits(v))
}

// Str escribe u16 largo + UTF-8; lo que pase de 65535 bytes se corta.
func (e *Escritor) Str(s string) *Escritor {
	if len(s) > math.MaxUint16 {
		s = s[:math.MaxUint16]
	}
	e.U16(uint16(len(s)))
	e.b = append(e.b, s...)
	return e
}

func (e *Escritor) Bytes(p []byte) *Escritor {
	e.U32(uint32(len(p)))
	e.b = append(e.b, p...)
	return e
}

func (e *Escritor) Sha(s Sha) *Escritor { return e.Bytes(s[:]) }

func (e *Escritor) Vec(v []float32) *Escritor {
	e.U32(uint32(len(v)))
	for _, x := range v {
		e.F32(x)
	}
	return e
}

// Crudo agrega bytes sin largo (cargas ya codificadas).
func (e *Escritor) Crudo(p []byte) *Escritor { e.b = append(e.b, p...); return e }

func (e *Escritor) Carga() []byte { return e.b }

// Lector recorre una carga. El primer error queda en Err y los métodos siguientes devuelven ceros.
type Lector struct {
	b   []byte
	Err error
}

func NuevoLector(b []byte) *Lector { return &Lector{b: b} }

func (l *Lector) tomar(n int) []byte {
	if l.Err != nil {
		return nil
	}
	if n < 0 || len(l.b) < n {
		l.Err = ErrMalFormada
		return nil
	}
	p := l.b[:n:n]
	l.b = l.b[n:]
	return p
}

func (l *Lector) U8() uint8 {
	if p := l.tomar(1); p != nil {
		return p[0]
	}
	return 0
}

func (l *Lector) U16() uint16 {
	if p := l.tomar(2); p != nil {
		return binary.BigEndian.Uint16(p)
	}
	return 0
}

func (l *Lector) U32() uint32 {
	if p := l.tomar(4); p != nil {
		return binary.BigEndian.Uint32(p)
	}
	return 0
}

func (l *Lector) U64() uint64 {
	if p := l.tomar(8); p != nil {
		return binary.BigEndian.Uint64(p)
	}
	return 0
}

func (l *Lector) F32() float32 { return math.Float32frombits(l.U32()) }

func (l *Lector) Str() string { return string(l.tomar(int(l.U16()))) }

// Bytes devuelve un tramo de la carga, sin copiarlo.
func (l *Lector) Bytes() []byte {
	n := l.U32()
	if n > MaxCarga {
		if l.Err == nil {
			l.Err = ErrMalFormada
		}
		return nil
	}
	return l.tomar(int(n))
}

func (l *Lector) Sha() Sha {
	var s Sha
	p := l.Bytes()
	if l.Err == nil && len(p) != 32 {
		l.Err = ErrMalFormada
		return s
	}
	copy(s[:], p)
	return s
}

func (l *Lector) Vec() []float32 {
	n := int(l.U32())
	if l.Err != nil || n > len(l.b)/4 {
		l.Err = ErrMalFormada
		return nil
	}
	v := make([]float32, n)
	for i := range v {
		v[i] = l.F32()
	}
	return v
}

// Crudo devuelve n bytes sin largo delante (archivos que superan una trama).
func (l *Lector) Crudo(n int) []byte { return l.tomar(n) }

// Restantes son los bytes sin leer.
func (l *Lector) Restantes() int { return len(l.b) }

// Fin devuelve el primer error, o ErrMalFormada si sobran bytes.
func (l *Lector) Fin() error {
	if l.Err == nil && len(l.b) != 0 {
		l.Err = ErrMalFormada
	}
	return l.Err
}

// Codificar arma la trama completa.
func Codificar(tipo uint8, carga []byte) []byte {
	if len(carga) > MaxCarga {
		panic(fmt.Sprintf("trama 0x%02x de %d bytes: la carga máxima es 1 MiB", tipo, len(carga)))
	}
	t := make([]byte, 5, 5+len(carga))
	binary.BigEndian.PutUint32(t, uint32(len(carga)+1))
	t[4] = tipo
	return append(t, carga...)
}

// Leer lee una trama. Un largo de 0 o mayor que 1 MiB + 1 es un error: hay que cerrar la conexión.
func Leer(r io.Reader) (tipo uint8, carga []byte, err error) {
	var c [5]byte
	if _, err = io.ReadFull(r, c[:]); err != nil {
		return 0, nil, err
	}
	n := binary.BigEndian.Uint32(c[:4])
	if n == 0 || n > MaxCarga+1 {
		return 0, nil, fmt.Errorf("largo de trama inválido: %d", n)
	}
	carga = make([]byte, n-1)
	if _, err = io.ReadFull(r, carga); err != nil {
		return 0, nil, err
	}
	return c[4], carga, nil
}

// Partes es el número de partes de una transferencia de n bytes (al menos 1).
func Partes(n int64) uint32 {
	if n <= 0 {
		return 1
	}
	return uint32((n + MaxParte - 1) / MaxParte)
}
