//! Prueba obligatoria de `interfaces.md` §6.3: mismas cajas que la referencia en Java. Recorre
//! `pruebas/golden/<caso>/` (formato en `ALGORITMO.md` §8). Tolerancias: mismo `n`, cajas ±1 px, puntuación
//! ±1e-4 y cada píxel del recorte ±1. Además exige que 1 hilo y varios den exactamente lo mismo.
//!
//! No usa el arnés de pruebas (`harness = false`) para que el informe se vea siempre.

use std::fs;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use detector::ffi::{det_crear, det_destruir, det_detectar, Caja};

const BYTES_RECORTE: usize = 4096;

struct Esperado {
    umbral: f32,
    max_cajas: usize,
    cajas: Vec<([i32; 4], f32)>,
    recortes: Vec<u8>,
}

struct Lector<'a>(&'a [u8]);

impl<'a> Lector<'a> {
    fn bytes(&mut self, n: usize) -> Result<&'a [u8], String> {
        if n > self.0.len() {
            return Err("archivo golden truncado".into());
        }
        let (a, b) = self.0.split_at(n);
        self.0 = b;
        Ok(a)
    }
    fn i32(&mut self) -> Result<i32, String> {
        Ok(i32::from_be_bytes(self.bytes(4)?.try_into().unwrap()))
    }
    fn f32(&mut self) -> Result<f32, String> {
        Ok(f32::from_be_bytes(self.bytes(4)?.try_into().unwrap()))
    }
}

fn leer_frame(datos: &[u8]) -> Result<(u32, u32, Vec<u8>), String> {
    let mut l = Lector(datos);
    let (ancho, alto) = (l.i32()?, l.i32()?);
    let n = i64::from(ancho) * i64::from(alto);
    if ancho <= 0 || alto <= 0 || n != l.0.len() as i64 {
        return Err(format!(
            "frame.gris dice {ancho}x{alto} y trae {} píxeles",
            l.0.len()
        ));
    }
    Ok((ancho as u32, alto as u32, l.0.to_vec()))
}

fn leer_esperado(datos: &[u8]) -> Result<Esperado, String> {
    let mut l = Lector(datos);
    let umbral = l.f32()?;
    let max_cajas = usize::try_from(l.i32()?).map_err(|_| "max_cajas negativo")?;
    let n = usize::try_from(l.i32()?).map_err(|_| "n negativo")?;
    if n > max_cajas {
        return Err(format!("n = {n} mayor que max_cajas = {max_cajas}"));
    }
    let mut cajas = Vec::new();
    for _ in 0..n {
        let c = [l.i32()?, l.i32()?, l.i32()?, l.i32()?];
        cajas.push((c, l.f32()?));
    }
    let recortes = l.bytes(n * BYTES_RECORTE)?.to_vec();
    if !l.0.is_empty() {
        return Err(format!("sobran {} bytes en esperado.bin", l.0.len()));
    }
    Ok(Esperado {
        umbral,
        max_cajas,
        cajas,
        recortes,
    })
}

type Resultado = (Vec<Caja>, Vec<u8>);

/// Detecta con la interfaz C, con el número de hilos que fije el detector al crearse.
fn detectar(modelo: &[u8], ancho: u32, alto: u32, gris: &[u8], e: &Esperado) -> Result<Resultado, String> {
    // SAFETY: los búferes miden lo que se declara y el handle se usa en un solo hilo.
    unsafe {
        let h = det_crear(modelo.as_ptr(), modelo.len());
        if h.is_null() {
            return Err("det_crear devolvió NULL".into());
        }
        let mut cajas = vec![Caja::default(); e.max_cajas];
        let mut recortes = vec![0u8; e.max_cajas * BYTES_RECORTE];
        let n = det_detectar(
            h,
            gris.as_ptr(),
            ancho,
            alto,
            e.umbral,
            cajas.as_mut_ptr(),
            e.max_cajas as u32,
            recortes.as_mut_ptr(),
        );
        det_destruir(h);
        if n < 0 {
            return Err(format!("det_detectar devolvió {n}"));
        }
        cajas.truncate(n as usize);
        recortes.truncate(n as usize * BYTES_RECORTE);
        Ok((cajas, recortes))
    }
}

/// Compara con la referencia y devuelve las diferencias fuera de tolerancia, y las mayores observadas.
fn comparar(obtenido: &Resultado, e: &Esperado) -> (Vec<String>, i32, f32, i32) {
    let (cajas, recortes) = obtenido;
    let mut fallos = Vec::new();
    let (mut max_px, mut max_p, mut max_gris) = (0i32, 0f32, 0i32);
    if cajas.len() != e.cajas.len() {
        fallos.push(format!(
            "n = {}, la referencia da {}",
            cajas.len(),
            e.cajas.len()
        ));
    }
    for (i, (c, (r, p))) in cajas.iter().zip(&e.cajas).enumerate() {
        let propia = [c.x, c.y, c.ancho, c.alto].map(i32::from);
        let d_px = (0..4).map(|k| (propia[k] - r[k]).abs()).max().unwrap_or(0);
        let d_p = (c.puntuacion - p).abs();
        let mia = &recortes[i * BYTES_RECORTE..][..BYTES_RECORTE];
        let suya = &e.recortes[i * BYTES_RECORTE..][..BYTES_RECORTE];
        let distintos = mia
            .iter()
            .zip(suya)
            .filter(|(a, b)| a.abs_diff(**b) > 1)
            .count();
        let d_gris = mia
            .iter()
            .zip(suya)
            .map(|(a, b)| i32::from(a.abs_diff(*b)))
            .max()
            .unwrap_or(0);
        max_px = max_px.max(d_px);
        max_p = max_p.max(d_p);
        max_gris = max_gris.max(d_gris);
        if d_px > 1 || d_p.is_nan() || d_p > 1e-4 {
            fallos.push(format!(
                "caja {i}: {propia:?} p={:.6}, la referencia da {r:?} p={p:.6}",
                c.puntuacion
            ));
        }
        if distintos > 0 {
            fallos.push(format!(
                "recorte {i}: {distintos} píxeles difieren en más de 1 (máximo {d_gris})"
            ));
        }
    }
    (fallos, max_px, max_p, max_gris)
}

fn correr(caso: &Path) -> Result<String, Vec<String>> {
    let uno = |texto: String| vec![texto];
    let leer = |nombre: &str| {
        fs::read(caso.join(nombre)).map_err(|e| vec![format!("no se pudo leer {nombre}: {e}")])
    };
    let modelo = leer("modelo.cubw")?;
    let (ancho, alto, gris) = leer_frame(&leer("frame.gris")?).map_err(uno)?;
    let esperado = leer_esperado(&leer("esperado.bin")?).map_err(uno)?;

    std::env::set_var("DETECTOR_HILOS", "1");
    let secuencial = detectar(&modelo, ancho, alto, &gris, &esperado).map_err(uno)?;
    std::env::set_var("DETECTOR_HILOS", "8");
    let paralelo = detectar(&modelo, ancho, alto, &gris, &esperado).map_err(uno)?;

    let (mut fallos, d_px, d_p, d_gris) = comparar(&secuencial, &esperado);
    if secuencial != paralelo {
        fallos.push("el resultado con 8 hilos difiere del de 1 hilo".into());
    }
    if fallos.is_empty() {
        Ok(format!(
            "{ancho}x{alto}, umbral {}, {} de {} cajas; diferencias máximas: {d_px} px, {d_p:.1e} de puntuación, {d_gris} de gris",
            esperado.umbral,
            esperado.cajas.len(),
            esperado.max_cajas
        ))
    } else {
        Err(fallos)
    }
}

fn main() -> ExitCode {
    let raiz = Path::new(env!("CARGO_MANIFEST_DIR")).join("pruebas").join("golden");
    let mut casos: Vec<PathBuf> = fs::read_dir(&raiz)
        .map(|d| {
            d.filter_map(Result::ok)
                .map(|e| e.path())
                .filter(|p| p.is_dir())
                .collect()
        })
        .unwrap_or_default();
    casos.sort();
    if casos.is_empty() {
        println!(
            "golden: NO HAY CASOS en {}. No se comparó NADA con la referencia Java.",
            raiz.display()
        );
        return ExitCode::SUCCESS;
    }

    let mut fallidos = 0;
    for caso in &casos {
        let nombre = caso.file_name().unwrap_or_default().to_string_lossy();
        match correr(caso) {
            Ok(resumen) => println!("golden {nombre}: bien ({resumen})"),
            Err(fallos) => {
                fallidos += 1;
                println!("golden {nombre}: FALLA");
                for f in fallos {
                    println!("    {f}");
                }
            }
        }
    }
    println!("golden: {} casos, {fallidos} fallidos", casos.len());
    if fallidos == 0 {
        ExitCode::SUCCESS
    } else {
        ExitCode::FAILURE
    }
}
