//! Red totalmente convolucional (`interfaces.md` §7.2, `ALGORITMO.md` §1) y su evaluación por bandas de filas.
//!
//! **Evaluación por bandas.** Para obtener unas filas del mapa de puntuaciones basta con las filas de la imagen
//! que caen en su campo receptivo. Cada banda calcula solo eso en todas las capas: la memoria no depende del alto
//! de la imagen, los datos caben en caché y las bandas son independientes entre sí (se reparten entre hilos).
//!
//! **Determinismo.** Cada valor de salida suma siempre en el mismo orden (sesgo, canal, fila y columna del
//! núcleo), no importa en qué banda o bloque caiga: el resultado es idéntico bit a bit con cualquier partición.

use std::ops::Range;

use crate::cubw::{Activacion, Capa, ErrorModelo, Forma, ModeloCubw};

/// Filtros de salida que el núcleo calcula a la vez.
const BLOQUE_SALIDAS: usize = 4;
/// Posiciones contiguas que el núcleo calcula a la vez (dos registros SSE).
const BLOQUE_X: usize = 8;
/// Tope de `f32` por búfer (512 MiB). Con la arquitectura de partida una banda ocupa unos MiB; solo lo alcanza
/// un modelo desmesurado, que así devuelve un error en vez de agotar la memoria del proceso.
const MAX_VALORES: usize = 1 << 27;

/// No hubo memoria (o el modelo pide más de lo razonable) para evaluar la red.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SinMemoria;

#[derive(Debug, Clone)]
struct Conv {
    canales_ent: usize,
    salidas: usize,
    kh: usize,
    kw: usize,
    paso: usize,
    relleno: usize,
    activacion: Activacion,
    /// Pesos en bloques de `BLOQUE_SALIDAS` filtros (el último puede ser menor). Dentro de un bloque de `n`
    /// filtros el orden es `[canal][kh][kw][n]`.
    empaquetados: Vec<f32>,
    sesgo: Vec<f32>,
}

#[derive(Debug, Clone)]
enum Etapa {
    Conv(Conv),
    MaxPool { k: usize, paso: usize },
}

/// Tamaño de un tensor `canales × alto × ancho`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Dimension {
    pub canales: usize,
    pub alto: usize,
    pub ancho: usize,
}

/// Búferes que un hilo reutiliza de una banda a la siguiente.
#[derive(Debug, Default)]
pub struct Trabajo {
    actual: Vec<f32>,
    siguiente: Vec<f32>,
    con_relleno: Vec<f32>,
    desplazamientos: Vec<usize>,
}

#[derive(Debug, Clone)]
pub struct Red {
    etapas: Vec<Etapa>,
    pub ventana_alto: usize,
    pub ventana_ancho: usize,
    /// Píxeles de la imagen reducida entre una celda del mapa y la siguiente.
    pub paso_total: u64,
}

impl Red {
    /// Convierte las capas `0..=capaSalida` a totalmente convolucional.
    pub fn desde_modelo(m: &ModeloCubw) -> Result<Red, ErrorModelo> {
        let mut etapas = Vec::new();
        let mut paso_total: u64 = 1;
        // Forma C×H×W de un FLATTEN que todavía no consumió ninguna densa.
        let mut aplanado: Option<(usize, usize, usize)> = None;
        let mut forma = Forma::Espacial {
            canales: m.canales,
            alto: m.alto,
            ancho: m.ancho,
        };
        for (capa, salida) in m.capas.iter().zip(&m.formas).take(m.capa_salida + 1) {
            match capa {
                Capa::Conv {
                    activacion,
                    canales_ent,
                    salidas,
                    k,
                    paso,
                    relleno,
                    pesos,
                    sesgo,
                } => {
                    paso_total = paso_total.saturating_mul(*paso as u64);
                    etapas.push(Etapa::Conv(Conv {
                        canales_ent: *canales_ent,
                        salidas: *salidas,
                        kh: *k,
                        kw: *k,
                        paso: *paso,
                        relleno: *relleno,
                        activacion: *activacion,
                        empaquetados: empaquetar(*salidas, canales_ent * k * k, |o, e| {
                            pesos[o * canales_ent * k * k + e]
                        }),
                        sesgo: sesgo.clone(),
                    }));
                }
                Capa::MaxPool { k, paso } => {
                    paso_total = paso_total.saturating_mul(*paso as u64);
                    etapas.push(Etapa::MaxPool { k: *k, paso: *paso });
                }
                Capa::Aplanar => {
                    if let Forma::Espacial {
                        canales,
                        alto,
                        ancho,
                    } = forma
                    {
                        aplanado = Some((canales, alto, ancho));
                    }
                }
                Capa::Lineal {
                    activacion,
                    n_ent,
                    n_sal,
                    pesos,
                    sesgo,
                } => {
                    // La densa que sigue a un FLATTEN de C×H×W es una convolución de filtros C×H×W; las
                    // siguientes son 1×1. La entrada e = (c·H + h)·W + w ya está en el orden [c][h][w].
                    let (c, h, w) = aplanado.take().unwrap_or((*n_ent, 1, 1));
                    etapas.push(Etapa::Conv(Conv {
                        canales_ent: c,
                        salidas: *n_sal,
                        kh: h,
                        kw: w,
                        paso: 1,
                        relleno: 0,
                        activacion: *activacion,
                        empaquetados: empaquetar(*n_sal, *n_ent, |o, e| pesos[e * n_sal + o]),
                        sesgo: sesgo.clone(),
                    }));
                }
            }
            forma = *salida;
        }
        let dos_logits = matches!(
            forma,
            Forma::Plana(2)
                | Forma::Espacial {
                    canales: 2,
                    alto: 1,
                    ancho: 1
                }
        );
        // Un FLATTEN de salida sin densa detrás solo tiene sentido si el tensor ya era 2×1×1.
        let flatten_suelto = matches!(aplanado, Some((_, h, w)) if h != 1 || w != 1);
        if !dos_logits || flatten_suelto {
            return Err(ErrorModelo(format!(
                "la salida de capaSalida deben ser 2 logits y es {forma:?}"
            )));
        }
        Ok(Red {
            etapas,
            ventana_alto: m.alto,
            ventana_ancho: m.ancho,
            paso_total,
        })
    }

    /// Tamaños de la entrada y de la salida de cada etapa para una imagen `alto × ancho`. El último es el del
    /// mapa de logits. `None` si la imagen es más chica que la ventana.
    pub fn dimensiones(&self, alto: usize, ancho: usize) -> Option<Vec<Dimension>> {
        if alto < self.ventana_alto || ancho < self.ventana_ancho {
            return None;
        }
        let mut d = Dimension {
            canales: 1,
            alto,
            ancho,
        };
        let mut v = vec![d];
        for etapa in &self.etapas {
            let (canales, k_alto, k_ancho, paso, relleno) = match etapa {
                Etapa::Conv(c) => (c.salidas, c.kh, c.kw, c.paso, c.relleno),
                Etapa::MaxPool { k, paso } => (d.canales, *k, *k, *paso, 0),
            };
            d = Dimension {
                canales,
                alto: (d.alto + 2 * relleno).checked_sub(k_alto)? / paso + 1,
                ancho: (d.ancho + 2 * relleno).checked_sub(k_ancho)? / paso + 1,
            };
            v.push(d);
        }
        Some(v)
    }

    /// Calcula las filas `filas` del mapa de logits de una imagen cuyas dimensiones son `dims`.
    ///
    /// `entrada(desde, destino)` debe escribir en `destino` las filas de la imagen a partir de `desde` (tantas
    /// como quepan). Devuelve `[2][filas][columnas]`. `filas` no puede estar vacío ni salirse del mapa.
    pub fn evaluar_banda<'t>(
        &self,
        dims: &[Dimension],
        filas: Range<usize>,
        entrada: impl FnOnce(usize, &mut [f32]),
        t: &'t mut Trabajo,
    ) -> Result<&'t [f32], SinMemoria> {
        // De atrás hacia delante: qué filas hacen falta a la entrada de cada etapa.
        let mut rangos = vec![filas.clone(); self.etapas.len() + 1];
        for (i, etapa) in self.etapas.iter().enumerate().rev() {
            let r = rangos[i + 1].clone();
            rangos[i] = match etapa {
                Etapa::Conv(c) => {
                    let desde = (r.start * c.paso).saturating_sub(c.relleno);
                    let hasta = ((r.end - 1) * c.paso + c.kh).saturating_sub(c.relleno);
                    desde..hasta.min(dims[i].alto)
                }
                Etapa::MaxPool { k, paso } => r.start * paso..(r.end - 1) * paso + k,
            };
        }

        preparar(&mut t.actual, &[rangos[0].len(), dims[0].ancho])?;
        entrada(rangos[0].start, &mut t.actual);

        for (i, etapa) in self.etapas.iter().enumerate() {
            let (ent, sal) = (dims[i], dims[i + 1]);
            let filas_ent = rangos[i].clone();
            let filas_sal = rangos[i + 1].clone();
            preparar(
                &mut t.siguiente,
                &[sal.canales, filas_sal.len(), sal.ancho],
            )?;
            match etapa {
                Etapa::Conv(c) if c.relleno > 0 => {
                    // Se copia la banda sobre un lienzo de ceros que ya incluye el relleno.
                    let alto = (filas_sal.len() - 1) * c.paso + c.kh;
                    let ancho = ent.ancho + 2 * c.relleno;
                    preparar(&mut t.con_relleno, &[ent.canales, alto, ancho])?;
                    let primera = (filas_sal.start * c.paso) as isize - c.relleno as isize;
                    for canal in 0..ent.canales {
                        for f in filas_ent.clone() {
                            let destino = f as isize - primera;
                            if destino < 0 || destino as usize >= alto {
                                continue;
                            }
                            let origen = (canal * filas_ent.len() + f - filas_ent.start) * ent.ancho;
                            let inicio = (canal * alto + destino as usize) * ancho + c.relleno;
                            t.con_relleno[inicio..inicio + ent.ancho]
                                .copy_from_slice(&t.actual[origen..origen + ent.ancho]);
                        }
                    }
                    convolucionar(
                        c,
                        &t.con_relleno,
                        alto,
                        ancho,
                        &mut t.siguiente,
                        filas_sal.len(),
                        sal.ancho,
                        &mut t.desplazamientos,
                    );
                }
                Etapa::Conv(c) => {
                    convolucionar(
                        c,
                        &t.actual,
                        filas_ent.len(),
                        ent.ancho,
                        &mut t.siguiente,
                        filas_sal.len(),
                        sal.ancho,
                        &mut t.desplazamientos,
                    );
                }
                Etapa::MaxPool { k, paso } => {
                    maxpool(
                        *k,
                        *paso,
                        &t.actual,
                        filas_ent.len(),
                        ent.ancho,
                        &mut t.siguiente,
                        filas_sal.len(),
                        sal.ancho,
                    );
                }
            }
            std::mem::swap(&mut t.actual, &mut t.siguiente);
        }
        Ok(&t.actual)
    }
}

/// Reordena los pesos para el núcleo. `peso(salida, e)` con `e = (canal·kh + fila)·kw + columna`.
fn empaquetar(salidas: usize, por_filtro: usize, peso: impl Fn(usize, usize) -> f32) -> Vec<f32> {
    let mut v = Vec::with_capacity(salidas * por_filtro);
    for primera in (0..salidas).step_by(BLOQUE_SALIDAS) {
        let n = BLOQUE_SALIDAS.min(salidas - primera);
        for e in 0..por_filtro {
            for o in primera..primera + n {
                v.push(peso(o, e));
            }
        }
    }
    v
}

/// Deja `v` con `producto(factores)` ceros, sin abortar el proceso si no hay memoria.
fn preparar(v: &mut Vec<f32>, factores: &[usize]) -> Result<(), SinMemoria> {
    let n = factores
        .iter()
        .try_fold(1usize, |a, &b| a.checked_mul(b))
        .filter(|&n| n <= MAX_VALORES)
        .ok_or(SinMemoria)?;
    v.clear();
    v.try_reserve(n).map_err(|_| SinMemoria)?;
    v.resize(n, 0.0);
    Ok(())
}

/// Convolución válida: `ent` es `[canales][alto_ent][ancho_ent]` y `sal` es `[salidas][alto_sal][ancho_sal]`; la
/// fila 0 de salida empieza en la fila 0 de entrada.
fn convolucionar(
    c: &Conv,
    ent: &[f32],
    alto_ent: usize,
    ancho_ent: usize,
    sal: &mut [f32],
    alto_sal: usize,
    ancho_sal: usize,
    desplazamientos: &mut Vec<usize>,
) {
    let por_filtro = c.canales_ent * c.kh * c.kw;
    let plano_ent = alto_ent * ancho_ent;
    let plano_sal = alto_sal * ancho_sal;
    // Dónde está, respecto de la esquina de la ventana, cada entrada de un filtro ([canal][kh][kw]).
    desplazamientos.clear();
    for canal in 0..c.canales_ent {
        for ky in 0..c.kh {
            let inicio = canal * plano_ent + ky * ancho_ent;
            desplazamientos.extend(inicio..inicio + c.kw);
        }
    }
    let banda = Banda {
        ent,
        desplazamientos,
        salto_fila: c.paso * ancho_ent,
        paso: c.paso,
        alto: alto_sal,
        ancho: ancho_sal,
    };
    for primera in (0..c.salidas).step_by(BLOQUE_SALIDAS) {
        let n = BLOQUE_SALIDAS.min(c.salidas - primera);
        let pesos = &c.empaquetados[primera * por_filtro..][..n * por_filtro];
        let sesgo = &c.sesgo[primera..primera + n];
        let destino = &mut sal[primera * plano_sal..][..n * plano_sal];
        match n {
            4 => bloque::<4>(&banda, pesos, sesgo, destino),
            3 => bloque::<3>(&banda, pesos, sesgo, destino),
            2 => bloque::<2>(&banda, pesos, sesgo, destino),
            _ => bloque::<1>(&banda, pesos, sesgo, destino),
        }
    }
    activar(c.activacion, sal);
}

/// Lo que un bloque de filtros necesita saber de la entrada y de la salida.
struct Banda<'a> {
    ent: &'a [f32],
    desplazamientos: &'a [usize],
    /// Elementos de entrada entre una fila de salida y la siguiente.
    salto_fila: usize,
    paso: usize,
    alto: usize,
    ancho: usize,
}

/// Los `N` filtros de un bloque sobre toda la banda.
fn bloque<const N: usize>(b: &Banda<'_>, pesos: &[f32], sesgo: &[f32], sal: &mut [f32]) {
    let plano_sal = b.alto * b.ancho;
    for fila in 0..b.alto {
        let base = fila * b.salto_fila;
        if b.paso == 1 && b.ancho >= BLOQUE_X {
            let mut x = 0;
            while x < b.ancho {
                // El último bloque se solapa con el anterior: vuelve a calcular los mismos valores.
                let xi = x.min(b.ancho - BLOQUE_X);
                let a = nucleo::<N, BLOQUE_X>(b, pesos, sesgo, base + xi);
                for (o, valores) in a.iter().enumerate() {
                    sal[o * plano_sal + fila * b.ancho + xi..][..BLOQUE_X].copy_from_slice(valores);
                }
                x += BLOQUE_X;
            }
        } else {
            for x in 0..b.ancho {
                let a = nucleo::<N, 1>(b, pesos, sesgo, base + x * b.paso);
                for (o, valores) in a.iter().enumerate() {
                    sal[o * plano_sal + fila * b.ancho + x] = valores[0];
                }
            }
        }
    }
}

/// `N` filtros en `X` posiciones contiguas. Los acumuladores son locales para que queden en registros.
#[inline(always)]
fn nucleo<const N: usize, const X: usize>(
    b: &Banda<'_>,
    pesos: &[f32],
    sesgo: &[f32],
    base: usize,
) -> [[f32; X]; N] {
    let mut a = [[0f32; X]; N];
    for (fila, &s) in a.iter_mut().zip(sesgo) {
        *fila = [s; X];
    }
    let ent = &b.ent[base..];
    for (&d, w) in b.desplazamientos.iter().zip(pesos.chunks_exact(N)) {
        let v = &ent[d..d + X];
        for o in 0..N {
            for l in 0..X {
                a[o][l] += w[o] * v[l];
            }
        }
    }
    a
}

#[inline(always)]
fn mayor(a: f32, b: f32) -> f32 {
    if a > b {
        a
    } else {
        b
    }
}

fn maxpool(
    k: usize,
    paso: usize,
    ent: &[f32],
    alto_ent: usize,
    ancho_ent: usize,
    sal: &mut [f32],
    alto_sal: usize,
    ancho_sal: usize,
) {
    let canales = sal.len() / (alto_sal * ancho_sal);
    for canal in 0..canales {
        for fila in 0..alto_sal {
            let destino = &mut sal[(canal * alto_sal + fila) * ancho_sal..][..ancho_sal];
            let origen = (canal * alto_ent + fila * paso) * ancho_ent;
            if k == 2 && paso == 2 {
                // Caso de la arquitectura base, escrito para que se vectorice.
                let f0 = &ent[origen..][..2 * ancho_sal];
                let f1 = &ent[origen + ancho_ent..][..2 * ancho_sal];
                for ((d, p), q) in destino.iter_mut().zip(f0.chunks_exact(2)).zip(f1.chunks_exact(2)) {
                    *d = mayor(mayor(p[0], p[1]), mayor(q[0], q[1]));
                }
            } else {
                for (x, d) in destino.iter_mut().enumerate() {
                    let mut m = f32::NEG_INFINITY;
                    for ky in 0..k {
                        for &v in &ent[origen + ky * ancho_ent + x * paso..][..k] {
                            m = mayor(v, m);
                        }
                    }
                    *d = m;
                }
            }
        }
    }
}

fn activar(a: Activacion, v: &mut [f32]) {
    match a {
        Activacion::Relu => v.iter_mut().for_each(|x| *x = mayor(*x, 0.0)),
        Activacion::Sigmoide => v.iter_mut().for_each(|x| *x = 1.0 / (1.0 + (-*x).exp())),
        Activacion::Tanh => v.iter_mut().for_each(|x| *x = x.tanh()),
        Activacion::Lineal => {}
    }
}
