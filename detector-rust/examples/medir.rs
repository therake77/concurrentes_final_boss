//! Mide milisegundos por frame con la arquitectura de `ALGORITMO.md` §9 y pesos aleatorios.
//!
//! `cargo run --release --example medir -- [ancho alto [repeticiones [cámaras]]]`
//!
//! Con `cámaras > 1` lanza un hilo por cámara, cada uno con su propio detector, detectando sin pausa a la vez.
//! `DETECTOR_HILOS` fija los hilos de cada detección.

#[path = "../tests/comun/mod.rs"]
mod comun;

use std::time::Instant;

use detector::detector::Detector;

fn main() {
    let mut args = std::env::args().skip(1).map(|a| a.parse::<usize>().expect("número"));
    let ancho = args.next().unwrap_or(640);
    let alto = args.next().unwrap_or(480);
    let repeticiones = args.next().unwrap_or(20).max(1);
    let camaras = args.next().unwrap_or(1).max(1);

    let modelo = comun::arquitectura_base(1).escribir();
    let gris = comun::Azar(2).bytes(ancho * alto);
    let det = Detector::desde_cubw(&modelo).expect("modelo");
    println!(
        "frame {ancho}x{alto}, {} hilos por detección, {camaras} cámara(s), {} escalas",
        det.hilos(),
        det.escalas(ancho, alto).len()
    );

    let inicio = Instant::now();
    let mut tiempos: Vec<f64> = std::thread::scope(|s| {
        let hilos: Vec<_> = (0..camaras)
            .map(|_| {
                s.spawn(|| {
                    let det = Detector::desde_cubw(&modelo).expect("modelo");
                    (0..repeticiones)
                        .map(|_| {
                            let t = Instant::now();
                            det.detectar(&gris, ancho, alto, 0.5, 16).expect("detectar");
                            t.elapsed().as_secs_f64() * 1000.0
                        })
                        .collect::<Vec<_>>()
                })
            })
            .collect();
        hilos.into_iter().flat_map(|h| h.join().expect("hilo")).collect()
    });
    let total = inicio.elapsed().as_secs_f64();
    tiempos.sort_by(f64::total_cmp);
    println!(
        "por frame: mediana {:.1} ms, mínimo {:.1} ms, p95 {:.1} ms; en total {:.1} frames/s",
        tiempos[tiempos.len() / 2],
        tiempos[0],
        tiempos[(tiempos.len() * 95 / 100).min(tiempos.len() - 1)],
        tiempos.len() as f64 / total
    );
}
