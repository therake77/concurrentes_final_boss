//! Interfaz C (`interfaces.md` §6.1, `ALGORITMO.md` §7): resultados calculables a mano y códigos de error.

mod comun;

use std::ffi::c_void;
use std::ptr::{null, null_mut};

use comun::*;
use detector::ffi::{det_crear, det_destruir, det_detectar, Caja};

const R: usize = 4096;

struct Handle(*mut c_void);

impl Handle {
    fn nuevo(modelo: &ModeloP) -> Handle {
        let datos = modelo.escribir();
        // SAFETY: puntero y longitud del vector.
        let h = unsafe { det_crear(datos.as_ptr(), datos.len()) };
        assert!(!h.is_null());
        Handle(h)
    }

    fn detectar(&self, gris: &[u8], w: u32, h: u32, umbral: f32, max: u32) -> (i32, Vec<Caja>, Vec<u8>) {
        let mut cajas = vec![Caja::default(); max as usize];
        let mut recortes = vec![7u8; max as usize * R];
        // SAFETY: los búferes miden lo declarado.
        let n = unsafe {
            det_detectar(
                self.0,
                gris.as_ptr(),
                w,
                h,
                umbral,
                cajas.as_mut_ptr(),
                max,
                recortes.as_mut_ptr(),
            )
        };
        (n, cajas, recortes)
    }
}

impl Drop for Handle {
    fn drop(&mut self) {
        // SAFETY: handle propio, sin otros usos.
        unsafe { det_destruir(self.0) }
    }
}

fn caja(x: u16, y: u16, puntuacion: f32) -> Caja {
    Caja {
        x,
        y,
        ancho: 8,
        alto: 8,
        puntuacion,
    }
}

/// `p` de una ventana completamente blanca en el modelo de juguete.
fn p_llena() -> f32 {
    (1.0 / (1.0 + (-10.0f64).exp())) as f32
}

#[test]
fn diseno_de_caja() {
    assert_eq!(std::mem::size_of::<Caja>(), 12);
    assert_eq!(std::mem::align_of::<Caja>(), 4);
}

#[test]
fn una_cara_y_su_recorte() {
    let d = Handle::nuevo(&modelo_cuadrado());
    let gris = frame_con_cuadrados(32, 32, &[(8, 8)]);
    let (n, cajas, recortes) = d.detectar(&gris, 32, 32, 0.9, 4);
    assert_eq!(n, 1);
    assert_eq!(cajas[0], caja(8, 8, p_llena()));
    // L = 10, esquina (7, 7): un marco negro alrededor del cuadrado blanco.
    assert_eq!(recortes[0], 0);
    assert_eq!(recortes[32 * 64 + 32], 255);
    // sx = 6,5 · 10/64 − 0,5 = 0,515625 → 131,48 → 131.
    assert_eq!(recortes[32 * 64 + 6], 131);
    // Lo que sobra de los búferes no se toca.
    assert_eq!(cajas[1], Caja::default());
    assert!(recortes[R..].iter().all(|&b| b == 7));
}

#[test]
fn recorte_en_la_esquina_replica_el_borde() {
    let d = Handle::nuevo(&modelo_cuadrado());
    let (n, cajas, recortes) = d.detectar(&frame_con_cuadrados(32, 32, &[(0, 0)]), 32, 32, 0.9, 4);
    assert_eq!((n, cajas[0]), (1, caja(0, 0, p_llena())));
    // Arriba y a la izquierda se replica el blanco; abajo y a la derecha hay negro.
    assert_eq!(recortes[0], 255);
    assert_eq!(recortes[R - 1], 0);
}

#[test]
fn empates_en_orden_de_generacion_y_limite_de_cajas() {
    let d = Handle::nuevo(&modelo_cuadrado());
    let gris = frame_con_cuadrados(32, 32, &[(20, 4), (4, 20)]);
    let (n, cajas, recortes) = d.detectar(&gris, 32, 32, 0.9, 4);
    assert_eq!(n, 2);
    // Misma puntuación: primero la fila de arriba, aunque esté más a la derecha.
    assert_eq!(&cajas[..2], &[caja(20, 4, p_llena()), caja(4, 20, p_llena())]);
    assert_eq!(recortes[..R], recortes[R..2 * R]);

    let (n, cajas, _) = d.detectar(&gris, 32, 32, 0.9, 1);
    assert_eq!((n, cajas[0]), (1, caja(20, 4, p_llena())));
}

#[test]
fn el_umbral_es_inclusivo() {
    let d = Handle::nuevo(&modelo_cuadrado());
    let gris = frame_con_cuadrados(32, 32, &[(8, 8)]);
    let p = p_llena();
    assert_eq!(d.detectar(&gris, 32, 32, p, 4).0, 1);
    assert_eq!(d.detectar(&gris, 32, 32, f32::from_bits(p.to_bits() + 1), 4).0, 0);
    assert_eq!(d.detectar(&gris, 32, 32, f32::INFINITY, 4).0, 0);
    assert_eq!(d.detectar(&gris, 32, 32, f32::NEG_INFINITY, 4).0, 4);
}

#[test]
fn codigos_de_error() {
    let d = Handle::nuevo(&modelo_cuadrado());
    let gris = vec![0u8; 1920 * 1921];
    let mut cajas = [Caja::default(); 2];
    let mut recortes = vec![0u8; 2 * R];
    let (pc, pr, g) = (cajas.as_mut_ptr(), recortes.as_mut_ptr(), gris.as_ptr());
    // SAFETY: en cada llamada los punteros no nulos tienen el tamaño necesario.
    unsafe {
        let llamar = |h, g, w, a, u, c, m, r| det_detectar(h, g, w, a, u, c, m, r);
        // Handle.
        assert_eq!(llamar(null_mut(), g, 32, 32, 0.5, pc, 2, pr), -2);
        let mut ceros = [0u64; 64];
        assert_eq!(llamar(ceros.as_mut_ptr().cast(), g, 32, 32, 0.5, pc, 2, pr), -2);
        assert_eq!(
            llamar(ceros.as_mut_ptr().cast::<u8>().add(1).cast(), g, 32, 32, 0.5, pc, 2, pr),
            -2
        );
        det_destruir(ceros.as_mut_ptr().cast()); // no es un handle: no se libera
        det_destruir(null_mut());
        // Punteros.
        assert_eq!(llamar(d.0, null(), 32, 32, 0.5, pc, 2, pr), -1);
        assert_eq!(llamar(d.0, g, 32, 32, 0.5, null_mut(), 2, pr), -1);
        assert_eq!(llamar(d.0, g, 32, 32, 0.5, pc, 2, null_mut()), -1);
        assert_eq!(llamar(d.0, g, 32, 32, 0.5, null_mut(), 0, null_mut()), 0);
        assert_eq!(llamar(d.0, null(), 32, 32, 0.5, null_mut(), 0, null_mut()), -1);
        // Tamaño y umbral.
        for (w, a) in [(0, 32), (32, 0), (1921, 1), (1, 1921), (1081, 1081), (1920, 1081), (u32::MAX, u32::MAX)] {
            assert_eq!(llamar(d.0, g, w, a, 0.5, pc, 2, pr), -1, "{w}×{a}");
        }
        assert_eq!(llamar(d.0, g, 32, 32, f32::NAN, pc, 2, pr), -1);
        // Los extremos permitidos y un frame más chico que la cara mínima.
        assert_eq!(llamar(d.0, g, 1920, 1080, 0.5, pc, 2, pr), 0);
        assert_eq!(llamar(d.0, g, 1080, 1920, 0.5, pc, 2, pr), 0);
        assert_eq!(llamar(d.0, g, 1, 1, 0.5, pc, 2, pr), 0);
        assert_eq!(llamar(d.0, g, 7, 100, 0.5, pc, 2, pr), 0);
    }
}

#[test]
fn pesos_invalidos() {
    let basura = Azar(1).bytes(1000);
    // SAFETY: punteros y longitudes de vectores vivos.
    unsafe {
        assert!(det_crear(null(), 10).is_null());
        assert!(det_crear(basura.as_ptr(), 0).is_null());
        assert!(det_crear(basura.as_ptr(), basura.len()).is_null());
        assert!(det_crear(b"CUBW".as_ptr(), 4).is_null());
    }
}

/// Un modelo que no cabe en memoria al evaluarlo devuelve -3: ni pánico ni aborto del proceso.
#[test]
fn modelo_desmesurado_es_error_interno() {
    let canales = 1_000_000;
    let capas = vec![
        CapaP::Conv {
            act: RELU,
            salidas: canales,
            k: 1,
            paso: 1,
            relleno: 0,
            pesos: vec![0.0; canales],
            sesgo: vec![0.0; canales],
        },
        CapaP::MaxPool { k: 8, paso: 8 },
        CapaP::Conv {
            act: LINEAL,
            salidas: 2,
            k: 1,
            paso: 1,
            relleno: 0,
            pesos: vec![0.0; 2 * canales],
            sesgo: vec![0.0; 2],
        },
    ];
    let mut m = ModeloP::detector(8, 8, capas);
    m.cara_min = 8.0;
    let d = Handle::nuevo(&m);
    assert_eq!(d.detectar(&vec![0; 640 * 480], 640, 480, 0.5, 4).0, -3);
}

#[test]
fn un_handle_por_hilo() {
    let gris = frame_con_cuadrados(320, 240, &[(40, 40), (200, 100), (312, 232)]);
    let esperado = Handle::nuevo(&modelo_cuadrado()).detectar(&gris, 320, 240, 0.9, 8);
    assert_eq!(esperado.0, 3);
    std::thread::scope(|s| {
        for _ in 0..8 {
            s.spawn(|| {
                let d = Handle::nuevo(&modelo_cuadrado());
                for _ in 0..20 {
                    assert_eq!(d.detectar(&gris, 320, 240, 0.9, 8), esperado);
                }
            });
        }
    });
}
