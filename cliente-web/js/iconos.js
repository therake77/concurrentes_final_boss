// Íconos SVG en línea para lo que se arma desde JavaScript (los de la barra y los diálogos están en index.html).
// Trazos de Material Symbols copiados a mano: no se carga nada de internet. Pintan con currentColor.

const TRAZOS = {
  check_circle: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm-2 15-5-5 1.41-1.41L10 14.17l7.59-7.59L19 8l-9 9z',
  videocam: 'M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z',
};

const SVG = 'http://www.w3.org/2000/svg';

/** `<svg class="icono">` decorativo (aria-hidden) con el trazo de `nombre`. */
export function icono(nombre) {
  const svg = document.createElementNS(SVG, 'svg');
  svg.setAttribute('class', 'icono');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  svg.setAttribute('focusable', 'false');
  const path = document.createElementNS(SVG, 'path');
  path.setAttribute('d', TRAZOS[nombre]);
  svg.appendChild(path);
  return svg;
}
