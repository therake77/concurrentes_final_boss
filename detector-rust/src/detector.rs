//! El detector: escalas, mapa de puntuaciones, candidatas y NMS (`ALGORITMO.md` §2, §4, §5 y §7).
//!
//! **Hilos.** Cada llamada a [`Detector::detectar`] reparte las bandas de todas las escalas entre el hilo que
//! llama y hasta `hilos − 1` hilos auxiliares llamados `detector`, creados con `std::thread::scope`: nacen y
//! terminan dentro de la llamada, no queda ninguno vivo entre llamadas. `hilos` es, por defecto, el menor entre
//! [`HILOS_POR_DEFECTO`] y los núcleos disponibles, y se cambia con la variable de entorno `DETECTOR_HILOS`
//! (leída al crear el detector).
//!
//! **Candados: ninguno.** Los hilos comparten solo datos de lectura (el modelo, el frame, la lista de bandas) y
//! un contador atómico que reparte las bandas; cada uno tiene sus búferes y devuelve sus candidatas. Estas se
//! ordenan por banda antes del NMS, así que el resultado es el mismo con cualquier número de hilos.
//!
//! Según `interfaces.md` §6, dos hilos no usan el mismo handle a la vez; cada hilo de cámara crea el suyo.

use std::sync::atomic::{AtomicUsize, Ordering};
use std::thread;

use crate::cubw::{self, ErrorModelo};
use crate::imagen::{self, Muestra};
use crate::nms::{self, Candidata};
use crate::red::{Dimension, Red, Trabajo};

/// Frame más grande admitido (`interfaces.md` §6.3).
pub const MAX_LADO_MAYOR: usize = 1920;
pub const MAX_LADO_MENOR: usize = 1080;
/// Hilos por detección si no se pide otra cosa: hay varias cámaras y otros procesos en la misma PC.
pub const HILOS_POR_DEFECTO: usize = 4;
const MAX_HILOS: usize = 64;
/// Filas de la imagen reducida que avanza cada banda.
const FILAS_POR_BANDA: u64 = 64;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ErrorDeteccion {
    /// Frame vacío, demasiado grande o incompleto, o umbral NaN.
    Argumentos,
    /// Sin memoria o falló un hilo auxiliar.
    Interno,
}

#[derive(Debug)]
pub struct Detector {
    red: Red,
    cara_min_px: f64,
    factor_escala: f64,
    nms_iou: f64,
    hilos: usize,
}

/// Una escala preparada.
struct Escala {
    rh: usize,
    columnas: Vec<Muestra>,
    dims: Vec<Dimension>,
}

/// Filas `[desde, hasta)` del mapa de una escala.
struct Banda {
    escala: usize,
    desde: usize,
    hasta: usize,
}

impl Detector {
    /// Carga un modelo CUBW v2 de detector (`ALGORITMO.md` §1).
    pub fn desde_cubw(datos: &[u8]) -> Result<Detector, ErrorModelo> {
        let m = cubw::leer(datos)?;
        let exigir = |cumple: bool, que: &str| {
            if cumple {
                Ok(())
            } else {
                Err(ErrorModelo(que.to_string()))
            }
        };
        exigir(m.tipo_modelo == 1, "tipoModelo no es 1 (detector)")?;
        exigir(m.canales == 1, "canales no es 1")?;
        exigir(
            (8..=128).contains(&m.alto) && (8..=128).contains(&m.ancho),
            "la ventana debe medir entre 8 y 128 por lado",
        )?;
        exigir(m.normalizacion == 0, "normalización no es 0")?;
        exigir(m.salida_normalizada == 0, "salidaNormalizada no es 0")?;
        let p = m
            .detector
            .ok_or_else(|| ErrorModelo("faltan los parámetros del detector".into()))?;
        // Las comparaciones son en f32 para que el f32 más cercano a 1,05 se acepte. NaN no pasa ninguna.
        exigir(
            (8.0f32..=1920.0).contains(&p.cara_min_px),
            "caraMínPx fuera de [8, 1920]",
        )?;
        exigir(
            (1.05f32..=4.0).contains(&p.factor_escala),
            "factorEscala fuera de [1,05, 4]",
        )?;
        exigir((0.0f32..=1.0).contains(&p.nms_iou), "nmsIoU fuera de [0, 1]")?;
        let red = Red::desde_modelo(&m)?;
        Ok(Detector {
            red,
            cara_min_px: f64::from(p.cara_min_px),
            factor_escala: f64::from(p.factor_escala),
            nms_iou: f64::from(p.nms_iou),
            hilos: hilos_iniciales(),
        })
    }

    /// Cambia el número máximo de hilos por detección (incluido el que llama).
    pub fn fijar_hilos(&mut self, hilos: usize) {
        self.hilos = hilos.clamp(1, MAX_HILOS);
    }

    pub fn hilos(&self) -> usize {
        self.hilos
    }

    pub fn red(&self) -> &Red {
        &self.red
    }

    /// Tamaños `(rw, rh)` a los que se reduce un frame `ancho × alto`.
    pub fn escalas(&self, ancho: usize, alto: usize) -> Vec<(usize, usize)> {
        let (wv, hv) = (self.red.ventana_ancho, self.red.ventana_alto);
        let mut v = Vec::new();
        let mut cara = self.cara_min_px;
        while cara <= ancho.min(alto) as f64 {
            let f = wv as f64 / cara;
            let rw = (ancho as f64 * f + 0.5).floor() as usize;
            let rh = (alto as f64 * f + 0.5).floor() as usize;
            if rw >= wv && rh >= hv {
                v.push((rw, rh));
            }
            cara *= self.factor_escala;
        }
        v
    }

    /// Cajas de un frame en gris `ancho × alto`, por puntuación descendente, a lo sumo `maximo`.
    pub fn detectar(
        &self,
        gris: &[u8],
        ancho: usize,
        alto: usize,
        umbral: f32,
        maximo: usize,
    ) -> Result<Vec<Candidata>, ErrorDeteccion> {
        validar(ancho, alto, umbral)?;
        if gris.len() < ancho * alto {
            return Err(ErrorDeteccion::Argumentos);
        }
        if maximo == 0 {
            return Ok(Vec::new());
        }

        let mut escalas = Vec::new();
        let mut bandas = Vec::new();
        let filas_banda = (FILAS_POR_BANDA / self.red.paso_total).max(1) as usize;
        for (rw, rh) in self.escalas(ancho, alto) {
            let Some(dims) = self.red.dimensiones(rh, rw) else {
                continue;
            };
            let filas_mapa = dims[dims.len() - 1].alto;
            for desde in (0..filas_mapa).step_by(filas_banda) {
                bandas.push(Banda {
                    escala: escalas.len(),
                    desde,
                    hasta: filas_mapa.min(desde + filas_banda),
                });
            }
            escalas.push(Escala {
                rh,
                columnas: (0..rw).map(|x| imagen::muestra(x, ancho, rw)).collect(),
                dims,
            });
        }

        let siguiente = AtomicUsize::new(0);
        let trabajar = || -> Result<Vec<(usize, Vec<Candidata>)>, ErrorDeteccion> {
            let mut trabajo = Trabajo::default();
            let mut hechas = Vec::new();
            loop {
                let i = siguiente.fetch_add(1, Ordering::Relaxed);
                let Some(banda) = bandas.get(i) else {
                    return Ok(hechas);
                };
                let candidatas = self.procesar(
                    gris,
                    ancho,
                    alto,
                    umbral,
                    &escalas[banda.escala],
                    banda,
                    &mut trabajo,
                )?;
                hechas.push((i, candidatas));
            }
        };

        let mut por_banda = thread::scope(|s| {
            let mut auxiliares = Vec::new();
            for _ in 1..self.hilos.min(bandas.len()) {
                // Si el sistema no deja crear otro hilo, se sigue con los que haya.
                match thread::Builder::new()
                    .name("detector".into())
                    .spawn_scoped(s, trabajar)
                {
                    Ok(h) => auxiliares.push(h),
                    Err(_) => break,
                }
            }
            let mut todas = trabajar();
            for h in auxiliares {
                let suyas = h.join().unwrap_or(Err(ErrorDeteccion::Interno));
                todas = todas.and_then(|mut t| {
                    t.extend(suyas?);
                    Ok(t)
                });
            }
            todas
        })?;

        // Orden de generación: escala, fila, columna.
        por_banda.sort_unstable_by_key(|(i, _)| *i);
        let total = por_banda.iter().map(|(_, c)| c.len()).sum();
        let mut candidatas = Vec::new();
        candidatas
            .try_reserve_exact(total)
            .map_err(|_| ErrorDeteccion::Interno)?;
        for (_, c) in por_banda {
            candidatas.extend(c);
        }
        Ok(nms::suprimir(candidatas, self.nms_iou, maximo))
    }

    /// Candidatas de una banda (`ALGORITMO.md` §4).
    #[allow(clippy::too_many_arguments)]
    fn procesar(
        &self,
        gris: &[u8],
        ancho: usize,
        alto: usize,
        umbral: f32,
        escala: &Escala,
        banda: &Banda,
        trabajo: &mut Trabajo,
    ) -> Result<Vec<Candidata>, ErrorDeteccion> {
        let rw = escala.columnas.len();
        let rh = escala.rh;
        let mapa = self
            .red
            .evaluar_banda(
                &escala.dims,
                banda.desde..banda.hasta,
                |desde, destino| {
                    imagen::reducir_filas(gris, ancho, alto, rh, &escala.columnas, desde, destino)
                },
                trabajo,
            )
            .map_err(|_| ErrorDeteccion::Interno)?;

        let columnas = escala.dims[escala.dims.len() - 1].ancho;
        let (sin_cara, con_cara) = mapa.split_at(mapa.len() / 2);
        let escala_x = ancho as f64 / rw as f64;
        let escala_y = alto as f64 / rh as f64;
        let ancho_caja = (self.red.ventana_ancho as f64 * escala_x + 0.5).floor();
        let alto_caja = (self.red.ventana_alto as f64 * escala_y + 0.5).floor();
        let paso = self.red.paso_total as f64;

        let mut candidatas = Vec::new();
        for (n, (&l0, &l1)) in sin_cara.iter().zip(con_cara).enumerate() {
            let p = (1.0 / (1.0 + (f64::from(l0) - f64::from(l1)).exp())) as f32;
            // NaN (desbordamiento con pesos absurdos) no es candidata.
            if p >= umbral {
                let (i, j) = (banda.desde + n / columnas, n % columnas);
                let x = (j as f64 * paso * escala_x + 0.5).floor();
                let y = (i as f64 * paso * escala_y + 0.5).floor();
                let w = (x + ancho_caja).min(ancho as f64) - x;
                let h = (y + alto_caja).min(alto as f64) - y;
                // Solo un modelo con relleno y pasos extraños puede situar una ventana fuera del frame.
                if w >= 1.0 && h >= 1.0 {
                    candidatas
                        .try_reserve(1)
                        .map_err(|_| ErrorDeteccion::Interno)?;
                    candidatas.push(Candidata {
                        x: x as u32,
                        y: y as u32,
                        ancho: w as u32,
                        alto: h as u32,
                        puntuacion: p,
                    });
                }
            }
        }
        Ok(candidatas)
    }
}

/// Comprueba el tamaño del frame y el umbral (`ALGORITMO.md` §7).
pub fn validar(ancho: usize, alto: usize, umbral: f32) -> Result<(), ErrorDeteccion> {
    if ancho == 0
        || alto == 0
        || ancho.max(alto) > MAX_LADO_MAYOR
        || ancho.min(alto) > MAX_LADO_MENOR
        || umbral.is_nan()
    {
        return Err(ErrorDeteccion::Argumentos);
    }
    Ok(())
}

fn hilos_iniciales() -> usize {
    std::env::var("DETECTOR_HILOS")
        .ok()
        .and_then(|v| v.trim().parse::<usize>().ok())
        .filter(|&n| n >= 1)
        .unwrap_or_else(|| {
            thread::available_parallelism()
                .map_or(1, |n| n.get())
                .min(HILOS_POR_DEFECTO)
        })
        .min(MAX_HILOS)
}
