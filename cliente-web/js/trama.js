// Tramas y primitivas del protocolo (docs/interfaces.md §1). Módulo ES sin dependencias del navegador ni de Node:
// solo Uint8Array, DataView, TextEncoder y TextDecoder, que existen en los dos.
//
// Enteros sin signo y big-endian. `str` = u16 largo + UTF-8. `bytes` = u32 largo + datos. Un u64 se maneja como
// Number (los índices, reqId y horas en ms caben de sobra en 2^53); si uno no cabe, la carga se rechaza.

export const MAX_CARGA = 1048576; // 1 MiB
export const MAX_LARGO_TRAMA = MAX_CARGA + 1; // tipo + carga

const CODIFICADOR = new TextEncoder();
const DECODIFICADOR = new TextDecoder('utf-8', { fatal: true });

/** Carga que no se puede decodificar (faltan o sobran bytes, UTF-8 inválido, u64 fuera de rango). */
export class MalFormada extends Error {
  constructor(mensaje) {
    super(mensaje);
    this.name = 'MalFormada';
  }
}

export function aHex(bytes) {
  let s = '';
  for (let i = 0; i < bytes.length; i++) s += bytes[i].toString(16).padStart(2, '0');
  return s;
}

/** Acepta hexadecimal con o sin espacios; devuelve Uint8Array. */
export function deHex(texto) {
  const limpio = texto.replace(/\s+/g, '');
  if (limpio.length % 2 !== 0 || /[^0-9a-fA-F]/.test(limpio)) throw new MalFormada('hexadecimal inválido');
  const out = new Uint8Array(limpio.length / 2);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(limpio.substr(i * 2, 2), 16);
  return out;
}

export function concatenar(partes) {
  let total = 0;
  for (const p of partes) total += p.length;
  const out = new Uint8Array(total);
  let pos = 0;
  for (const p of partes) {
    out.set(p, pos);
    pos += p.length;
  }
  return out;
}

export function iguales(a, b) {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

/** Arma una carga campo a campo. */
export class Escritor {
  constructor() {
    this.partes = [];
  }

  _num(n, bytes, setter) {
    const b = new Uint8Array(bytes);
    setter(new DataView(b.buffer), n);
    this.partes.push(b);
    return this;
  }

  u8(n) {
    return this._num(n, 1, (d, v) => d.setUint8(0, v));
  }

  u16(n) {
    return this._num(n, 2, (d, v) => d.setUint16(0, v));
  }

  u32(n) {
    return this._num(n, 4, (d, v) => d.setUint32(0, v));
  }

  /** Number (entero, 0 a 2^53-1) o BigInt. */
  u64(n) {
    const v = typeof n === 'bigint' ? n : BigInt(n);
    if (v < 0n || v > 0xffffffffffffffffn) throw new RangeError('u64 fuera de rango');
    return this._num(v, 8, (d, x) => d.setBigUint64(0, x));
  }

  f32(n) {
    return this._num(n, 4, (d, v) => d.setFloat32(0, v));
  }

  str(s) {
    const b = CODIFICADOR.encode(s);
    if (b.length > 0xffff) throw new RangeError('str de más de 65535 bytes');
    this.u16(b.length);
    this.partes.push(b);
    return this;
  }

  bytes(b) {
    this.u32(b.length);
    this.partes.push(b);
    return this;
  }

  crudo(b) {
    this.partes.push(b);
    return this;
  }

  aBytes() {
    return concatenar(this.partes);
  }
}

/** Lee una carga campo a campo; cualquier falta de bytes lanza {@link MalFormada}. */
export class Lector {
  constructor(bytes, desde = 0) {
    this.b = bytes;
    this.v = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    this.pos = desde;
  }

  restante() {
    return this.b.length - this.pos;
  }

  _hay(n) {
    if (n < 0 || this.restante() < n) throw new MalFormada(`faltan bytes: se piden ${n} y quedan ${this.restante()}`);
  }

  u8() {
    this._hay(1);
    return this.v.getUint8(this.pos++);
  }

  u16() {
    this._hay(2);
    const x = this.v.getUint16(this.pos);
    this.pos += 2;
    return x;
  }

  u32() {
    this._hay(4);
    const x = this.v.getUint32(this.pos);
    this.pos += 4;
    return x;
  }

  u64() {
    this._hay(8);
    const x = this.v.getBigUint64(this.pos);
    this.pos += 8;
    if (x > BigInt(Number.MAX_SAFE_INTEGER)) throw new MalFormada('u64 mayor que 2^53-1');
    return Number(x);
  }

  f32() {
    this._hay(4);
    const x = this.v.getFloat32(this.pos);
    this.pos += 4;
    return x;
  }

  str() {
    const n = this.u16();
    this._hay(n);
    let s;
    try {
      s = DECODIFICADOR.decode(this.b.subarray(this.pos, this.pos + n));
    } catch (e) {
      throw new MalFormada('UTF-8 inválido');
    }
    this.pos += n;
    return s;
  }

  bytes() {
    const n = this.u32();
    return this.crudo(n);
  }

  /** `n` bytes sin prefijo de largo (copia propia: no depende del búfer de origen). */
  crudo(n) {
    this._hay(n);
    const out = this.b.slice(this.pos, this.pos + n);
    this.pos += n;
    return out;
  }

  /** `sha`: `bytes` de exactamente 32 B. */
  sha() {
    const b = this.bytes();
    if (b.length !== 32) throw new MalFormada(`sha de ${b.length} bytes`);
    return b;
  }

  fin() {
    if (this.restante() !== 0) throw new MalFormada(`sobran ${this.restante()} bytes`);
  }
}

/** Trama completa: `u32 largo | u8 tipo | carga`. */
export function codificarTrama(tipo, carga = new Uint8Array(0)) {
  if (carga.length > MAX_CARGA) throw new RangeError('carga de más de 1 MiB');
  const out = new Uint8Array(5 + carga.length);
  new DataView(out.buffer).setUint32(0, carga.length + 1);
  out[4] = tipo;
  out.set(carga, 5);
  return out;
}

/**
 * Corta un flujo de bytes en tramas. `empujar` recibe trozos de cualquier tamaño y devuelve las tramas completas
 * `{tipo, carga}`. Un largo de 0 o mayor que 1 MiB + 1 lanza {@link MalFormada} (el protocolo cierra la conexión).
 */
export class Acumulador {
  constructor() {
    this.buf = new Uint8Array(0);
  }

  empujar(trozo) {
    this.buf = this.buf.length === 0 ? trozo : concatenar([this.buf, trozo]);
    const tramas = [];
    let pos = 0;
    const v = new DataView(this.buf.buffer, this.buf.byteOffset, this.buf.byteLength);
    while (this.buf.length - pos >= 4) {
      const largo = v.getUint32(pos);
      if (largo < 1 || largo > MAX_LARGO_TRAMA) throw new MalFormada(`largo de trama inválido: ${largo}`);
      if (this.buf.length - pos < 4 + largo) break;
      tramas.push({ tipo: this.buf[pos + 4], carga: this.buf.slice(pos + 5, pos + 4 + largo) });
      pos += 4 + largo;
    }
    this.buf = pos === 0 ? this.buf : this.buf.slice(pos);
    return tramas;
  }
}
