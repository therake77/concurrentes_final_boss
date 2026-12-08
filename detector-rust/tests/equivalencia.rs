//! La evaluación totalmente convolucional (convertida, por bandas y vectorizada) frente a un oráculo ingenuo
//! que aplica las capas **originales** del archivo: ventana por ventana y sobre la imagen completa.

mod comun;

use comun::*;
use detector::cubw;
use detector::detector::Detector;
use detector::red::{Red, Trabajo};

/// Tensor `c × h × w`; uno plano es `n × 1 × 1`.
#[derive(Clone)]
struct T {
    c: usize,
    h: usize,
    w: usize,
    v: Vec<f32>,
}

fn activar(act: i32, x: f32) -> f32 {
    match act {
        RELU => x.max(0.0),
        SIGMOIDE => 1.0 / (1.0 + (-x).exp()),
        TANH => x.tanh(),
        _ => x,
    }
}

fn aplicar(capa: &CapaP, t: T) -> T {
    match capa {
        CapaP::Conv {
            act,
            salidas,
            k,
            paso,
            relleno,
            pesos,
            sesgo,
        } => {
            let (k, p, s) = (*k as isize, *relleno as isize, *paso);
            let h = (t.h + 2 * relleno - k as usize) / s + 1;
            let w = (t.w + 2 * relleno - k as usize) / s + 1;
            let mut v = Vec::new();
            for o in 0..*salidas {
                for y in 0..h {
                    for x in 0..w {
                        let mut a = sesgo[o];
                        for c in 0..t.c {
                            for ky in 0..k {
                                for kx in 0..k {
                                    let iy = (y * s) as isize + ky - p;
                                    let ix = (x * s) as isize + kx - p;
                                    if iy >= 0 && ix >= 0 && iy < t.h as isize && ix < t.w as isize {
                                        let peso = pesos[((o * t.c + c) * k as usize + ky as usize)
                                            * k as usize
                                            + kx as usize];
                                        a += peso * t.v[(c * t.h + iy as usize) * t.w + ix as usize];
                                    }
                                }
                            }
                        }
                        v.push(activar(*act, a));
                    }
                }
            }
            T { c: *salidas, h, w, v }
        }
        CapaP::MaxPool { k, paso } => {
            let h = (t.h - k) / paso + 1;
            let w = (t.w - k) / paso + 1;
            let mut v = Vec::new();
            for c in 0..t.c {
                for y in 0..h {
                    for x in 0..w {
                        let mut m = f32::NEG_INFINITY;
                        for ky in 0..*k {
                            for kx in 0..*k {
                                m = m.max(t.v[(c * t.h + y * paso + ky) * t.w + x * paso + kx]);
                            }
                        }
                        v.push(m);
                    }
                }
            }
            T { c: t.c, h, w, v }
        }
        CapaP::Aplanar => T {
            c: t.c * t.h * t.w,
            h: 1,
            w: 1,
            v: t.v,
        },
        CapaP::Lineal {
            act,
            n_sal,
            pesos,
            sesgo,
        } => {
            let v = (0..*n_sal)
                .map(|o| {
                    let mut a = sesgo[o];
                    for (e, x) in t.v.iter().enumerate() {
                        a += pesos[e * n_sal + o] * x;
                    }
                    activar(*act, a)
                })
                .collect();
            T { c: *n_sal, h: 1, w: 1, v }
        }
    }
}

fn evaluadas(m: &ModeloP) -> &[CapaP] {
    &m.capas[..=m.capa_salida]
}

fn paso_total(m: &ModeloP) -> usize {
    evaluadas(m)
        .iter()
        .map(|c| match c {
            CapaP::Conv { paso, .. } | CapaP::MaxPool { paso, .. } => *paso,
            _ => 1,
        })
        .product()
}

/// Clasifica cada ventana por separado: `[2][filas][columnas]`.
fn por_ventanas(m: &ModeloP, imagen: &[f32], ancho: usize, filas: usize, columnas: usize) -> Vec<f32> {
    let s = paso_total(m);
    let mut mapa = vec![0f32; 2 * filas * columnas];
    for i in 0..filas {
        for j in 0..columnas {
            let v: Vec<f32> = (0..m.alto)
                .flat_map(|y| imagen[(i * s + y) * ancho + j * s..][..m.ancho].to_vec())
                .collect();
            let mut t = T { c: 1, h: m.alto, w: m.ancho, v };
            for capa in evaluadas(m) {
                t = aplicar(capa, t);
            }
            mapa[i * columnas + j] = t.v[0];
            mapa[filas * columnas + i * columnas + j] = t.v[1];
        }
    }
    mapa
}

/// Definición directa de la red totalmente convolucional: las capas antes del FLATTEN sobre la imagen entera y
/// las densas sobre cada parche del mapa de características.
fn imagen_entera(m: &ModeloP, imagen: &[f32], alto: usize, ancho: usize) -> (usize, usize, Vec<f32>) {
    let corte = evaluadas(m)
        .iter()
        .position(|c| matches!(c, CapaP::Aplanar))
        .unwrap_or(m.capa_salida + 1);
    let mut ventana = T { c: 1, h: m.alto, w: m.ancho, v: vec![0.0; m.alto * m.ancho] };
    let mut t = T { c: 1, h: alto, w: ancho, v: imagen.to_vec() };
    for capa in &evaluadas(m)[..corte] {
        t = aplicar(capa, t);
        ventana = aplicar(capa, ventana);
    }
    if corte > m.capa_salida {
        return (t.h, t.w, t.v);
    }
    let (filas, columnas) = (t.h - ventana.h + 1, t.w - ventana.w + 1);
    let mut mapa = vec![0f32; 2 * filas * columnas];
    for i in 0..filas {
        for j in 0..columnas {
            let mut v = Vec::new();
            for c in 0..t.c {
                for y in 0..ventana.h {
                    v.extend_from_slice(&t.v[(c * t.h + i + y) * t.w + j..][..ventana.w]);
                }
            }
            let mut p = T { c: t.c, h: ventana.h, w: ventana.w, v };
            for capa in &evaluadas(m)[corte..] {
                p = aplicar(capa, p);
            }
            mapa[i * columnas + j] = p.v[0];
            mapa[filas * columnas + i * columnas + j] = p.v[1];
        }
    }
    (filas, columnas, mapa)
}

/// Mapa de la biblioteca calculado en bandas de las filas indicadas en `cortes`.
fn de_la_biblioteca(red: &Red, imagen: &[f32], alto: usize, ancho: usize, banda: usize) -> (usize, usize, Vec<f32>) {
    let dims = red.dimensiones(alto, ancho).expect("imagen mayor que la ventana");
    let ultima = dims[dims.len() - 1];
    assert_eq!(ultima.canales, 2);
    let mut mapa = vec![0f32; 2 * ultima.alto * ultima.ancho];
    let mut trabajo = Trabajo::default();
    for desde in (0..ultima.alto).step_by(banda) {
        let hasta = ultima.alto.min(desde + banda);
        let parte = red
            .evaluar_banda(
                &dims,
                desde..hasta,
                |primera, destino| {
                    let n = destino.len();
                    destino.copy_from_slice(&imagen[primera * ancho..][..n]);
                },
                &mut trabajo,
            )
            .expect("memoria");
        let n = (hasta - desde) * ultima.ancho;
        assert_eq!(parte.len(), 2 * n);
        for logit in 0..2 {
            mapa[(logit * ultima.alto + desde) * ultima.ancho..][..n].copy_from_slice(&parte[logit * n..][..n]);
        }
    }
    (ultima.alto, ultima.ancho, mapa)
}

fn iguales(a: &[f32], b: &[f32], contexto: &str) {
    assert_eq!(a.len(), b.len(), "{contexto}");
    for (i, (x, y)) in a.iter().zip(b).enumerate() {
        assert!(
            (x - y).abs() <= 2e-5 * x.abs().max(1.0),
            "{contexto}: elemento {i}: {x} frente a {y}"
        );
    }
}

fn sin_relleno() -> Vec<(&'static str, ModeloP)> {
    let mut z = Azar(21);
    let mut v = vec![("base de ALGORITMO.md §9", arquitectura_base(4))];

    let capas = vec![
        conv_azar(&mut z, RELU, 1, 5, 3, 2, 0),
        conv_azar(&mut z, TANH, 5, 7, 3, 1, 0),
        CapaP::MaxPool { k: 3, paso: 2 },
        CapaP::Aplanar,
        lineal_azar(&mut z, TANH, 28, 9),
        lineal_azar(&mut z, SIGMOIDE, 9, 6),
        lineal_azar(&mut z, LINEAL, 6, 2),
    ];
    v.push(("pasos 2, tres densas", ModeloP::detector(16, 16, capas)));

    let capas = vec![
        conv_azar(&mut z, RELU, 1, 6, 3, 1, 0),
        CapaP::MaxPool { k: 2, paso: 2 },
        CapaP::Aplanar,
        lineal_azar(&mut z, LINEAL, 90, 2),
    ];
    v.push(("ventana rectangular 8×12", ModeloP::detector(8, 12, capas)));

    let capas = vec![
        conv_azar(&mut z, RELU, 1, 4, 3, 1, 0),
        CapaP::MaxPool { k: 2, paso: 2 },
        conv_azar(&mut z, LINEAL, 4, 2, 4, 1, 0),
    ];
    v.push(("sin FLATTEN", ModeloP::detector(10, 10, capas)));

    // Las capas posteriores a capaSalida no se evalúan.
    let capas = vec![
        conv_azar(&mut z, RELU, 1, 3, 3, 1, 0),
        CapaP::MaxPool { k: 2, paso: 2 },
        conv_azar(&mut z, RELU, 3, 11, 3, 1, 0),
        CapaP::MaxPool { k: 3, paso: 1 },
        CapaP::Aplanar,
        lineal_azar(&mut z, LINEAL, 44, 2),
        lineal_azar(&mut z, RELU, 2, 5),
    ];
    let mut m = ModeloP::detector(15, 15, capas);
    m.capa_salida = 5;
    v.push(("agrupamientos que descartan filas y capaSalida intermedia", m));
    v
}

fn imagen_azar(z: &mut Azar, n: usize) -> Vec<f32> {
    (0..n).map(|_| z.menor_que(256) as f32 / 255.0).collect()
}

fn red_de(m: &ModeloP) -> Red {
    Red::desde_modelo(&cubw::leer(&m.escribir()).expect("modelo")).expect("red")
}

#[test]
fn equivale_a_clasificar_cada_ventana() {
    let mut z = Azar(31);
    for (nombre, m) in sin_relleno() {
        let red = red_de(&m);
        let s = paso_total(&m);
        assert_eq!(red.paso_total, s as u64, "{nombre}");
        // Mapas de 1×1, más angostos y más anchos que el bloque de 8, y tamaños que no son múltiplos del paso.
        for (extra_h, extra_w) in [(0, 0), (s, 5 * s), (3 * s + 1, 7 * s + 3), (9 * s, 12 * s + 1)] {
            let (alto, ancho) = (m.alto + extra_h, m.ancho + extra_w);
            let imagen = imagen_azar(&mut z, alto * ancho);
            let (filas, columnas, mapa) = de_la_biblioteca(&red, &imagen, alto, ancho, usize::MAX);
            // Donde el agrupamiento descarta filas puede haber una celda más que ventanas enteras caben.
            let enteras_f = extra_h / s + 1;
            let enteras_c = extra_w / s + 1;
            assert!(filas >= enteras_f && columnas >= enteras_c, "{nombre}");
            let ventanas = por_ventanas(&m, &imagen, ancho, enteras_f, enteras_c);
            let recorte: Vec<f32> = (0..2)
                .flat_map(|l| {
                    (0..enteras_f)
                        .flat_map(|i| mapa[(l * filas + i) * columnas..][..enteras_c].to_vec())
                        .collect::<Vec<_>>()
                })
                .collect();
            iguales(&ventanas, &recorte, &format!("{nombre} {alto}×{ancho}"));
            let (f2, c2, entera) = imagen_entera(&m, &imagen, alto, ancho);
            assert_eq!((f2, c2), (filas, columnas), "{nombre}");
            iguales(&entera, &mapa, nombre);
        }
    }
}

#[test]
fn con_relleno_coincide_con_la_definicion_directa() {
    let mut z = Azar(41);
    let capas = vec![
        conv_azar(&mut z, RELU, 1, 5, 3, 1, 1),
        conv_azar(&mut z, TANH, 5, 6, 5, 2, 2),
        CapaP::MaxPool { k: 2, paso: 2 },
        conv_azar(&mut z, RELU, 6, 4, 3, 1, 2),
        CapaP::Aplanar,
        lineal_azar(&mut z, LINEAL, 144, 2),
    ];
    let m = ModeloP::detector(16, 16, capas);
    let red = red_de(&m);
    for (alto, ancho) in [(16, 16), (17, 30), (45, 67), (80, 33)] {
        let imagen = imagen_azar(&mut z, alto * ancho);
        let (filas, columnas, entera) = imagen_entera(&m, &imagen, alto, ancho);
        for banda in [1, 2, 3, 7, usize::MAX] {
            let (f, c, mapa) = de_la_biblioteca(&red, &imagen, alto, ancho, banda);
            assert_eq!((f, c), (filas, columnas));
            iguales(&entera, &mapa, &format!("relleno {alto}×{ancho}, banda {banda}"));
        }
    }
}

#[test]
fn la_particion_en_bandas_no_cambia_ni_un_bit() {
    let mut z = Azar(51);
    for (nombre, m) in sin_relleno() {
        let red = red_de(&m);
        let (alto, ancho) = (m.alto + 61, m.ancho + 47);
        let imagen = imagen_azar(&mut z, alto * ancho);
        let (_, _, entera) = de_la_biblioteca(&red, &imagen, alto, ancho, usize::MAX);
        let bits: Vec<u32> = entera.iter().map(|x| x.to_bits()).collect();
        for banda in [1, 2, 5, 16] {
            let (_, _, mapa) = de_la_biblioteca(&red, &imagen, alto, ancho, banda);
            let otros: Vec<u32> = mapa.iter().map(|x| x.to_bits()).collect();
            assert_eq!(bits, otros, "{nombre}, banda {banda}");
        }
    }
}

#[test]
fn el_numero_de_hilos_no_cambia_el_resultado() {
    let mut d = Detector::desde_cubw(&arquitectura_base(1).escribir()).expect("modelo");
    let gris = Azar(2).bytes(320 * 240);
    d.fijar_hilos(1);
    let uno = d.detectar(&gris, 320, 240, 0.45, 200).expect("detectar");
    assert!(uno.len() > 5, "la prueba necesita cajas: {}", uno.len());
    for hilos in [2, 3, 5, 8, 16, 64] {
        d.fijar_hilos(hilos);
        for _ in 0..3 {
            assert_eq!(d.detectar(&gris, 320, 240, 0.45, 200).expect("detectar"), uno, "{hilos} hilos");
        }
    }
}
