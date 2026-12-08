//! Detector de rostros (D-6, D-7): una CNN cara/no cara propia, evaluada de forma totalmente convolucional a
//! varias escalas, con NMS y recortes de 64×64. `MainServer` la carga por JNI (`libdetector.so` /
//! `detector.dll`).
//!
//! | Módulo | Qué hace |
//! | --- | --- |
//! | [`cubw`] | lee y valida el formato de pesos CUBW v2 |
//! | [`red`] | convierte la red a totalmente convolucional y la evalúa por bandas |
//! | [`imagen`] | reducción bilineal y recorte de 64×64 |
//! | [`nms`] | supresión de no máximos |
//! | [`detector`] | escalas, candidatas e hilos (ahí se documentan) |
//! | [`ffi`] | interfaz C (`interfaces.md` §6.1) |
//! | `jni` | interfaz JNI (`interfaces.md` §6.2) |
//!
//! El algoritmo (redondeos, orden, errores) está fijado en `ALGORITMO.md`. Solo se usa `std`. Fuera de `ffi` y
//! `jni` no hay `unsafe`: el compilador lo impide.

#![deny(unsafe_code)]

pub mod cubw;
pub mod detector;
pub mod ffi;
pub mod imagen;
mod jni;
pub mod nms;
pub mod red;
