//! Reducción bilineal, recorte, NMS y escalas (`ALGORITMO.md` §2, §3, §5 y §6).

mod comun;

use comun::*;
use detector::detector::Detector;
use detector::imagen::{muestra, recortar, reducir_filas, BYTES_RECORTE};
use detector::nms::{iou, suprimir, Candidata};

fn reducir(gris: &[u8], w: usize, h: usize, rw: usize, rh: usize) -> Vec<f32> {
    let columnas: Vec<_> = (0..rw).map(|x| muestra(x, w, rw)).collect();
    let mut s = vec![0.0; rw * rh];
    reducir_filas(gris, w, h, rh, &columnas, 0, &mut s);
    s
}

#[test]
fn bilineal_con_centros_de_pixel() {
    let gris = [0, 60, 120, 30, 90, 150];
    // Mismo tamaño: los mismos píxeles entre 255.
    let igual: Vec<f32> = gris.iter().map(|&p| (f64::from(p) / 255.0) as f32).collect();
    assert_eq!(reducir(&gris, 3, 2, 3, 2), igual);
    // 3 → 2: sx = 0,25 y 1,75.
    let r = reducir(&gris[..3], 3, 1, 2, 1);
    assert_eq!(r, vec![(15.0f64 / 255.0) as f32, (105.0f64 / 255.0) as f32]);
    // 4×4 → 2×2: cada salida promedia su bloque de 2×2.
    let g: Vec<u8> = (0..16).map(|i| i * 10).collect();
    let r = reducir(&g, 4, 4, 2, 2);
    let esperado = [25.0f64, 45.0, 105.0, 125.0].map(|v| (v / 255.0) as f32);
    assert_eq!(r, esperado);
    // Ampliar: los bordes se recortan a [0, W − 1].
    let r = reducir(&[10, 20], 2, 1, 4, 1);
    let esperado = [10.0f64, 12.5, 17.5, 20.0].map(|v| (v / 255.0) as f32);
    assert_eq!(r, esperado);
}

#[test]
fn las_filas_sueltas_son_las_de_la_imagen_entera() {
    let gris = Azar(7).bytes(97 * 53);
    let entera = reducir(&gris, 97, 53, 41, 23);
    let columnas: Vec<_> = (0..41).map(|x| muestra(x, 97, 41)).collect();
    let mut parte = vec![0.0; 41 * 5];
    reducir_filas(&gris, 97, 53, 23, &columnas, 11, &mut parte);
    assert_eq!(parte, entera[11 * 41..16 * 41]);
}

/// Recorte construido paso a paso como lo describe `ALGORITMO.md` §6.
fn recorte_directo(gris: &[u8], w: i64, h: i64, caja: (i64, i64, i64, i64)) -> Vec<u8> {
    let (x, y, ancho, alto) = caja;
    let lado = (1.2 * ancho.max(alto) as f64 + 0.5).floor() as i64;
    let suelo = |a: i64| (a as f64 / 2.0).floor() as i64;
    let (ox, oy) = (suelo(2 * x + ancho - lado), suelo(2 * y + alto - lado));
    let mut q = Vec::new();
    for v in 0..lado {
        for u in 0..lado {
            q.push(gris[((oy + v).clamp(0, h - 1) * w + (ox + u).clamp(0, w - 1)) as usize]);
        }
    }
    let l = lado as usize;
    let mut s = Vec::new();
    for j in 0..64 {
        for i in 0..64 {
            let (mx, my) = (muestra(i, l, 64), muestra(j, l, 64));
            let p = |a: usize, b: usize| f64::from(q[a * l + b]);
            let v = (1.0 - my.f) * ((1.0 - mx.f) * p(my.i0, mx.i0) + mx.f * p(my.i0, mx.i1))
                + my.f * ((1.0 - mx.f) * p(my.i1, mx.i0) + mx.f * p(my.i1, mx.i1));
            s.push((v + 0.5).floor().clamp(0.0, 255.0) as u8);
        }
    }
    s
}

#[test]
fn recorte_con_replica_de_bordes() {
    let (w, h) = (90u32, 70u32);
    let gris = Azar(8).bytes((w * h) as usize);
    let cajas = [
        (30, 20, 24, 24),
        (0, 0, 24, 24),
        (66, 46, 24, 24),
        (0, 0, 90, 70),  // el cuadrado se sale por los cuatro lados
        (80, 1, 10, 33), // no cuadrada
        (5, 5, 1, 1),
        (3, 4, 7, 4), // 2x + ancho − L negativo e impar: división hacia abajo
    ];
    for (x, y, a, b) in cajas {
        let mut s = vec![0; BYTES_RECORTE];
        recortar(&gris, w as usize, h as usize, x, y, a, b, &mut s);
        let esperado = recorte_directo(
            &gris,
            i64::from(w),
            i64::from(h),
            (i64::from(x), i64::from(y), i64::from(a), i64::from(b)),
        );
        assert_eq!(s, esperado, "caja {x},{y},{a},{b}");
    }
}

#[test]
fn recorte_replica_y_redondea_la_mitad_hacia_arriba() {
    // Columna 0 blanca, resto negro: con una caja en el borde izquierdo, lo que queda fuera repite el blanco.
    let (w, h) = (200, 150);
    let mut gris = vec![0u8; w * h];
    for f in 0..h {
        gris[f * w] = 255;
    }
    let mut s = vec![0; BYTES_RECORTE];
    // L = 120, ox = floor((0 + 100 − 120) / 2) = −10: las columnas −10..0 repiten la 0.
    recortar(&gris, w, h, 0, 20, 100, 100, &mut s);
    assert_eq!(s[0], 255);
    assert_eq!(s[63], 0);

    // Damero 0/255 y lado 128: cada salida promedia 4 píxeles = 127,5, que se redondea a 128.
    let damero: Vec<u8> = (0..w * h)
        .map(|i| if (i % w + i / w) % 2 == 0 { 0 } else { 255 })
        .collect();
    // 1,2 · 107 = 128,4 → L = 128.
    recortar(&damero, w, h, 40, 20, 107, 107, &mut s);
    assert!(s.iter().all(|&p| p == 128));
}

fn caja(x: u32, y: u32, lado: u32, puntuacion: f32) -> Candidata {
    Candidata {
        x,
        y,
        ancho: lado,
        alto: lado,
        puntuacion,
    }
}

#[test]
fn superposicion() {
    let a = caja(0, 0, 10, 0.9);
    assert_eq!(iou(&a, &a), 1.0);
    assert_eq!(iou(&a, &caja(10, 0, 10, 0.5)), 0.0);
    assert_eq!(iou(&a, &caja(50, 50, 10, 0.5)), 0.0);
    assert_eq!(iou(&a, &caja(5, 0, 10, 0.5)), 50.0 / 150.0);
    assert_eq!(iou(&a, &caja(2, 2, 5, 0.5)), 0.25);
}

#[test]
fn nms_orden_empates_y_umbral_estricto() {
    let a = caja(0, 0, 10, 0.8);
    let b = caja(5, 0, 10, 0.9); // IoU con a = 1/3
    let c = caja(100, 0, 10, 0.9); // empata con b y se generó después
    assert_eq!(suprimir(vec![a, b, c], 0.3, 10), vec![b, c]);
    assert_eq!(suprimir(vec![a, c, b], 0.3, 10), vec![c, b]);
    // IoU igual al umbral no elimina: hace falta que sea mayor.
    assert_eq!(suprimir(vec![a, b], 1.0 / 3.0, 10), vec![b, a]);
    assert_eq!(suprimir(vec![a, b, c], 0.3, 1), vec![b]);
    assert!(suprimir(vec![a, b, c], 0.3, 0).is_empty());
    // Voraz: lo eliminado no elimina a otros. Cada una solapa 6/14 con la siguiente y 2/18 con la otra.
    let (x, y, w) = (caja(0, 0, 10, 0.9), caja(4, 0, 10, 0.8), caja(8, 0, 10, 0.7));
    assert_eq!(suprimir(vec![w, y, x], 0.3, 10), vec![x, w]);
}

/// El corte anticipado al llegar a `maximo` da lo mismo que el algoritmo escrito al pie de la letra.
#[test]
fn nms_igual_que_la_version_literal() {
    let mut z = Azar(9);
    for _ in 0..200 {
        let n = z.menor_que(80) as usize;
        let candidatas: Vec<_> = (0..n)
            .map(|_| {
                caja(
                    z.menor_que(60) as u32,
                    z.menor_que(60) as u32,
                    1 + z.menor_que(30) as u32,
                    z.menor_que(10) as f32 / 10.0,
                )
            })
            .collect();
        let mut quedan = candidatas.clone();
        quedan.sort_by(|a, b| b.puntuacion.total_cmp(&a.puntuacion));
        let mut literal = Vec::new();
        while !quedan.is_empty() {
            let primera = quedan.remove(0);
            quedan.retain(|c| iou(&primera, c) <= 0.3);
            literal.push(primera);
        }
        let maximo = z.menor_que(8) as usize;
        literal.truncate(maximo);
        assert_eq!(suprimir(candidatas, 0.3, maximo), literal);
    }
}

#[test]
fn escalas() {
    let d = Detector::desde_cubw(&arquitectura_base(1).escribir()).expect("modelo");
    let e = d.escalas(640, 480);
    assert_eq!(e[0], (384, 288)); // f = 24 / 40
    assert_eq!(e[1], (307, 230)); // f = 24 / 50
    assert_eq!(e.len(), 12);
    assert_eq!(d.escalas(40, 40), vec![(24, 24)]);
    assert!(d.escalas(39, 500).is_empty());
    // Frame más chico que caraMínPx: cero cajas, no un error.
    assert_eq!(d.detectar(&[0; 39 * 39], 39, 39, 0.0, 5), Ok(vec![]));
}

/// Con umbral 0 todas las ventanas son candidatas: las cajas deben quedar dentro del frame.
#[test]
fn las_cajas_quedan_dentro_del_frame() {
    let d = Detector::desde_cubw(&arquitectura_base(6).escribir()).expect("modelo");
    for (w, h) in [(41, 43), (97, 61), (333, 247)] {
        let gris = Azar(10).bytes(w * h);
        let cajas = d.detectar(&gris, w, h, 0.0, 10_000).expect("detectar");
        assert!(!cajas.is_empty());
        for c in &cajas {
            assert!(c.ancho >= 1 && c.alto >= 1);
            assert!((c.x + c.ancho) as usize <= w && (c.y + c.alto) as usize <= h, "{c:?} en {w}×{h}");
        }
        assert!(cajas.windows(2).all(|p| p[0].puntuacion >= p[1].puntuacion));
    }
}
