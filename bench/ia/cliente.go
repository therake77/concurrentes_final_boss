package main

import (
	"errors"
	"fmt"
	"net"
	"sync"
	"time"

	"aicontroller/cable"
)

var errOcupado = errors.New("BUSY")
var errSinModelo = errors.New("VERSION_NOT_LOADED")

type respuesta struct {
	tipo  uint8
	carga []byte
}

// cliente habla con un controller como lo haría un MainServer (interfaces.md §3).
//
// Goroutines: una lee y entrega cada respuesta a quien la pidió. Candado: mu protege el socket al escribir y el mapa de
// pendientes.
type cliente struct {
	c       net.Conn
	workers int
	avisos  chan respuesta // TRAIN_STATUS y MODEL_READY

	mu     sync.Mutex
	reqId  uint64
	espera map[uint64]chan respuesta
}

func conectar(dir, corrida string) (*cliente, error) {
	c, err := net.DialTimeout("tcp", dir, 3*time.Second)
	if err != nil {
		return nil, err
	}
	k := &cliente{c: c, avisos: make(chan respuesta, 4096), espera: map[uint64]chan respuesta{}}
	c.Write(cable.Codificar(cable.AIHello, new(cable.Escritor).U8(0).Str(corrida).Carga()))
	c.SetReadDeadline(time.Now().Add(5 * time.Second))
	tipo, carga, err := cable.Leer(c)
	if err != nil || tipo != cable.AIWelcome {
		c.Close()
		return nil, fmt.Errorf("%s no respondió AI_WELCOME: %v", dir, err)
	}
	c.SetReadDeadline(time.Time{})
	l := cable.NuevoLector(carga)
	l.Str()
	k.workers = int(l.U16()) + int(l.U16())
	go k.leer()
	return k, nil
}

func (k *cliente) leer() {
	for {
		tipo, carga, err := cable.Leer(k.c)
		if err != nil {
			k.mu.Lock()
			for _, ch := range k.espera {
				close(ch)
			}
			k.espera = nil
			k.mu.Unlock()
			close(k.avisos)
			return
		}
		if tipo == cable.TrainStatus || tipo == cable.ModelReady {
			select {
			case k.avisos <- respuesta{tipo, carga}:
			default: // nadie los mira (modo inferencia)
			}
			continue
		}
		l := cable.NuevoLector(carga)
		if tipo == cable.Error {
			l.U16()
		}
		id := l.U64()
		k.mu.Lock()
		ch := k.espera[id]
		delete(k.espera, id)
		k.mu.Unlock()
		if ch != nil {
			ch <- respuesta{tipo, carga}
		}
	}
}

func (k *cliente) pedir(tipo uint8, armar func(id uint64) *cable.Escritor, plazo time.Duration) (respuesta, error) {
	ch := make(chan respuesta, 1)
	k.mu.Lock()
	if k.espera == nil {
		k.mu.Unlock()
		return respuesta{}, net.ErrClosed
	}
	k.reqId++
	id := k.reqId
	k.espera[id] = ch
	_, err := k.c.Write(cable.Codificar(tipo, armar(id).Carga()))
	k.mu.Unlock()
	if err != nil {
		return respuesta{}, err
	}
	t := time.NewTimer(plazo)
	defer t.Stop()
	select {
	case r, ok := <-ch:
		if !ok {
			return r, net.ErrClosed
		}
		if r.tipo == cable.Error {
			l := cable.NuevoLector(r.carga)
			codigo := l.U16()
			l.U64()
			return r, fmt.Errorf("ERROR %d: %s", codigo, l.Str())
		}
		return r, nil
	case <-t.C:
		k.mu.Lock()
		delete(k.espera, id)
		k.mu.Unlock()
		return respuesta{}, fmt.Errorf("sin respuesta en %v", plazo)
	}
}

func (k *cliente) embed(sha cable.Sha, recortes [][]byte, plazo time.Duration) ([][]float32, error) {
	r, err := k.pedir(cable.Embed, func(id uint64) *cable.Escritor {
		e := new(cable.Escritor).U64(id).Sha(sha).U16(uint16(len(recortes)))
		for _, x := range recortes {
			e.Bytes(x)
		}
		return e
	}, plazo)
	if err != nil {
		return nil, err
	}
	switch r.tipo {
	case cable.Busy:
		return nil, errOcupado
	case cable.VersionNotLoaded:
		return nil, errSinModelo
	}
	l := cable.NuevoLector(r.carga)
	l.U64()
	l.Sha()
	n := int(l.U16())
	v := make([][]float32, 0, len(recortes))
	for i := 0; i < n && l.Err == nil; i++ {
		v = append(v, l.Vec())
	}
	if l.Fin() != nil || n != len(recortes) {
		return nil, cable.ErrMalFormada
	}
	return v, nil
}
