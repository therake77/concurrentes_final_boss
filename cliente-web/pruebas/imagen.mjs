// Genera imágenes PNG de prueba solo con la biblioteca estándar de Node (node:zlib). Sirve para la demostración sin
// cámaras (nodo-demo.mjs) y para la prueba de integración. El navegador decodifica el frame por su contenido, así
// que un PNG vale como frame de prueba; en el sistema real el frame es un JPEG de la cámara (D-14).

import { deflateSync } from 'node:zlib';

const TABLA_CRC = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c >>> 0;
  }
  return t;
})();

function crc32(bytes) {
  let c = 0xffffffff;
  for (const b of bytes) c = TABLA_CRC[(c ^ b) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

function trozo(tipo, datos) {
  const t = Buffer.from(tipo, 'ascii');
  const largo = Buffer.alloc(4);
  largo.writeUInt32BE(datos.length);
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(Buffer.concat([t, datos])));
  return Buffer.concat([largo, t, datos, crc]);
}

/**
 * PNG RGB de `ancho × alto`. `pixel(x, y)` devuelve [r, g, b].
 * @returns {Uint8Array}
 */
export function crearPng(ancho, alto, pixel) {
  const fila = 1 + ancho * 3;
  const crudo = Buffer.alloc(fila * alto);
  for (let y = 0; y < alto; y++) {
    crudo[y * fila] = 0; // filtro "ninguno"
    for (let x = 0; x < ancho; x++) {
      const [r, g, b] = pixel(x, y);
      const o = y * fila + 1 + x * 3;
      crudo[o] = r;
      crudo[o + 1] = g;
      crudo[o + 2] = b;
    }
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(ancho, 0);
  ihdr.writeUInt32BE(alto, 4);
  ihdr[8] = 8; // profundidad
  ihdr[9] = 2; // RGB
  return new Uint8Array(
    Buffer.concat([
      Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
      trozo('IHDR', ihdr),
      trozo('IDAT', deflateSync(crudo)),
      trozo('IEND', Buffer.alloc(0)),
    ])
  );
}

/**
 * Frame de "cámara" sintético: fondo con degradado y rostros dibujados como óvalos de color con ojos y boca.
 * `rostros` = [{x, y, ancho, alto, tono}] en píxeles del frame.
 */
export function frameDePrueba(ancho, alto, rostros, semilla = 0) {
  return crearPng(ancho, alto, (x, y) => {
    let r = 40 + ((x * 60) / ancho) + semilla * 7 % 50;
    let g = 50 + ((y * 70) / alto);
    let b = 80 + (((x + y) * 40) / (ancho + alto));
    for (const f of rostros) {
      const cx = f.x + f.ancho / 2;
      const cy = f.y + f.alto / 2;
      const dx = (x - cx) / (f.ancho / 2);
      const dy = (y - cy) / (f.alto / 2);
      if (dx * dx + dy * dy <= 1) {
        [r, g, b] = f.tono || [224, 172, 140];
        // ojos y boca
        const ojo = (ex) => {
          const ox = (x - (cx + ex * f.ancho)) / (f.ancho * 0.07);
          const oy = (y - (cy - f.alto * 0.12)) / (f.alto * 0.07);
          return ox * ox + oy * oy <= 1;
        };
        if (ojo(-0.2) || ojo(0.2)) [r, g, b] = [30, 30, 40];
        const bx = (x - cx) / (f.ancho * 0.22);
        const by = (y - (cy + f.alto * 0.25)) / (f.alto * 0.04);
        if (bx * bx + by * by <= 1) [r, g, b] = [150, 50, 60];
      }
    }
    return [Math.min(255, r) | 0, Math.min(255, g) | 0, Math.min(255, b) | 0];
  });
}
