// Cálculos puros de imagen y de presentación, sin DOM, para probarlos con `node --test`.

/**
 * Rectángulo del frame que se recorta para la miniatura de un rostro (D-14: los clientes recortan la miniatura).
 * Es un cuadrado centrado en la caja, de lado `max(ancho, alto) × (1 + 2·margen)`, que se desplaza para no salirse
 * del frame y, si no cabe, se reduce al lado menor del frame. Siempre devuelve enteros dentro de la imagen.
 *
 * @param {{x:number,y:number,ancho:number,alto:number}} caja en píxeles del frame
 * @returns {{sx:number,sy:number,lado:number}}
 */
export function rectMiniatura(caja, anchoImg, altoImg, margen = 0.25) {
  const maxLado = Math.min(anchoImg, altoImg);
  let lado = Math.round(Math.max(caja.ancho, caja.alto) * (1 + 2 * margen));
  lado = Math.max(1, Math.min(lado, maxLado));
  const cx = caja.x + caja.ancho / 2;
  const cy = caja.y + caja.alto / 2;
  let sx = Math.round(cx - lado / 2);
  let sy = Math.round(cy - lado / 2);
  sx = Math.max(0, Math.min(sx, anchoImg - lado));
  sy = Math.max(0, Math.min(sy, altoImg - lado));
  return { sx, sy, lado };
}

/**
 * Escala para mostrar una imagen de `ancho × alto` dentro de `maxAncho × maxAlto` sin agrandarla más de `maxZoom`
 * veces (el frame de una cámara mide 640×480 o menos, D-14, y se amplía para verlo).
 */
export function escalaAjustada(ancho, alto, maxAncho, maxAlto, maxZoom = 2) {
  if (ancho <= 0 || alto <= 0) return 1;
  return Math.min(maxAncho / ancho, maxAlto / alto, maxZoom);
}

/** Caja del frame llevada al lienzo con la escala dada (redondeada al píxel). */
export function cajaEnLienzo(caja, escala) {
  return {
    x: Math.round(caja.x * escala),
    y: Math.round(caja.y * escala),
    ancho: Math.round(caja.ancho * escala),
    alto: Math.round(caja.alto * escala),
  };
}

/** Caja recortada al frame (por si el detector devuelve una que se sale unos píxeles). */
export function recortarCaja(caja, anchoImg, altoImg) {
  const x = Math.max(0, Math.min(caja.x, anchoImg));
  const y = Math.max(0, Math.min(caja.y, altoImg));
  const x2 = Math.max(x, Math.min(caja.x + caja.ancho, anchoImg));
  const y2 = Math.max(y, Math.min(caja.y + caja.alto, altoImg));
  return { x, y, ancho: x2 - x, alto: y2 - y };
}

function dos(n) {
  return String(n).padStart(2, '0');
}

/**
 * Fecha y hora de la captura (`horaMs`, UTC) como `AAAA-MM-DD` y `HH:MM:SS.mmm`. Por omisión en la hora local del
 * navegador; con `utc = true`, en UTC (para las pruebas).
 */
export function fechaHora(horaMs, utc = false) {
  const d = new Date(horaMs);
  if (Number.isNaN(d.getTime())) return { fecha: '—', hora: '—' };
  if (utc) {
    return {
      fecha: `${d.getUTCFullYear()}-${dos(d.getUTCMonth() + 1)}-${dos(d.getUTCDate())}`,
      hora: `${dos(d.getUTCHours())}:${dos(d.getUTCMinutes())}:${dos(d.getUTCSeconds())}.${String(d.getUTCMilliseconds()).padStart(3, '0')}`,
    };
  }
  return {
    fecha: `${d.getFullYear()}-${dos(d.getMonth() + 1)}-${dos(d.getDate())}`,
    hora: `${dos(d.getHours())}:${dos(d.getMinutes())}:${dos(d.getSeconds())}.${String(d.getMilliseconds()).padStart(3, '0')}`,
  };
}
