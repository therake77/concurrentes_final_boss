//! Interfaz C (`interfaces.md` §6.1, `ALGORITMO.md` §7). Con [`crate::jni`], es el único código con `unsafe`.
//!
//! Ningún pánico cruza la frontera: todo va dentro de `catch_unwind`.
//!
//! **Sobre los handles.** Un handle es un puntero a [`Manija`]. Se rechaza (`-2`) el nulo, el mal alineado y el
//! que no lleva la marca; no hay estado global (`interfaces.md` §6), así que un puntero inventado o ya destruido
//! no se puede reconocer con seguridad: usarlo es responsabilidad de quien llama.

#![allow(unsafe_code)]

use std::ffi::{c_int, c_void};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr;

use crate::detector::{self, Detector, ErrorDeteccion};
use crate::imagen::{self, BYTES_RECORTE};
use crate::nms::Candidata;

pub const ERROR_ARGUMENTOS: c_int = -1;
pub const ERROR_HANDLE: c_int = -2;
pub const ERROR_INTERNO: c_int = -3;

/// `typedef struct { uint16_t x, y, ancho, alto; float puntuacion; } Caja;`
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct Caja {
    pub x: u16,
    pub y: u16,
    pub ancho: u16,
    pub alto: u16,
    pub puntuacion: f32,
}

impl From<&Candidata> for Caja {
    fn from(c: &Candidata) -> Caja {
        // Las candidatas están recortadas a un frame de a lo sumo 1920 de lado.
        Caja {
            x: c.x as u16,
            y: c.y as u16,
            ancho: c.ancho as u16,
            alto: c.alto as u16,
            puntuacion: c.puntuacion,
        }
    }
}

const MARCA: u64 = u64::from_be_bytes(*b"DETECTOR");

#[repr(C)]
struct Manija {
    marca: u64,
    detector: Detector,
}

/// Crea un handle, o nulo si los pesos no sirven.
pub(crate) fn nueva_manija(pesos: &[u8]) -> *mut c_void {
    match Detector::desde_cubw(pesos) {
        Ok(detector) => Box::into_raw(Box::new(Manija {
            marca: MARCA,
            detector,
        }))
        .cast(),
        Err(_) => ptr::null_mut(),
    }
}

/// El detector de un handle, si parece válido.
///
/// # Safety
/// `h` es nulo, o apunta a memoria legible (en la práctica, un handle de [`det_crear`] sin destruir).
pub(crate) unsafe fn detector_de<'a>(h: *mut c_void) -> Option<&'a Detector> {
    let m = h.cast::<Manija>();
    if m.is_null() || !m.is_aligned() {
        return None;
    }
    // SAFETY: lo garantiza quien llama; la marca se lee antes de tocar el resto.
    unsafe {
        if ptr::addr_of!((*m).marca).read() != MARCA {
            return None;
        }
        Some(&(*m).detector)
    }
}

/// # Safety
/// `h` es nulo o un handle de [`det_crear`] que nadie está usando; no se vuelve a usar después.
pub(crate) unsafe fn liberar_manija(h: *mut c_void) {
    // SAFETY: las condiciones son las de esta función.
    unsafe {
        if detector_de(h).is_some() {
            let m = h.cast::<Manija>();
            ptr::addr_of_mut!((*m).marca).write_volatile(0);
            drop(Box::from_raw(m));
        }
    }
}

/// `void* det_crear(const uint8_t* pesos, size_t n_pesos);`
///
/// # Safety
/// `pesos` es nulo o apunta a `n_pesos` bytes legibles.
#[no_mangle]
pub unsafe extern "C" fn det_crear(pesos: *const u8, n_pesos: usize) -> *mut c_void {
    catch_unwind(AssertUnwindSafe(|| {
        if pesos.is_null() || n_pesos > isize::MAX as usize {
            return ptr::null_mut();
        }
        // SAFETY: lo garantiza quien llama.
        let datos = unsafe { std::slice::from_raw_parts(pesos, n_pesos) };
        nueva_manija(datos)
    }))
    .unwrap_or(ptr::null_mut())
}

/// `void det_destruir(void* h);`
///
/// # Safety
/// `h` es nulo o un handle de [`det_crear`] que nadie está usando; no se vuelve a usar después.
#[no_mangle]
pub unsafe extern "C" fn det_destruir(h: *mut c_void) {
    // SAFETY: las condiciones son las de esta función.
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe { liberar_manija(h) }));
}

/// `int det_detectar(...)`: número de cajas escritas, o un error negativo.
///
/// # Safety
/// `h` como en [`detector_de`]; `gris` apunta a `ancho × alto` bytes; `cajas` tiene sitio para `max_cajas`
/// elementos y `recortes` para `max_cajas × 4096` bytes, sin solaparse entre sí ni con `gris`.
#[no_mangle]
pub unsafe extern "C" fn det_detectar(
    h: *mut c_void,
    gris: *const u8,
    ancho: u32,
    alto: u32,
    umbral: f32,
    cajas: *mut Caja,
    max_cajas: u32,
    recortes: *mut u8,
) -> c_int {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: lo garantiza quien llama.
        let Some(det) = (unsafe { detector_de(h) }) else {
            return ERROR_HANDLE;
        };
        if gris.is_null() || (max_cajas > 0 && (cajas.is_null() || recortes.is_null())) {
            return ERROR_ARGUMENTOS;
        }
        let (ancho, alto) = (ancho as usize, alto as usize);
        // Antes de crear la porción: así `ancho × alto` está acotado.
        if detector::validar(ancho, alto, umbral).is_err() {
            return ERROR_ARGUMENTOS;
        }
        // SAFETY: lo garantiza quien llama.
        let gris = unsafe { std::slice::from_raw_parts(gris, ancho * alto) };
        let encontradas = match det.detectar(gris, ancho, alto, umbral, max_cajas as usize) {
            Ok(v) => v,
            Err(ErrorDeteccion::Argumentos) => return ERROR_ARGUMENTOS,
            Err(ErrorDeteccion::Interno) => return ERROR_INTERNO,
        };
        for (i, c) in encontradas.iter().enumerate() {
            // SAFETY: i < encontradas.len() <= max_cajas, dentro de los búferes de quien llama.
            unsafe {
                cajas.add(i).write_unaligned(Caja::from(c));
                let recorte =
                    std::slice::from_raw_parts_mut(recortes.add(i * BYTES_RECORTE), BYTES_RECORTE);
                imagen::recortar(gris, ancho, alto, c.x, c.y, c.ancho, c.alto, recorte);
            }
        }
        c_int::try_from(encontradas.len()).unwrap_or(ERROR_INTERNO)
    }))
    .unwrap_or(ERROR_INTERNO)
}
