//! Reducción bilineal (`ALGORITMO.md` §3) y recorte de 64×64 (`ALGORITMO.md` §6). La aritmética es en `f64`,
//! con la fórmula escrita tal como está en el documento.

/// Lado del recorte que consume la red de embeddings (`interfaces.md` §1).
pub const LADO_RECORTE: usize = 64;
/// Bytes de un recorte.
pub const BYTES_RECORTE: usize = LADO_RECORTE * LADO_RECORTE;

/// De qué dos píxeles de origen sale un píxel de destino en un eje, y con qué peso el segundo.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Muestra {
    pub i0: usize,
    pub i1: usize,
    pub f: f64,
}

/// Muestra del píxel `i` de destino al llevar un eje de `origen` píxeles a `destino` (centros de píxel,
/// sin antialias).
#[inline]
pub fn muestra(i: usize, origen: usize, destino: usize) -> Muestra {
    let s = (i as f64 + 0.5) * (origen as f64 / destino as f64) - 0.5;
    let s = s.clamp(0.0, (origen - 1) as f64);
    let i0 = s.floor() as usize;
    Muestra {
        i0,
        i1: (i0 + 1).min(origen - 1),
        f: s - i0 as f64,
    }
}

/// Combina los cuatro píxeles vecinos.
#[inline]
fn mezcla(p00: u8, p01: u8, p10: u8, p11: u8, fx: f64, fy: f64) -> f64 {
    (1.0 - fy) * ((1.0 - fx) * f64::from(p00) + fx * f64::from(p01))
        + fy * ((1.0 - fx) * f64::from(p10) + fx * f64::from(p11))
}

/// Filas `[desde, desde + n)` de la imagen `ancho × alto` reducida a `rw × rh`, ya como entrada de la red
/// (`v / 255`). `columnas` son las muestras del eje x y `salida` mide `n × rw`.
pub fn reducir_filas(
    gris: &[u8],
    ancho: usize,
    alto: usize,
    rh: usize,
    columnas: &[Muestra],
    desde: usize,
    salida: &mut [f32],
) {
    let rw = columnas.len();
    for (n, fila) in salida.chunks_exact_mut(rw).enumerate() {
        let y = muestra(desde + n, alto, rh);
        let f0 = &gris[y.i0 * ancho..][..ancho];
        let f1 = &gris[y.i1 * ancho..][..ancho];
        for (destino, x) in fila.iter_mut().zip(columnas) {
            let v = mezcla(f0[x.i0], f0[x.i1], f1[x.i0], f1[x.i1], x.f, y.f);
            *destino = (v / 255.0) as f32;
        }
    }
}

/// Recorte de 64×64 de la caja `(x, y, ancho_caja, alto_caja)`: cuadrado de lado `round(1,2 × lado mayor)`
/// centrado en la caja, con los bordes del frame replicados, reducido con la bilineal.
pub fn recortar(
    gris: &[u8],
    ancho: usize,
    alto: usize,
    x: u32,
    y: u32,
    ancho_caja: u32,
    alto_caja: u32,
    salida: &mut [u8],
) {
    debug_assert_eq!(salida.len(), BYTES_RECORTE);
    let lado = (1.2 * f64::from(ancho_caja.max(alto_caja)) + 0.5).floor() as i64;
    let lado = lado.max(1);
    let ox = (2 * i64::from(x) + i64::from(ancho_caja) - lado).div_euclid(2);
    let oy = (2 * i64::from(y) + i64::from(alto_caja) - lado).div_euclid(2);
    let lado = lado as usize;

    let columna = |u: usize| (ox + u as i64).clamp(0, ancho as i64 - 1) as usize;
    let fila = |v: usize| (oy + v as i64).clamp(0, alto as i64 - 1) as usize;

    for (j, destino) in salida.chunks_exact_mut(LADO_RECORTE).enumerate() {
        let my = muestra(j, lado, LADO_RECORTE);
        let f0 = &gris[fila(my.i0) * ancho..][..ancho];
        let f1 = &gris[fila(my.i1) * ancho..][..ancho];
        for (i, pixel) in destino.iter_mut().enumerate() {
            let mx = muestra(i, lado, LADO_RECORTE);
            let (c0, c1) = (columna(mx.i0), columna(mx.i1));
            let v = mezcla(f0[c0], f0[c1], f1[c0], f1[c1], mx.f, my.f);
            *pixel = (v + 0.5).floor().clamp(0.0, 255.0) as u8;
        }
    }
}
