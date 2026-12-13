package control

import (
	"bufio"
	"io"
	"net"
	"sync"
	"time"

	"aicontroller/cable"
)

const (
	topeCola      = 64 << 20 // más que esto sin enviar: el otro extremo no lee y se corta
	topeColaLenta = 4 << 20  // las transferencias largas esperan a bajar de aquí
	plazoEscribir = 20 * time.Second
)

// conexion es un socket TCP con tramas.
//
// Goroutines: una escribe (escritor); lee la goroutine que atiende la conexión. Cualquiera puede llamar a enviar, que
// solo encola: nadie que tenga un candado del servidor se queda esperando a la red. Candado: mu protege la cola.
type conexion struct {
	c       net.Conn
	r       *bufio.Reader
	lectura time.Duration // sin un byte en este tiempo, leer falla; 0 = sin plazo

	mu      sync.Mutex
	hay     *sync.Cond
	cola    [][]byte
	bytes   int
	cerrada bool
}

func nuevaConexion(c net.Conn, lectura time.Duration) *conexion {
	k := &conexion{c: c, lectura: lectura}
	k.hay = sync.NewCond(&k.mu)
	k.r = bufio.NewReaderSize(plazoPorLectura{k}, 64<<10)
	go k.escritor()
	return k
}

// plazoPorLectura renueva el plazo en cada lectura: una trama grande por una red lenta no cuenta como silencio.
type plazoPorLectura struct{ k *conexion }

func (p plazoPorLectura) Read(b []byte) (int, error) {
	if p.k.lectura > 0 {
		p.k.c.SetReadDeadline(time.Now().Add(p.k.lectura))
	}
	return p.k.c.Read(b)
}

func (k *conexion) leer() (uint8, []byte, error) { return cable.Leer(k.r) }

func (k *conexion) enviar(tipo uint8, e *cable.Escritor) bool {
	return k.enviarTrama(cable.Codificar(tipo, e.Carga()))
}

// enviarTrama encola una trama ya codificada, que no se puede modificar después (los pesos se comparten entre workers).
func (k *conexion) enviarTrama(t []byte) bool {
	k.mu.Lock()
	defer k.mu.Unlock()
	if !k.cerrada && k.bytes+len(t) > topeCola {
		k.cerrarConCandado()
	}
	if k.cerrada {
		return false
	}
	k.cola = append(k.cola, t)
	k.bytes += len(t)
	k.hay.Broadcast()
	return true
}

// enviarLento espera a que la cola baje antes de encolar: lo usan las transferencias de archivos, cada una en su
// goroutine, para no llenar la memoria y dejar que se intercalen otras tramas.
func (k *conexion) enviarLento(tipo uint8, e *cable.Escritor) bool {
	k.mu.Lock()
	for !k.cerrada && k.bytes > topeColaLenta {
		k.hay.Wait()
	}
	k.mu.Unlock()
	return k.enviar(tipo, e)
}

func (k *conexion) errorA(codigo uint16, reqId uint64, msg string) bool {
	return k.enviar(cable.Error, new(cable.Escritor).U16(codigo).U64(reqId).Str(msg))
}

func (k *conexion) escritor() {
	for {
		k.mu.Lock()
		for !k.cerrada && len(k.cola) == 0 {
			k.hay.Wait()
		}
		if k.cerrada {
			k.mu.Unlock()
			return
		}
		t := k.cola[0]
		k.cola[0] = nil
		k.cola = k.cola[1:]
		k.mu.Unlock()
		k.c.SetWriteDeadline(time.Now().Add(plazoEscribir))
		_, err := k.c.Write(t)
		k.mu.Lock()
		k.bytes -= len(t)
		k.hay.Broadcast()
		k.mu.Unlock()
		if err != nil {
			k.cerrar()
			return
		}
	}
}

func (k *conexion) cerrar() {
	k.mu.Lock()
	k.cerrarConCandado()
	k.mu.Unlock()
}

func (k *conexion) cerrarConCandado() {
	if !k.cerrada {
		k.cerrada = true
		k.cola = nil
		k.c.Close()
		k.hay.Broadcast()
	}
}

// enviarArchivo transfiere un blob en partes de 900 000 B; cabecera arma lo que va delante de cada una.
func (k *conexion) enviarArchivo(f io.Reader, largo int64, tipo uint8, cabecera func() *cable.Escritor) error {
	total := cable.Partes(largo)
	b := make([]byte, cable.MaxParte)
	for parte := uint32(0); parte < total; parte++ {
		n := min(int64(cable.MaxParte), largo-int64(parte)*cable.MaxParte)
		if _, err := io.ReadFull(f, b[:n]); err != nil {
			return err
		}
		if !k.enviarLento(tipo, cabecera().U32(parte).U32(total).Bytes(b[:n])) {
			return net.ErrClosed
		}
	}
	return nil
}
