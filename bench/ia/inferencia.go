package main

import (
	"encoding/csv"
	"errors"
	"fmt"
	"math/rand"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"sync"
	"time"

	"aicontroller/cable"
)

// fila escribe una fila en un CSV, con la cabecera si el archivo es nuevo.
func fila(ruta string, cabecera, valores []string) error {
	if err := os.MkdirAll(filepath.Dir(ruta), 0o755); err != nil {
		return err
	}
	_, err := os.Stat(ruta)
	f, err2 := os.OpenFile(ruta, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o644)
	if err2 != nil {
		return err2
	}
	defer f.Close()
	w := csv.NewWriter(f)
	if err != nil {
		w.Write(cabecera)
	}
	w.Write(valores)
	w.Flush()
	return w.Error()
}

func f2(v float64) string { return strconv.FormatFloat(v, 'f', 2, 64) }

func percentil(ms []float64, p float64) float64 {
	if len(ms) == 0 {
		return 0
	}
	i := int(p*float64(len(ms))+0.999999) - 1
	return ms[min(len(ms)-1, max(0, i))]
}

type opInferencia struct {
	controllers  []string
	modelo       cable.Sha
	lote         int
	concurrencia int
	calienta     time.Duration
	mide         time.Duration
	red, modo    string
	salida       string
}

// inferencia mide recortes por segundo y latencia de EMBED en lazo cerrado: cada hilo pide el siguiente lote al recibir
// el anterior. Las peticiones alternan entre los controllers, como hace MainServer.
func inferencia(o opInferencia) error {
	var ks []*cliente
	for _, d := range o.controllers {
		k, err := conectar(d, "banco")
		if err != nil {
			return err
		}
		defer k.c.Close()
		ks = append(ks, k)
	}
	azar := rand.New(rand.NewSource(1))
	recortes := make([][]byte, o.lote)
	for i := range recortes {
		recortes[i] = make([]byte, cable.BytesRecorte)
		azar.Read(recortes[i])
	}
	for _, k := range ks { // que el modelo esté cargado antes de medir
		for fin := time.Now().Add(30 * time.Second); ; time.Sleep(200 * time.Millisecond) {
			_, err := k.embed(o.modelo, recortes[:1], 2*time.Second)
			if err == nil {
				break
			}
			if !errors.Is(err, errSinModelo) || time.Now().After(fin) {
				return fmt.Errorf("el modelo no se pudo usar: %w", err)
			}
		}
	}
	// Con los modelos cargados en todos los workers, no solo en el primero.
	time.Sleep(o.calienta)

	var mu sync.Mutex
	var ms []float64
	ocupados, fallidos := 0, 0
	inicio := time.Now()
	fin := inicio.Add(o.mide)
	var wg sync.WaitGroup
	for h := 0; h < o.concurrencia; h++ {
		wg.Add(1)
		go func(h int) {
			defer wg.Done()
			for i := h; time.Now().Before(fin); i++ {
				t := time.Now()
				_, err := ks[i%len(ks)].embed(o.modelo, recortes, 5*time.Second)
				d := float64(time.Since(t).Microseconds()) / 1000
				mu.Lock()
				if err == nil {
					ms = append(ms, d)
				} else if errors.Is(err, errOcupado) {
					ocupados++
				} else {
					fallidos++
				}
				mu.Unlock()
				if err != nil {
					time.Sleep(5 * time.Millisecond)
				}
			}
		}(h)
	}
	wg.Wait()
	seg := time.Since(inicio).Seconds()
	sort.Float64s(ms)
	porSeg := float64(len(ms)*o.lote) / seg
	fmt.Printf("%-12s %2d workers, %2d en vuelo, lote %2d: %8.1f recortes/s, p50 %6.1f ms, p99 %6.1f ms (BUSY %d, fallidas %d)\n",
		o.modo, ks[0].workers, o.concurrencia, o.lote, porSeg, percentil(ms, 0.5), percentil(ms, 0.99), ocupados, fallidos)
	return fila(filepath.Join(o.salida, "inferencia.csv"),
		[]string{"fecha", "red", "modo", "workers", "concurrencia", "lote", "segundos", "recortes_por_s", "p50_ms", "p99_ms", "busy", "fallidas"},
		[]string{time.Now().Format(time.RFC3339), o.red, o.modo, strconv.Itoa(ks[0].workers), strconv.Itoa(o.concurrencia),
			strconv.Itoa(o.lote), f2(seg), f2(porSeg), f2(percentil(ms, 0.5)), f2(percentil(ms, 0.99)), strconv.Itoa(ocupados), strconv.Itoa(fallidos)})
}
