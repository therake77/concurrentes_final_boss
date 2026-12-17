// Sobre y cuerpos de las entradas del log que el cliente lee (docs/maquina-estados.md §1, §2 y §5). La vista para
// clientes cambia cada entrada rechazada por una lápida de tipo 0, que se ignora.

import { Escritor, Lector, MalFormada } from './trama.js';

export const TipoEntrada = Object.freeze({
  LAPIDA: 0,
  DETECTION: 1,
  MANUAL_ENTRY: 2,
  PERSON_ADD: 3,
  MODEL_ACTIVE: 5,
  CAMERA_ADD: 6,
  CAMERA_REMOVE: 7,
});

/** `u8 tipoEntrada | str origen | u64 seq | cuerpo` (el cuerpo ocupa el resto, sin largo). */
export function sobre(entrada) {
  const l = new Lector(entrada);
  const tipo = l.u8();
  const origen = l.str();
  const seq = l.u64();
  return { tipo, origen, seq, cuerpo: l.crudo(l.restante()) };
}

export function codificarSobre(tipo, origen, seq, cuerpo) {
  return new Escritor().u8(tipo).str(origen).u64(seq).crudo(cuerpo).aBytes();
}

/**
 * `DETECTION`: u8 idInstancia, u16 cámara, u64 horaMs, u32 versiónModelo, sha frame, u16 n,
 * n × (u16 x, u16 y, u16 ancho, u16 alto, u32 personaId, f32 similitud). `personaId` 0 es «desconocido».
 */
export function deteccion(cuerpo) {
  const l = new Lector(cuerpo);
  const d = {
    instancia: l.u8(),
    camara: l.u16(),
    horaMs: l.u64(),
    versionModelo: l.u32(),
    frame: l.sha(),
    cajas: [],
  };
  const n = l.u16();
  if (n * 16 !== l.restante()) throw new MalFormada(`DETECTION con ${n} cajas y ${l.restante()} bytes`);
  for (let i = 0; i < n; i++) {
    d.cajas.push({ x: l.u16(), y: l.u16(), ancho: l.u16(), alto: l.u16(), persona: l.u32(), similitud: l.f32() });
  }
  l.fin();
  return d;
}

/** Transacción del banco de pruebas (D-20): no viene de ninguna cámara y no tiene frame. */
export function esSintetica(d) {
  return d.instancia === 0;
}

export function codificarDeteccion(d) {
  const e = new Escritor().u8(d.instancia).u16(d.camara).u64(d.horaMs).u32(d.versionModelo).bytes(d.frame).u16(d.cajas.length);
  for (const c of d.cajas) e.u16(c.x).u16(c.y).u16(c.ancho).u16(c.alto).u32(c.persona).f32(c.similitud);
  return e.aBytes();
}

/** Nombre de un `PERSON_ADD`; el id lo asigna la máquina de estados (cantidad de personas + 1). */
export function nombrePersona(cuerpo) {
  return new Lector(cuerpo).str();
}

/** `CAMERA_ADD`: u16 cámara, str url, str nombre. */
export function altaCamara(cuerpo) {
  const l = new Lector(cuerpo);
  const c = { id: l.u16(), url: l.str(), nombre: l.str() };
  l.fin();
  return c;
}

export function codificarAltaCamara(id, url, nombre) {
  return new Escritor().u16(id).str(url).str(nombre).aBytes();
}

/** `CAMERA_REMOVE`: u16 cámara. */
export function bajaCamara(cuerpo) {
  const l = new Lector(cuerpo);
  const id = l.u16();
  l.fin();
  return id;
}

export function codificarBajaCamara(id) {
  return new Escritor().u16(id).aBytes();
}

/** Tipo de modelo de un `MODEL_ACTIVE` (1 detector, 2 embeddings). */
export function tipoModelo(cuerpo) {
  return new Lector(cuerpo).u8();
}

/** `MANUAL_ENTRY`: str texto. */
export function textoManual(cuerpo) {
  const l = new Lector(cuerpo);
  const t = l.str();
  l.fin();
  return t;
}

export function codificarManual(texto) {
  return new Escritor().str(texto).aBytes();
}
