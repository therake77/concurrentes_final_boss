// Decodificación de las entradas del log tal como llegan en un EVENT (vista para clientes, maquina-estados.md §5),
// con las entradas del kit de maquina-estados.md §7 copiadas verbatim.

import test from 'node:test';
import assert from 'node:assert/strict';
import * as X from './ejemplos.mjs';
import * as E from '../js/entradas.js';
import * as M from '../js/mensajes.js';
import { Escritor, MalFormada, aHex, deHex } from '../js/trama.js';
import { sha256 } from '../js/sha256.js';

const utf8 = (s) => new TextEncoder().encode(s);

/** Un EVENT tal como lo manda el nodo: `u64 índice | bytes entrada`, dentro de una trama. */
function eventoDe(indice, entradaHex) {
  return new Escritor().u64(indice).bytes(deHex(entradaHex)).aBytes();
}

test('EVENT de una DETECTION real (kit #6): índice, instancia, cámara, hora, frame y caja', () => {
  const ev = M.evento(eventoDe(6, X.KIT_DETECTION_6));
  assert.equal(ev.indice, 6);
  const s = E.sobre(ev.entrada);
  assert.equal(s.tipo, E.TipoEntrada.DETECTION);
  assert.equal(s.origen, 'ms1-1733600000000');
  assert.equal(s.seq, 2);
  const d = E.deteccion(s.cuerpo);
  assert.equal(d.instancia, 1);
  assert.equal(d.camara, 1);
  assert.equal(d.horaMs, 0x0193a29e3ea0);
  assert.equal(d.versionModelo, 1);
  assert.equal(aHex(d.frame), aHex(sha256(utf8('frame1'))), 'el frame del kit es el SHA-256 de "frame1"');
  assert.equal(d.cajas.length, 1);
  assert.deepEqual({ ...d.cajas[0], similitud: Math.fround(d.cajas[0].similitud) }, {
    x: 100, y: 80, ancho: 64, alto: 64, persona: 1, similitud: Math.fround(0.83),
  });
  assert.equal(E.esSintetica(d), false);
  // recodificar el cuerpo da exactamente los mismos bytes
  assert.equal(aHex(E.codificarDeteccion(d)), aHex(s.cuerpo));
});

test('DETECTION del kit #17: rostro desconocido (persona 0), versión anterior del modelo', () => {
  const d = E.deteccion(E.sobre(deHex(X.KIT_DETECTION_17)).cuerpo);
  assert.equal(d.cajas[0].persona, 0);
  assert.equal(d.versionModelo, 1);
  assert.ok(Math.abs(d.cajas[0].similitud - 0.2) < 1e-6);
});

test('DETECTION sintética del banco de pruebas (kit #24): idInstancia 0, sin frame real', () => {
  const s = E.sobre(deHex(X.KIT_DETECTION_SINTETICA_24));
  assert.equal(s.origen, 'bench-1-1733600000000');
  const d = E.deteccion(s.cuerpo);
  assert.equal(d.instancia, 0);
  assert.equal(E.esSintetica(d), true);
  assert.equal(d.camara, 0);
  assert.equal(aHex(d.frame), '00'.repeat(32));
});

test('DETECTION: el número de cajas tiene que cuadrar con los bytes', () => {
  const s = E.sobre(deHex(X.KIT_DETECTION_6));
  assert.throws(() => E.deteccion(s.cuerpo.slice(0, s.cuerpo.length - 1)), MalFormada);
  assert.throws(() => E.deteccion(new Uint8Array([...s.cuerpo, 0])), MalFormada);
});

test('lápida: la vista para clientes manda sobre de tipo 0 para las entradas rechazadas', () => {
  const s = E.sobre(deHex('00 00 00 00 00 00 00 00 00 00 00'));
  assert.equal(s.tipo, E.TipoEntrada.LAPIDA);
  assert.equal(s.origen, '');
  assert.equal(s.seq, 0);
  assert.equal(s.cuerpo.length, 0);
});

test('CAMERA_ADD (kit #1), CAMERA_REMOVE (kit #22), PERSON_ADD (kit #5), MANUAL_ENTRY (kit #8)', () => {
  let s = E.sobre(deHex(X.KIT_CAMERA_ADD_1));
  assert.equal(s.tipo, E.TipoEntrada.CAMERA_ADD);
  assert.deepEqual(E.altaCamara(s.cuerpo), { id: 1, url: 'http://192.168.50.21:8080/video', nombre: 'Puerta' });
  s = E.sobre(deHex(X.KIT_CAMERA_REMOVE_22));
  assert.equal(s.tipo, E.TipoEntrada.CAMERA_REMOVE);
  assert.equal(E.bajaCamara(s.cuerpo), 1);
  s = E.sobre(deHex(X.KIT_PERSON_ADD_ANA_5));
  assert.equal(s.tipo, E.TipoEntrada.PERSON_ADD);
  assert.equal(E.nombrePersona(s.cuerpo), 'Ana');
  s = E.sobre(deHex(X.KIT_MANUAL_ENTRY_8));
  assert.equal(s.tipo, E.TipoEntrada.MANUAL_ENTRY);
  assert.equal(E.textoManual(s.cuerpo), 'Ingreso manual de prueba');
  assert.equal(s.origen, 'and-1a2b3c4d-1733600000000');
});

test('MODEL_ACTIVE (kit #3 detector, #4 embeddings, #16 embeddings con galería)', () => {
  assert.equal(E.tipoModelo(E.sobre(deHex(X.KIT_MODEL_ACTIVE_DETECTOR_3)).cuerpo), 1);
  assert.equal(E.tipoModelo(E.sobre(deHex(X.KIT_MODEL_ACTIVE_EMBEDDINGS_4)).cuerpo), 2);
  const s = E.sobre(deHex(X.KIT_MODEL_ACTIVE_GALERIA_16));
  assert.equal(s.tipo, E.TipoEntrada.MODEL_ACTIVE);
  assert.equal(E.tipoModelo(s.cuerpo), 2);
});

test('sobres ilegibles y tipos desconocidos (kit #19 y #21)', () => {
  assert.throws(() => E.sobre(deHex(X.KIT_ILEGIBLE_19)), MalFormada);
  const s = E.sobre(deHex(X.KIT_TIPO_DESCONOCIDO_21));
  assert.equal(s.tipo, 0x63);
});

test('codificadores de entradas para las pruebas: sobre + cuerpo reproducen el kit', () => {
  // CAMERA_ADD del kit #1: tipo 6, origen admin-1733600000000, seq 1
  const cuerpo = E.codificarAltaCamara(1, 'http://192.168.50.21:8080/video', 'Puerta');
  const entrada = E.codificarSobre(E.TipoEntrada.CAMERA_ADD, 'admin-1733600000000', 1, cuerpo);
  assert.equal(aHex(entrada), X.KIT_CAMERA_ADD_1.replace(/\s+/g, ''));
});
