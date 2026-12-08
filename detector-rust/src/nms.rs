//! Supresión de no máximos (`ALGORITMO.md` §5).

/// Ventana candidata, ya en píxeles del frame original y recortada a él.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Candidata {
    pub x: u32,
    pub y: u32,
    pub ancho: u32,
    pub alto: u32,
    pub puntuacion: f32,
}

/// Superposición (intersección sobre unión) de dos cajas enteras.
pub fn iou(a: &Candidata, b: &Candidata) -> f64 {
    let lado = |ia: u32, la: u32, ib: u32, lb: u32| -> f64 {
        let desde = u64::from(ia.max(ib));
        let hasta = (u64::from(ia) + u64::from(la)).min(u64::from(ib) + u64::from(lb));
        hasta.saturating_sub(desde) as f64
    };
    let comun = lado(a.x, a.ancho, b.x, b.ancho) * lado(a.y, a.alto, b.y, b.alto);
    let union = f64::from(a.ancho) * f64::from(a.alto) + f64::from(b.ancho) * f64::from(b.alto) - comun;
    if union > 0.0 {
        comun / union
    } else {
        0.0
    }
}

/// NMS voraz: recorre las candidatas de mayor a menor puntuación (los empates, en el orden en que se generaron)
/// y se queda con las que no superponen más de `umbral_iou` con ninguna ya aceptada. Se detiene al tener
/// `maximo`: las siguientes no pueden cambiar las ya aceptadas.
pub fn suprimir(mut candidatas: Vec<Candidata>, umbral_iou: f64, maximo: usize) -> Vec<Candidata> {
    // `sort_by` es estable: conserva el orden de generación entre puntuaciones iguales.
    candidatas.sort_by(|a, b| b.puntuacion.total_cmp(&a.puntuacion));
    let mut aceptadas: Vec<Candidata> = Vec::new();
    for c in &candidatas {
        if aceptadas.len() >= maximo {
            break;
        }
        if aceptadas.iter().all(|a| iou(a, c) <= umbral_iou) {
            aceptadas.push(*c);
        }
    }
    aceptadas
}
