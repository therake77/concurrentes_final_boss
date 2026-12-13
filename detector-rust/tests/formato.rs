//! Lector CUBW v2: el ejemplo de `interfaces.md` §7.4 y las validaciones de `ALGORITMO.md` §1.

mod comun;

use comun::*;
use detector::cubw::{self, Activacion, Capa, Forma};
use detector::detector::Detector;
use detector::ffi::det_crear;

/// Copiado de `interfaces.md` §7.4: embeddings de entrada 1×2×2, FLATTEN y LINEAR 4→2.
const EJEMPLO: &str = "43 55 42 57 00 00 00 02 00 00 00 02 00 00 00 01 00 00 00 02 00 00 00 02 00 00 00 00 \
00 00 00 01 00 00 00 01 00 00 00 02 00 00 00 02 00 00 00 00 00 00 00 03 00 00 00 04 00 00 00 02 3f 80 00 00 \
00 00 00 00 00 00 00 00 3f 80 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00";

fn hex(s: &str) -> Vec<u8> {
    s.split_whitespace()
        .map(|b| u8::from_str_radix(b, 16).expect("hex"))
        .collect()
}

#[test]
fn ejemplo_de_interfaces_7_4() {
    let datos = hex(EJEMPLO);
    let m = cubw::leer(&datos).expect("el ejemplo del contrato debe leerse");
    assert_eq!((m.tipo_modelo, m.canales, m.alto, m.ancho), (2, 1, 2, 2));
    assert_eq!((m.normalizacion, m.salida_normalizada, m.capa_salida), (0, 1, 1));
    assert!(m.detector.is_none());
    assert_eq!(m.formas, vec![Forma::Plana(4), Forma::Plana(2)]);
    assert!(matches!(m.capas[0], Capa::Aplanar));
    match &m.capas[1] {
        Capa::Lineal {
            activacion,
            n_ent,
            n_sal,
            pesos,
            sesgo,
        } => {
            assert_eq!((*activacion, *n_ent, *n_sal), (Activacion::Lineal, 4, 2));
            // [entrada][salida]: identidad en las dos primeras entradas.
            assert_eq!(pesos, &[1.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0]);
            assert_eq!(sesgo, &[0.0, 0.0]);
        }
        otra => panic!("se esperaba LINEAR y llegó {otra:?}"),
    }

    // El escritor de las pruebas produce exactamente los mismos bytes.
    let mismo = ModeloP {
        tipo: 2,
        canales: 1,
        alto: 2,
        ancho: 2,
        salida_normalizada: 1,
        capa_salida: 1,
        cara_min: 0.0,
        factor: 0.0,
        nms_iou: 0.0,
        capas: vec![
            CapaP::Aplanar,
            CapaP::Lineal {
                act: LINEAL,
                n_sal: 2,
                pesos: vec![1.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0],
                sesgo: vec![0.0, 0.0],
            },
        ],
    };
    assert_eq!(mismo.escribir(), datos);

    // Es un modelo de embeddings: el detector lo rechaza.
    assert!(Detector::desde_cubw(&datos).is_err());
    // SAFETY: puntero y longitud del vector.
    assert!(unsafe { det_crear(datos.as_ptr(), datos.len()) }.is_null());
}

fn acepta(m: &ModeloP) -> bool {
    Detector::desde_cubw(&m.escribir()).is_ok()
}

fn con(cambio: impl FnOnce(&mut ModeloP)) -> bool {
    let mut m = arquitectura_base(3);
    cambio(&mut m);
    acepta(&m)
}

#[test]
fn cabecera_del_detector() {
    assert!(acepta(&arquitectura_base(3)));
    assert!(!con(|m| m.salida_normalizada = 1));
    assert!(!con(|m| m.capa_salida = 7), "capaSalida fuera de rango");
    assert!(!con(|m| m.capa_salida = 5), "la salida de la capa 5 son 64 valores");

    // Rangos, incluidos los bordes. 1,05 se compara en f32.
    for (v, bien) in [(8.0, true), (1920.0, true), (7.999, false), (1920.5, false), (f32::NAN, false), (f32::INFINITY, false)] {
        assert_eq!(con(|m| m.cara_min = v), bien, "caraMínPx {v}");
    }
    for (v, bien) in [(1.05, true), (4.0, true), (1.049, false), (4.001, false), (f32::NAN, false)] {
        assert_eq!(con(|m| m.factor = v), bien, "factorEscala {v}");
    }
    for (v, bien) in [(0.0, true), (1.0, true), (-0.001, false), (1.001, false), (f32::NAN, false)] {
        assert_eq!(con(|m| m.nms_iou = v), bien, "nmsIoU {v}");
    }

    // Campos enteros de la cabecera, a mano: magia, versión, tipo, canales, alto, ancho, normalización.
    let bueno = arquitectura_base(3).escribir();
    for (posicion, valor) in [(0, 0x4355_4258i32), (4, 1), (4, 3), (8, 2), (8, 0), (12, 3), (16, 0), (16, -24), (24, 1)] {
        let mut malo = bueno.clone();
        malo[posicion..posicion + 4].copy_from_slice(&valor.to_be_bytes());
        assert!(Detector::desde_cubw(&malo).is_err(), "byte {posicion} = {valor}");
    }
}

#[test]
fn tamano_de_ventana() {
    let juguete = |lado: usize| {
        let capas = vec![CapaP::Aplanar, lineal_azar(&mut Azar(1), LINEAL, lado * lado, 2)];
        acepta(&ModeloP::detector(lado, lado, capas))
    };
    assert!(juguete(8));
    assert!(juguete(128));
    assert!(!juguete(7));
    assert!(!juguete(129));
}

#[test]
fn salida_totalmente_convolucional_sin_flatten() {
    let mut z = Azar(5);
    let capas = vec![conv_azar(&mut z, LINEAL, 1, 2, 8, 1, 0)];
    assert!(acepta(&ModeloP::detector(8, 8, capas)));
    // Dos canales pero 3×3: no son 2 logits.
    let capas = vec![conv_azar(&mut z, LINEAL, 1, 2, 6, 1, 0)];
    assert!(!acepta(&ModeloP::detector(8, 8, capas)));
}

#[test]
fn pesos_no_finitos_y_bytes_de_mas_o_de_menos() {
    let bueno = modelo_cuadrado().escribir();
    assert!(Detector::desde_cubw(&bueno).is_ok());
    let n = bueno.len();
    for valor in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
        for posicion in [n - 4, n - 8 - 4] {
            let mut malo = bueno.clone();
            malo[posicion..posicion + 4].copy_from_slice(&valor.to_be_bytes());
            assert!(Detector::desde_cubw(&malo).is_err(), "{valor} en {posicion}");
        }
    }
    let mut largo = bueno.clone();
    largo.push(0);
    assert!(Detector::desde_cubw(&largo).is_err(), "sobra un byte");
    for corte in 0..n {
        assert!(Detector::desde_cubw(&bueno[..corte]).is_err(), "cortado en {corte}");
    }
}

#[test]
fn capas_incoherentes() {
    // Modelo mínimo escrito a mano: cabecera de detector 8×8 y las capas que se indiquen.
    let con_capas = |capas: &[&[i32]], n_capas: i32| {
        let mut v = b"CUBW".to_vec();
        for x in [2, 1, 1, 8, 8, 0, 0, 0] {
            v.extend_from_slice(&i32::to_be_bytes(x));
        }
        for x in [40.0f32, 1.25, 0.3] {
            v.extend_from_slice(&x.to_be_bytes());
        }
        v.extend_from_slice(&n_capas.to_be_bytes());
        for capa in capas {
            for x in *capa {
                v.extend_from_slice(&x.to_be_bytes());
            }
        }
        // Relleno de ceros: pesos de sobra para que solo falle lo que se prueba.
        v
    };
    let casos: &[(&str, &[i32])] = &[
        ("tipo desconocido", &[9]),
        ("tipo negativo", &[-1]),
        ("activación desconocida", &[1, 4, 1, 8, 8, 2, 8, 1, 0]),
        ("forma de entrada distinta", &[1, 3, 1, 8, 9, 2, 8, 1, 0]),
        ("paso 0", &[1, 3, 1, 8, 8, 2, 8, 0, 0]),
        ("k 0", &[1, 3, 1, 8, 8, 2, 0, 1, 0]),
        ("k mayor que la entrada", &[1, 3, 1, 8, 8, 2, 9, 1, 0]),
        ("relleno negativo", &[1, 3, 1, 8, 8, 2, 8, 1, -1]),
        ("relleno gigante", &[1, 3, 1, 8, 8, 2, 1, 1, 1_000_000_000]),
        ("salidas gigantes", &[1, 3, 1, 8, 8, i32::MAX, 8, 1, 0]),
        ("pesos que desbordan", &[1, 3, 1, 8, 8, i32::MAX, i32::MAX, 1, i32::MAX - 1]),
        ("LINEAR sobre un tensor espacial", &[0, 3, 64, 2]),
        ("MAXPOOL que no cabe", &[3, 1, 8, 8, 9, 1]),
        ("MAXPOOL con forma distinta", &[3, 2, 8, 8, 2, 2]),
    ];
    for (nombre, capa) in casos {
        let mut v = con_capas(&[capa], 1);
        v.extend(std::iter::repeat(0).take(2 * 64 * 4 + 8));
        assert!(Detector::desde_cubw(&v).is_err(), "{nombre}");
    }
    // FLATTEN dos veces.
    assert!(Detector::desde_cubw(&con_capas(&[&[2], &[2]], 2)).is_err());
    // Número de capas absurdo.
    for n in [0, -1, i32::MAX] {
        assert!(Detector::desde_cubw(&con_capas(&[], n)).is_err(), "capas = {n}");
    }
}

/// Bytes alterados al azar: el lector responde con error o con un modelo utilizable, nunca con un pánico.
#[test]
fn archivos_corruptos_al_azar() {
    let mut z = Azar(11);
    let capas = vec![
        conv_azar(&mut z, RELU, 1, 3, 3, 1, 1),
        CapaP::MaxPool { k: 2, paso: 2 },
        CapaP::Aplanar,
        lineal_azar(&mut z, LINEAL, 48, 2),
    ];
    let mut m = ModeloP::detector(8, 8, capas);
    m.cara_min = 16.0;
    let bueno = m.escribir();
    let cabecera = 60.min(bueno.len());
    let gris = z.bytes(40 * 30);
    let mut aceptados = 0;
    for _ in 0..20_000 {
        let mut malo = bueno.clone();
        for _ in 0..1 + z.menor_que(3) {
            // Casi siempre en cabeceras y descripciones de capa, que es donde duele.
            let i = if z.menor_que(2) == 0 {
                z.menor_que(cabecera as u64) as usize
            } else {
                z.menor_que(malo.len() as u64) as usize
            };
            if z.menor_que(2) == 0 {
                malo[i] = z.menor_que(256) as u8;
            } else {
                malo[i] ^= 1 << z.menor_que(8);
            }
        }
        if let Ok(mut d) = Detector::desde_cubw(&malo) {
            aceptados += 1;
            d.fijar_hilos(1);
            // Puede fallar por falta de recursos, pero no entrar en pánico.
            if aceptados % 20 == 0 {
                let _ = d.detectar(&gris, 40, 30, 0.5, 4);
            }
        }
    }
    assert!(aceptados > 0);
}
