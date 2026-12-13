//! Lector del formato de pesos CUBW v2 (`interfaces.md` §7, `ALGORITMO.md` §1). Todo big-endian.
//!
//! Este lector es genérico (acepta cualquier `tipoModelo`) y comprueba la estructura: magia, versión, formas
//! encadenadas desde `canales × alto × ancho`, pesos finitos y que no sobren ni falten bytes. Las restricciones
//! propias del detector las comprueba [`crate::red`].
//!
//! No reserva memoria para unos pesos sin comprobar antes que sus bytes están en el archivo: un archivo corrupto
//! no puede pedir más memoria que su propio tamaño. Ninguna entrada provoca un pánico.

use std::fmt;

/// Motivo por el que unos pesos no sirven.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ErrorModelo(pub String);

impl fmt::Display for ErrorModelo {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "modelo inválido: {}", self.0)
    }
}

impl std::error::Error for ErrorModelo {}

fn error<T>(mensaje: impl Into<String>) -> Result<T, ErrorModelo> {
    Err(ErrorModelo(mensaje.into()))
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Activacion {
    Relu,
    Sigmoide,
    Tanh,
    Lineal,
}

impl Activacion {
    fn desde_codigo(codigo: i32) -> Result<Self, ErrorModelo> {
        match codigo {
            0 => Ok(Activacion::Relu),
            1 => Ok(Activacion::Sigmoide),
            2 => Ok(Activacion::Tanh),
            3 => Ok(Activacion::Lineal),
            otro => error(format!("activación desconocida {otro}")),
        }
    }
}

/// Forma del tensor entre capas (sin la dimensión de lote).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Forma {
    Espacial {
        canales: usize,
        alto: usize,
        ancho: usize,
    },
    Plana(usize),
}

/// Una capa tal como está en el archivo (todavía sin convertir a convolución).
#[derive(Debug, Clone)]
pub enum Capa {
    /// Pesos en orden `[salida][entrada][kh][kw]`.
    Conv {
        activacion: Activacion,
        canales_ent: usize,
        salidas: usize,
        k: usize,
        paso: usize,
        relleno: usize,
        pesos: Vec<f32>,
        sesgo: Vec<f32>,
    },
    /// Pesos en orden `[entrada][salida]`.
    Lineal {
        activacion: Activacion,
        n_ent: usize,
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

/// Campos que solo lleva la cabecera de un detector (`tipoModelo` 1).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ParametrosDetector {
    pub cara_min_px: f32,
    pub factor_escala: f32,
    pub nms_iou: f32,
}

#[derive(Debug, Clone)]
pub struct ModeloCubw {
    pub tipo_modelo: i32,
    pub canales: usize,
    pub alto: usize,
    pub ancho: usize,
    pub normalizacion: i32,
    pub salida_normalizada: i32,
    pub capa_salida: usize,
    pub detector: Option<ParametrosDetector>,
    pub capas: Vec<Capa>,
    /// `formas[i]` es la forma de salida de `capas[i]` con la entrada de la cabecera.
    pub formas: Vec<Forma>,
}

struct Lector<'a> {
    resto: &'a [u8],
}

impl<'a> Lector<'a> {
    fn bytes(&mut self, n: usize) -> Result<&'a [u8], ErrorModelo> {
        if n > self.resto.len() {
            return error("archivo truncado");
        }
        let (cabeza, cola) = self.resto.split_at(n);
        self.resto = cola;
        Ok(cabeza)
    }

    fn cuatro(&mut self) -> Result<[u8; 4], ErrorModelo> {
        let b = self.bytes(4)?;
        Ok([b[0], b[1], b[2], b[3]])
    }

    fn i32(&mut self) -> Result<i32, ErrorModelo> {
        Ok(i32::from_be_bytes(self.cuatro()?))
    }

    fn f32(&mut self) -> Result<f32, ErrorModelo> {
        Ok(f32::from_be_bytes(self.cuatro()?))
    }

    /// Entero que debe valer al menos `minimo` (que no es negativo).
    fn entero(&mut self, minimo: i32, nombre: &str) -> Result<usize, ErrorModelo> {
        let v = self.i32()?;
        if v < minimo {
            return error(format!("{nombre} = {v}, debe ser al menos {minimo}"));
        }
        usize::try_from(v).map_err(|_| ErrorModelo(format!("{nombre} fuera de rango")))
    }

    /// `n` floats finitos. Primero se comprueba que caben en lo que queda del archivo y recién se reserva.
    fn floats(&mut self, n: usize) -> Result<Vec<f32>, ErrorModelo> {
        let largo = match n.checked_mul(4) {
            Some(largo) if largo <= self.resto.len() => largo,
            _ => return error("archivo truncado: faltan pesos"),
        };
        let crudo = self.bytes(largo)?;
        let mut v = Vec::new();
        v.try_reserve_exact(n)
            .map_err(|_| ErrorModelo("sin memoria para los pesos".into()))?;
        for t in crudo.chunks_exact(4) {
            let x = f32::from_be_bytes([t[0], t[1], t[2], t[3]]);
            if !x.is_finite() {
                return error("peso no finito");
            }
            v.push(x);
        }
        Ok(v)
    }
}

fn producto(factores: &[usize]) -> Result<usize, ErrorModelo> {
    factores
        .iter()
        .try_fold(1usize, |a, &b| a.checked_mul(b))
        .ok_or_else(|| ErrorModelo("dimensiones demasiado grandes".into()))
}

/// Lee un archivo CUBW v2 completo.
pub fn leer(datos: &[u8]) -> Result<ModeloCubw, ErrorModelo> {
    let mut l = Lector { resto: datos };
    if l.bytes(4)? != b"CUBW" {
        return error("la magia no es CUBW");
    }
    let version = l.i32()?;
    if version != 2 {
        return error(format!("versión {version}, se esperaba 2"));
    }
    let tipo_modelo = l.i32()?;
    if tipo_modelo != 1 && tipo_modelo != 2 {
        return error(format!("tipoModelo {tipo_modelo} desconocido"));
    }
    let canales = l.entero(1, "canales")?;
    let alto = l.entero(1, "alto")?;
    let ancho = l.entero(1, "ancho")?;
    let normalizacion = l.i32()?;
    let salida_normalizada = l.i32()?;
    let capa_salida = l.entero(0, "capaSalida")?;
    let detector = if tipo_modelo == 1 {
        Some(ParametrosDetector {
            cara_min_px: l.f32()?,
            factor_escala: l.f32()?,
            nms_iou: l.f32()?,
        })
    } else {
        None
    };
    let n_capas = l.entero(1, "capas")?;
    // Cada capa ocupa al menos 4 bytes.
    if n_capas > l.resto.len() / 4 {
        return error("más capas de las que caben en el archivo");
    }
    if capa_salida >= n_capas {
        return error("capaSalida fuera de rango");
    }

    // Las listas crecen capa a capa: no se reserva según lo que declare la cabecera.
    let mut capas = Vec::new();
    let mut formas = Vec::new();
    let mut forma = Forma::Espacial {
        canales,
        alto,
        ancho,
    };
    for i in 0..n_capas {
        let (capa, salida) =
            leer_capa(&mut l, forma).map_err(|e| ErrorModelo(format!("capa {i}: {}", e.0)))?;
        capas.push(capa);
        formas.push(salida);
        forma = salida;
    }
    if !l.resto.is_empty() {
        return error(format!("sobran {} bytes", l.resto.len()));
    }
    Ok(ModeloCubw {
        tipo_modelo,
        canales,
        alto,
        ancho,
        normalizacion,
        salida_normalizada,
        capa_salida,
        detector,
        capas,
        formas,
    })
}

/// Lee una capa cuya entrada tiene la forma `entrada` y devuelve además su forma de salida.
fn leer_capa(l: &mut Lector<'_>, entrada: Forma) -> Result<(Capa, Forma), ErrorModelo> {
    let tipo = l.i32()?;
    match tipo {
        // LINEAR
        0 => {
            let activacion = Activacion::desde_codigo(l.i32()?)?;
            let n_ent = l.entero(1, "nEnt")?;
            let n_sal = l.entero(1, "nSal")?;
            if entrada != Forma::Plana(n_ent) {
                return error(format!(
                    "LINEAR espera {n_ent} entradas planas y recibe {entrada:?}"
                ));
            }
            let pesos = l.floats(producto(&[n_ent, n_sal])?)?;
            let sesgo = l.floats(n_sal)?;
            let capa = Capa::Lineal {
                activacion,
                n_ent,
                n_sal,
                pesos,
                sesgo,
            };
            Ok((capa, Forma::Plana(n_sal)))
        }
        // CONV
        1 => {
            let activacion = Activacion::desde_codigo(l.i32()?)?;
            let canales_ent = l.entero(1, "canalesEnt")?;
            let alto_ent = l.entero(1, "altoEnt")?;
            let ancho_ent = l.entero(1, "anchoEnt")?;
            let salidas = l.entero(1, "salidas")?;
            let k = l.entero(1, "k")?;
            let paso = l.entero(1, "paso")?;
            let relleno = l.entero(0, "relleno")?;
            exigir_espacial(entrada, canales_ent, alto_ent, ancho_ent)?;
            // Con relleno >= k habría salidas que no miran ningún píxel; además permitiría que un archivo
            // corrupto pidiera mapas gigantes.
            if relleno >= k {
                return error(format!("relleno {relleno} no es menor que k {k}"));
            }
            let alto = salida_conv(alto_ent, k, paso, relleno)?;
            let ancho = salida_conv(ancho_ent, k, paso, relleno)?;
            let pesos = l.floats(producto(&[salidas, canales_ent, k, k])?)?;
            let sesgo = l.floats(salidas)?;
            let capa = Capa::Conv {
                activacion,
                canales_ent,
                salidas,
                k,
                paso,
                relleno,
                pesos,
                sesgo,
            };
            Ok((
                capa,
                Forma::Espacial {
                    canales: salidas,
                    alto,
                    ancho,
                },
            ))
        }
        // FLATTEN
        2 => match entrada {
            Forma::Espacial {
                canales,
                alto,
                ancho,
            } => Ok((
                Capa::Aplanar,
                Forma::Plana(producto(&[canales, alto, ancho])?),
            )),
            Forma::Plana(_) => error("FLATTEN sobre un tensor que ya es plano"),
        },
        // MAXPOOL
        3 => {
            let canales = l.entero(1, "canales")?;
            let alto_ent = l.entero(1, "altoEnt")?;
            let ancho_ent = l.entero(1, "anchoEnt")?;
            let k = l.entero(1, "k")?;
            let paso = l.entero(1, "paso")?;
            exigir_espacial(entrada, canales, alto_ent, ancho_ent)?;
            let alto = salida_conv(alto_ent, k, paso, 0)?;
            let ancho = salida_conv(ancho_ent, k, paso, 0)?;
            Ok((
                Capa::MaxPool { k, paso },
                Forma::Espacial {
                    canales,
                    alto,
                    ancho,
                },
            ))
        }
        otro => error(format!("tipo de capa desconocido {otro}")),
    }
}

fn exigir_espacial(
    forma: Forma,
    canales: usize,
    alto: usize,
    ancho: usize,
) -> Result<(), ErrorModelo> {
    let declarada = Forma::Espacial {
        canales,
        alto,
        ancho,
    };
    if forma != declarada {
        return error(format!(
            "la capa declara {declarada:?} y la anterior entrega {forma:?}"
        ));
    }
    Ok(())
}

/// `(entrada + 2·relleno − k) / paso + 1`, con error si el núcleo no cabe.
fn salida_conv(entrada: usize, k: usize, paso: usize, relleno: usize) -> Result<usize, ErrorModelo> {
    relleno
        .checked_mul(2)
        .and_then(|r| entrada.checked_add(r))
        .and_then(|e| e.checked_sub(k))
        .map(|d| d / paso + 1)
        .ok_or_else(|| {
            ErrorModelo(format!(
                "un núcleo de {k} no cabe en una entrada de {entrada}"
            ))
        })
}
