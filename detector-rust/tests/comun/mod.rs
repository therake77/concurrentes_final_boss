//! Utilidades compartidas por las pruebas y el medidor: un generador de números reproducible y un escritor de
//! CUBW v2 (`interfaces.md` §7), independiente del lector de la biblioteca.

#![allow(dead_code)]

/// SplitMix64: reproducible y sin dependencias.
pub struct Azar(pub u64);

impl Azar {
    pub fn siguiente(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    /// Uniforme en `[-a, a)`.
    pub fn simetrico(&mut self, a: f32) -> f32 {
        let u = (self.siguiente() >> 40) as f32 / (1u64 << 24) as f32;
        (2.0 * u - 1.0) * a
    }

    pub fn menor_que(&mut self, n: u64) -> u64 {
        self.siguiente() % n
    }

    pub fn bytes(&mut self, n: usize) -> Vec<u8> {
        (0..n).map(|_| (self.siguiente() >> 32) as u8).collect()
    }
}

pub const RELU: i32 = 0;
pub const SIGMOIDE: i32 = 1;
pub const TANH: i32 = 2;
pub const LINEAL: i32 = 3;

/// Capa de un modelo de prueba. Las formas de entrada se calculan al escribir.
#[derive(Clone, Debug)]
pub enum CapaP {
    /// `pesos` en orden `[salida][entrada][kh][kw]`.
    Conv {
        act: i32,
        salidas: usize,
        k: usize,
        paso: usize,
        relleno: usize,
        pesos: Vec<f32>,
        sesgo: Vec<f32>,
    },
    /// `pesos` en orden `[entrada][salida]`.
    Lineal {
        act: i32,
        n_sal: usize,
        pesos: Vec<f32>,
        sesgo: Vec<f32>,
    },
    MaxPool {
        k: usize,
        paso: usize,
    },
    Aplanar,
}

#[derive(Clone, Debug)]
pub struct ModeloP {
    pub tipo: i32,
    pub canales: usize,
    pub alto: usize,
    pub ancho: usize,
    pub salida_normalizada: i32,
    pub capa_salida: usize,
    pub cara_min: f32,
    pub factor: f32,
    pub nms_iou: f32,
    pub capas: Vec<CapaP>,
}

impl ModeloP {
    pub fn detector(alto: usize, ancho: usize, capas: Vec<CapaP>) -> ModeloP {
        ModeloP {
            tipo: 1,
            canales: 1,
            alto,
            ancho,
            salida_normalizada: 0,
            capa_salida: capas.len() - 1,
            cara_min: 40.0,
            factor: 1.25,
            nms_iou: 0.3,
            capas,
        }
    }

    pub fn escribir(&self) -> Vec<u8> {
        let mut s = b"CUBW".to_vec();
        let entero = |s: &mut Vec<u8>, v: usize| s.extend_from_slice(&(v as i32).to_be_bytes());
        let reales = |s: &mut Vec<u8>, v: &[f32]| {
            for x in v {
                s.extend_from_slice(&x.to_be_bytes());
            }
        };
        entero(&mut s, 2);
        entero(&mut s, self.tipo as usize);
        entero(&mut s, self.canales);
        entero(&mut s, self.alto);
        entero(&mut s, self.ancho);
        entero(&mut s, 0);
        entero(&mut s, self.salida_normalizada as usize);
        entero(&mut s, self.capa_salida);
        if self.tipo == 1 {
            reales(&mut s, &[self.cara_min, self.factor, self.nms_iou]);
        }
        entero(&mut s, self.capas.len());
        // Forma actual: (canales, alto, ancho); plana = (n, 0, 0).
        let (mut c, mut h, mut w) = (self.canales, self.alto, self.ancho);
        for capa in &self.capas {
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
                    assert_eq!(pesos.len(), salidas * c * k * k);
                    assert_eq!(sesgo.len(), *salidas);
                    entero(&mut s, 1);
                    for v in [*act as usize, c, h, w, *salidas, *k, *paso, *relleno] {
                        entero(&mut s, v);
                    }
                    reales(&mut s, pesos);
                    reales(&mut s, sesgo);
                    c = *salidas;
                    h = (h + 2 * relleno - k) / paso + 1;
                    w = (w + 2 * relleno - k) / paso + 1;
                }
                CapaP::Lineal {
                    act,
                    n_sal,
                    pesos,
                    sesgo,
                } => {
                    assert_eq!(pesos.len(), c * n_sal);
                    assert_eq!(sesgo.len(), *n_sal);
                    entero(&mut s, 0);
                    for v in [*act as usize, c, *n_sal] {
                        entero(&mut s, v);
                    }
                    reales(&mut s, pesos);
                    reales(&mut s, sesgo);
                    c = *n_sal;
                }
                CapaP::MaxPool { k, paso } => {
                    entero(&mut s, 3);
                    for v in [c, h, w, *k, *paso] {
                        entero(&mut s, v);
                    }
                    h = (h - k) / paso + 1;
                    w = (w - k) / paso + 1;
                }
                CapaP::Aplanar => {
                    entero(&mut s, 2);
                    c *= h * w;
                    h = 0;
                    w = 0;
                }
            }
        }
        s
    }
}

/// Pesos aleatorios con escala `sqrt(3 / fan_in)`, para que las activaciones no se disparen.
pub fn conv_azar(
    azar: &mut Azar,
    act: i32,
    entradas: usize,
    salidas: usize,
    k: usize,
    paso: usize,
    relleno: usize,
) -> CapaP {
    let a = (3.0 / (entradas * k * k) as f32).sqrt();
    CapaP::Conv {
        act,
        salidas,
        k,
        paso,
        relleno,
        pesos: (0..salidas * entradas * k * k).map(|_| azar.simetrico(a)).collect(),
        sesgo: (0..salidas).map(|_| azar.simetrico(0.1)).collect(),
    }
}

pub fn lineal_azar(azar: &mut Azar, act: i32, n_ent: usize, n_sal: usize) -> CapaP {
    let a = (3.0 / n_ent as f32).sqrt();
    CapaP::Lineal {
        act,
        n_sal,
        pesos: (0..n_ent * n_sal).map(|_| azar.simetrico(a)).collect(),
        sesgo: (0..n_sal).map(|_| azar.simetrico(0.1)).collect(),
    }
}

/// Arquitectura de partida de `ALGORITMO.md` §9 con pesos aleatorios.
pub fn arquitectura_base(semilla: u64) -> ModeloP {
    let mut z = Azar(semilla);
    let capas = vec![
        conv_azar(&mut z, RELU, 1, 16, 3, 1, 0),
        CapaP::MaxPool { k: 2, paso: 2 },
        conv_azar(&mut z, RELU, 16, 32, 4, 1, 0),
        CapaP::MaxPool { k: 2, paso: 2 },
        CapaP::Aplanar,
        lineal_azar(&mut z, RELU, 512, 64),
        lineal_azar(&mut z, LINEAL, 64, 2),
    ];
    ModeloP::detector(24, 24, capas)
}

/// Detector de juguete con resultados calculables a mano: ventana de 8×8 y
/// `p = sigmoide(20 · brillo medio − 10)`. Escalas: caras de 8 y de 32 px.
pub fn modelo_cuadrado() -> ModeloP {
    let mut pesos = vec![0f32; 64 * 2];
    for e in 0..64 {
        pesos[e * 2 + 1] = 20.0 / 64.0;
    }
    let mut m = ModeloP::detector(
        8,
        8,
        vec![
            CapaP::Aplanar,
            CapaP::Lineal {
                act: LINEAL,
                n_sal: 2,
                pesos,
                sesgo: vec![0.0, -10.0],
            },
        ],
    );
    m.cara_min = 8.0;
    m.factor = 4.0;
    m
}

/// Frame negro con cuadrados blancos de 8×8 en las esquinas indicadas `(x, y)`.
pub fn frame_con_cuadrados(ancho: usize, alto: usize, esquinas: &[(usize, usize)]) -> Vec<u8> {
    let mut v = vec![0u8; ancho * alto];
    for &(x, y) in esquinas {
        for f in y..y + 8 {
            v[f * ancho + x..f * ancho + x + 8].fill(255);
        }
    }
    v
}
