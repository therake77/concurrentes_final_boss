//! JNI para `mainserver.detector.DetectorNativo` (`interfaces.md` §6.2, D-6), declarado a mano.
//!
//! Los tipos y la tabla de funciones de `JNIEnv` salen de `jni.h`: `JNIEnv*` apunta a un puntero a la tabla
//! `JNINativeInterface_`, que es una lista de punteros a función. Los índices están en la especificación de JNI y
//! se comprobaron contra el `jni.h` del JDK 17 y del 27; no cambian entre versiones.
//!
//! Los arreglos se copian (`Get/Set…ArrayRegion`): no se retiene memoria del recolector. Las longitudes se
//! comprueban antes de copiar, así que esas llamadas no pueden dejar una excepción pendiente.

#![allow(unsafe_code, non_snake_case, non_camel_case_types, clippy::upper_case_acronyms)]

use std::ffi::c_void;
use std::panic::{catch_unwind, AssertUnwindSafe};

use crate::detector::{self, ErrorDeteccion};
use crate::ffi::{self, Caja, ERROR_ARGUMENTOS, ERROR_HANDLE, ERROR_INTERNO};
use crate::imagen::{self, BYTES_RECORTE};

pub type jint = i32;
pub type jlong = i64;
pub type jfloat = f32;
pub type jbyte = i8;
pub type jsize = jint;
pub type jobject = *mut c_void;
pub type jclass = jobject;
pub type jarray = jobject;
pub type jbyteArray = jarray;
pub type jintArray = jarray;
pub type jfloatArray = jarray;
/// `JNIEnv*`: puntero a puntero a la tabla de funciones.
pub type PunteroEnv = *mut *const *const c_void;

const GET_ARRAY_LENGTH: usize = 171;
const GET_BYTE_ARRAY_REGION: usize = 200;
const SET_BYTE_ARRAY_REGION: usize = 208;
const SET_INT_ARRAY_REGION: usize = 211;
const SET_FLOAT_ARRAY_REGION: usize = 213;

type GetArrayLength = unsafe extern "system" fn(PunteroEnv, jarray) -> jsize;
type GetByteArrayRegion =
    unsafe extern "system" fn(PunteroEnv, jbyteArray, jsize, jsize, *mut jbyte);
type SetByteArrayRegion =
    unsafe extern "system" fn(PunteroEnv, jbyteArray, jsize, jsize, *const jbyte);
type SetIntArrayRegion = unsafe extern "system" fn(PunteroEnv, jintArray, jsize, jsize, *const jint);
type SetFloatArrayRegion =
    unsafe extern "system" fn(PunteroEnv, jfloatArray, jsize, jsize, *const jfloat);

/// El `JNIEnv` de la llamada en curso. Sus métodos exigen arreglos no nulos del tipo indicado y rangos dentro
/// del arreglo.
#[derive(Clone, Copy)]
struct Env(PunteroEnv);

impl Env {
    /// # Safety
    /// `F` es el tipo de la función que está en la posición `indice` de la tabla.
    unsafe fn funcion<F: Copy>(self, indice: usize) -> F {
        debug_assert_eq!(size_of::<F>(), size_of::<*const c_void>());
        // SAFETY: `self.0` es el JNIEnv que entregó la máquina virtual.
        unsafe {
            let puntero: *const c_void = *(*self.0).add(indice);
            std::mem::transmute_copy::<*const c_void, F>(&puntero)
        }
    }

    unsafe fn largo(self, a: jarray) -> jsize {
        // SAFETY: índice y firma de GetArrayLength.
        unsafe { self.funcion::<GetArrayLength>(GET_ARRAY_LENGTH)(self.0, a) }
    }

    /// Copia los primeros `n` bytes del arreglo. `None` si no hay memoria.
    unsafe fn copiar_bytes(self, a: jbyteArray, n: jsize) -> Option<Vec<u8>> {
        let largo = usize::try_from(n).ok()?;
        let mut v = Vec::new();
        v.try_reserve_exact(largo).ok()?;
        v.resize(largo, 0u8);
        // SAFETY: índice y firma de GetByteArrayRegion; `v` tiene `n` bytes.
        unsafe {
            self.funcion::<GetByteArrayRegion>(GET_BYTE_ARRAY_REGION)(
                self.0,
                a,
                0,
                n,
                v.as_mut_ptr().cast(),
            );
        }
        Some(v)
    }

    unsafe fn escribir_bytes(self, a: jbyteArray, desde: jsize, v: &[u8]) {
        // SAFETY: índice y firma de SetByteArrayRegion.
        unsafe {
            self.funcion::<SetByteArrayRegion>(SET_BYTE_ARRAY_REGION)(
                self.0,
                a,
                desde,
                v.len() as jsize,
                v.as_ptr().cast(),
            );
        }
    }

    unsafe fn escribir_enteros(self, a: jintArray, desde: jsize, v: &[jint]) {
        // SAFETY: índice y firma de SetIntArrayRegion.
        unsafe {
            self.funcion::<SetIntArrayRegion>(SET_INT_ARRAY_REGION)(
                self.0,
                a,
                desde,
                v.len() as jsize,
                v.as_ptr(),
            );
        }
    }

    unsafe fn escribir_reales(self, a: jfloatArray, desde: jsize, v: &[jfloat]) {
        // SAFETY: índice y firma de SetFloatArrayRegion.
        unsafe {
            self.funcion::<SetFloatArrayRegion>(SET_FLOAT_ARRAY_REGION)(
                self.0,
                a,
                desde,
                v.len() as jsize,
                v.as_ptr(),
            );
        }
    }
}

fn a_puntero(h: jlong) -> *mut c_void {
    h as usize as *mut c_void
}

/// `static native long crear(byte[] pesos);`
///
/// # Safety
/// La llama la máquina virtual de Java.
#[no_mangle]
pub unsafe extern "system" fn Java_mainserver_detector_DetectorNativo_crear(
    env: PunteroEnv,
    _clase: jclass,
    pesos: jbyteArray,
) -> jlong {
    catch_unwind(AssertUnwindSafe(|| {
        if env.is_null() || pesos.is_null() {
            return 0;
        }
        let env = Env(env);
        // SAFETY: `pesos` es un byte[] no nulo y se copia entero.
        let Some(datos) = (unsafe { env.copiar_bytes(pesos, env.largo(pesos)) }) else {
            return 0;
        };
        ffi::nueva_manija(&datos) as usize as jlong
    }))
    .unwrap_or(0)
}

/// `static native void destruir(long h);`
///
/// # Safety
/// La llama la máquina virtual; `h` es 0 o un handle de `crear` que nadie está usando.
#[no_mangle]
pub unsafe extern "system" fn Java_mainserver_detector_DetectorNativo_destruir(
    _env: PunteroEnv,
    _clase: jclass,
    h: jlong,
) {
    // SAFETY: las condiciones son las de esta función.
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        ffi::liberar_manija(a_puntero(h));
    }));
}

/// `static native int detectar(long h, byte[] gris, int ancho, int alto, float umbral,
///                             int[] cajas, float[] puntuaciones, byte[] recortes);`
///
/// # Safety
/// La llama la máquina virtual; `h` es 0 o un handle de `crear` sin destruir.
#[no_mangle]
pub unsafe extern "system" fn Java_mainserver_detector_DetectorNativo_detectar(
    env: PunteroEnv,
    _clase: jclass,
    h: jlong,
    gris: jbyteArray,
    ancho: jint,
    alto: jint,
    umbral: jfloat,
    cajas: jintArray,
    puntuaciones: jfloatArray,
    recortes: jbyteArray,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: lo garantiza quien llama.
        let Some(det) = (unsafe { ffi::detector_de(a_puntero(h)) }) else {
            return ERROR_HANDLE;
        };
        if env.is_null()
            || gris.is_null()
            || cajas.is_null()
            || puntuaciones.is_null()
            || recortes.is_null()
        {
            return ERROR_ARGUMENTOS;
        }
        let env = Env(env);
        let (Ok(ancho), Ok(alto)) = (usize::try_from(ancho), usize::try_from(alto)) else {
            return ERROR_ARGUMENTOS;
        };
        if detector::validar(ancho, alto, umbral).is_err() {
            return ERROR_ARGUMENTOS;
        }
        // Acotado por `validar`: cabe en jsize.
        let pixeles = (ancho * alto) as jsize;
        // SAFETY: los cuatro son arreglos no nulos.
        let (n_gris, n_cajas, maximo, n_recortes) = unsafe {
            (
                env.largo(gris),
                env.largo(cajas),
                env.largo(puntuaciones),
                env.largo(recortes),
            )
        };
        if n_gris < pixeles
            || i64::from(n_cajas) != 4 * i64::from(maximo)
            || i64::from(n_recortes) != BYTES_RECORTE as i64 * i64::from(maximo)
        {
            return ERROR_ARGUMENTOS;
        }
        // SAFETY: `gris` tiene al menos `pixeles` bytes.
        let Some(imagen_gris) = (unsafe { env.copiar_bytes(gris, pixeles) }) else {
            return ERROR_INTERNO;
        };
        let encontradas = match det.detectar(&imagen_gris, ancho, alto, umbral, maximo as usize) {
            Ok(v) => v,
            Err(ErrorDeteccion::Argumentos) => return ERROR_ARGUMENTOS,
            Err(ErrorDeteccion::Interno) => return ERROR_INTERNO,
        };
        let mut recorte = [0u8; BYTES_RECORTE];
        for (i, c) in encontradas.iter().enumerate() {
            let caja = Caja::from(c);
            let coordenadas = [
                jint::from(caja.x),
                jint::from(caja.y),
                jint::from(caja.ancho),
                jint::from(caja.alto),
            ];
            imagen::recortar(&imagen_gris, ancho, alto, c.x, c.y, c.ancho, c.alto, &mut recorte);
            let i = i as jsize;
            // SAFETY: i < encontradas.len() <= maximo y las longitudes se comprobaron arriba.
            unsafe {
                env.escribir_enteros(cajas, 4 * i, &coordenadas);
                env.escribir_reales(puntuaciones, i, &[caja.puntuacion]);
                env.escribir_bytes(recortes, i * BYTES_RECORTE as jsize, &recorte);
            }
        }
        encontradas.len() as jint
    }))
    .unwrap_or(ERROR_INTERNO)
}
