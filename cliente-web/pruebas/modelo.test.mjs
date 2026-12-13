// ModeloVigilante: filas por rostro, nombres, cota de memoria, dedupe por índice y brecha (D-30).

import test from 'node:test';
import assert from 'node:assert/strict';
import * as X from './ejemplos.mjs';
import * as E from '../js/entradas.js';
import { ModeloVigilante, Brecha } from '../js/modelo.js';
import { deHex } from '../js/trama.js';

const vacio = { indice: 0, versionEmbeddings: 0, versionDetector: 0, personas: new Map(), camaras: [] };
const hex = (h) => deHex(h);

function deteccion({ camara = 1, hora = 1733600000000, cajas, instancia = 1 }) {
  const cuerpo = E.codificarDeteccion({
    instancia,
    camara,
    horaMs: hora,
    versionModelo: 1,
    frame: new Uint8Array(32).fill(7),
    cajas: cajas.map((p) => ({ x: 10, y: 10, ancho: 40, alto: 40, persona: p, similitud: 0.5 })),
  });
  return E.codificarSobre(E.TipoEntrada.DETECTION, 'ms1-1', 1, cuerpo);
}

test('el kit en orden: cámara, persona, detección con nombre y detección desconocida', () => {
  const m = new ModeloVigilante();
  m.iniciar(vacio, 0, 'c1');
  assert.equal(m.aplicar(1, hex(X.KIT_CAMERA_ADD_1)), true);
  assert.equal(m.aplicar(2, hex(X.KIT_PERSON_ADD_ANA_5)), true);
  assert.equal(m.aplicar(3, hex(X.KIT_DETECTION_6)), true);
  assert.equal(m.aplicar(4, hex(X.KIT_DETECTION_17)), true);
  assert.equal(m.filas.length, 2);
  // más reciente primero
  const [reciente, antigua] = m.filas;
  assert.equal(reciente.indice, 4);
  assert.equal(reciente.nombre, null); // desconocido
  assert.equal(reciente.camara, 'Puerta');
  assert.equal(antigua.indice, 3);
  assert.equal(antigua.nombre, 'Ana');
  assert.equal(antigua.camara, 'Puerta');
  assert.equal(antigua.deteccion.horaMs, 0x0193a29e3ea0);
  assert.deepEqual([m.personas.get(1), m.camaras.get(1)], ['Ana', 'Puerta']);
});

test('una fila por rostro: la caja 0 queda arriba de la caja 1 de la misma detección', () => {
  const m = new ModeloVigilante();
  m.iniciar(vacio, 0, 'c1');
  m.aplicar(1, deteccion({ cajas: [0, 0, 0] }));
  assert.deepEqual(m.filas.map((f) => f.clave), ['1.0', '1.1', '1.2']);
  m.aplicar(2, deteccion({ cajas: [0] }));
  assert.deepEqual(m.filas.map((f) => f.clave), ['2.0', '1.0', '1.1', '1.2']);
});

test('dedupe por índice: reenviar una entrada ya aplicada no repite la fila', () => {
  const m = new ModeloVigilante();
  m.iniciar(vacio, 0, 'c1');
  const e = deteccion({ cajas: [0] });
  assert.equal(m.aplicar(1, e), true);
  assert.equal(m.aplicar(1, e), false);
  assert.equal(m.aplicar(1, e), false);
  assert.equal(m.filas.length, 1);
  assert.equal(m.ultimo, 1);
});

test('un salto de índice lanza Brecha y no cambia el estado', () => {
  const m = new ModeloVigilante();
  m.iniciar(vacio, 0, 'c1');
  m.aplicar(1, deteccion({ cajas: [0] }));
  assert.throws(() => m.aplicar(3, deteccion({ cajas: [0] })), Brecha);
  assert.equal(m.ultimo, 1);
  assert.equal(m.filas.length, 1);
  m.aplicar(2, deteccion({ cajas: [0] })); // tras reconectar llega el que faltaba
  assert.equal(m.filas.length, 2);
});

test('sin iniciar, el modelo ignora entradas', () => {
  const m = new ModeloVigilante();
  assert.equal(m.aplicar(1, deteccion({ cajas: [0] })), false);
  assert.equal(m.filas.length, 0);
});

test('las sintéticas del banco de pruebas se cuentan y no dan fila', () => {
  const m = new ModeloVigilante();
  m.iniciar(vacio, 0, 'c1');
  m.aplicar(1, hex(X.KIT_DETECTION_SINTETICA_24));
  assert.equal(m.filas.length, 0);
  assert.equal(m.sinteticas, 1);
  assert.equal(m.ultimo, 1);
});

test('memoria acotada: solo se conservan maxFilas y las descartadas se informan', () => {
  const m = new ModeloVigilante({ maxFilas: 3, maxManuales: 2 });
  const descartadas = [];
  m.oyente = (c) => descartadas.push(...c.descartadas.map((f) => f.clave));
  m.iniciar(vacio, 0, 'c1');
  for (let i = 1; i <= 6; i++) m.aplicar(i, deteccion({ cajas: [0] }));
  assert.deepEqual(m.filas.map((f) => f.indice), [6, 5, 4]);
  assert.deepEqual(descartadas.sort(), ['1.0', '2.0', '3.0']);
  for (let i = 7; i <= 9; i++) m.aplicar(i, hex(X.KIT_MANUAL_ENTRY_8));
  assert.equal(m.manuales.length, 2);
  assert.equal(m.manuales[0].indice, 9);
});

test('MANUAL_ENTRY va a su lista, no a la tabla de detecciones', () => {
  const m = new ModeloVigilante();
  m.iniciar(vacio, 0, 'c1');
  m.aplicar(1, hex(X.KIT_MANUAL_ENTRY_8));
  assert.equal(m.filas.length, 0);
  assert.deepEqual(m.manuales.map((r) => [r.indice, r.texto]), [[1, 'Ingreso manual de prueba']]);
});

test('lápidas, tipos desconocidos y entradas ilegibles avanzan el índice sin dar filas', () => {
  const m = new ModeloVigilante();
  m.iniciar(vacio, 0, 'c1');
  m.aplicar(1, hex('00 00 00 00 00 00 00 00 00 00 00'));
  m.aplicar(2, hex(X.KIT_TIPO_DESCONOCIDO_21));
  m.aplicar(3, hex(X.KIT_ILEGIBLE_19));
  m.aplicar(4, hex(X.KIT_DETECTION_6));
  assert.equal(m.ultimo, 4);
  assert.equal(m.filas.length, 1);
  assert.equal(m.filas[0].nombre, 'persona 1'); // el catálogo no la conoce: se muestra el id
});

test('catálogo al índice i: las entradas del historial anteriores a i no cambian personas ni cámaras', () => {
  const m = new ModeloVigilante();
  const catalogo = {
    indice: 10,
    versionEmbeddings: 2,
    versionDetector: 1,
    personas: new Map([[1, 'Ana']]),
    camaras: [{ id: 1, nombre: 'Puerta', url: 'http://x/video' }],
  };
  m.iniciar(catalogo, 0, 'c1');
  m.aplicar(1, hex(X.KIT_CAMERA_ADD_1));
  m.aplicar(2, hex(X.KIT_PERSON_ADD_ANA_5)); // ya está en el catálogo: no se vuelve a sumar
  m.aplicar(3, hex(X.KIT_MODEL_ACTIVE_DETECTOR_3));
  assert.equal(m.personas.size, 1);
  assert.equal(m.versionDetector, 1);
  assert.equal(m.versionEmbeddings, 2);
  for (let i = 4; i <= 10; i++) m.aplicar(i, hex('00 00 00 00 00 00 00 00 00 00 00'));
  // posteriores al catálogo sí actualizan
  m.aplicar(11, hex(X.KIT_MODEL_ACTIVE_DETECTOR_3));
  assert.equal(m.versionDetector, 2);
  m.aplicar(12, hex(X.KIT_CAMERA_REMOVE_22));
  assert.equal(m.camaras.size, 0);
  m.aplicar(13, hex(X.KIT_PERSON_ADD_ANA_5));
  assert.equal(m.personas.get(2), 'Ana');
});

test('el nombre de una cámara ya retirada en filas viejas sale del historial (CAMERA_ADD visto)', () => {
  const m = new ModeloVigilante();
  const catalogo = { ...vacio, indice: 5 }; // el catálogo no tiene la cámara 1: ya se retiró
  m.iniciar(catalogo, 0, 'c1');
  m.aplicar(1, hex(X.KIT_CAMERA_ADD_1));
  m.aplicar(2, hex(X.KIT_DETECTION_6));
  assert.equal(m.filas[0].camara, 'Puerta');
  m.aplicar(3, deteccion({ camara: 9, cajas: [0] }));
  assert.equal(m.filas[0].camara, 'cámara 9');
});

test('iniciar y reiniciar vacían el modelo y avisan para que la interfaz limpie la tabla', () => {
  const m = new ModeloVigilante();
  const avisos = [];
  m.oyente = (c) => avisos.push(c);
  m.iniciar(vacio, 0, 'c1');
  m.aplicar(1, deteccion({ cajas: [0] }));
  m.reiniciar();
  assert.equal(m.filas.length, 0);
  assert.equal(m.iniciado, false);
  assert.equal(avisos.at(-1).reinicio, true);
  assert.equal(avisos.at(-1).descartadas.length, 1);
});
