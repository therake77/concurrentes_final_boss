// Lectura de frames del almacén (FILE_GET) con failover entre instancias, verificación de SHA-256 y caché LRU.

import test from 'node:test';
import assert from 'node:assert/strict';
import { CanalArchivos, CacheLRU, NoEncontrado, ErrorIntegridad } from '../js/archivos.js';
import { aHex } from '../js/trama.js';
import { sha256 } from '../js/sha256.js';
import { ClusterFalso } from './falsos.mjs';

const utf8 = (s) => new TextEncoder().encode(s);

function canal(c, preferido = 1) {
  return new CanalArchivos({ fabrica: c.fabrica, nodos: () => c.ids, preferido: () => preferido, plazoMs: 300 });
}

test('obtener trae el frame por su SHA-256 por el puerto de archivos', async () => {
  const c = new ClusterFalso();
  const datos = utf8('JPEG de prueba '.repeat(1000));
  const id = c.poner(datos);
  const ch = canal(c);
  const r = await ch.obtener(id);
  assert.equal(aHex(r), aHex(datos));
  assert.ok(c.peticiones.some((p) => p.puerto === 'archivos' && p.nodo === 1), 'usó el puerto de archivos del nodo preferido');
  ch.cerrar();
});

test('varias peticiones en paralelo comparten el túnel y respetan maxEnVuelo', async () => {
  const c = new ClusterFalso();
  const ids = Array.from({ length: 12 }, (_, i) => c.poner(utf8('frame ' + i)));
  const ch = canal(c);
  const todos = await Promise.all(ids.map((id) => ch.obtener(id)));
  assert.deepEqual(todos.map((d) => new TextDecoder().decode(d)), ids.map((_, i) => 'frame ' + i));
  assert.equal(c.nodo(1).tuneles.size, 1, 'un solo túnel de archivos');
  ch.cerrar();
});

test('ERROR 10: ningún nodo tiene el trozo -> NoEncontrado, sin probar los demás', async () => {
  const c = new ClusterFalso();
  const ch = canal(c);
  await assert.rejects(ch.obtener('ab'.repeat(32)), NoEncontrado);
  assert.equal(c.peticiones.filter((p) => p.nodo !== 1).length, 0);
  ch.cerrar();
});

test('failover del canal: la instancia preferida cae y se lee por otra', async () => {
  const c = new ClusterFalso();
  const id = c.poner(utf8('uno'));
  const ch = canal(c);
  assert.equal(new TextDecoder().decode(await ch.obtener(id)), 'uno');
  c.nodo(1).matar();
  const id2 = c.poner(utf8('dos'));
  assert.equal(new TextDecoder().decode(await ch.obtener(id2)), 'dos');
  assert.ok(c.peticiones.some((p) => p.puerto === 'archivos' && p.nodo === 2));
  ch.cerrar();
});

test('una instancia que no responde: el plazo vence y se prueba otra', async () => {
  const c = new ClusterFalso();
  const id = c.poner(utf8('tres'));
  c.nodo(1).congelado = true;
  const ch = canal(c);
  assert.equal(new TextDecoder().decode(await ch.obtener(id)), 'tres');
  ch.cerrar();
});

test('datos que no coinciden con el SHA-256 pedido se rechazan', async () => {
  const c = new ClusterFalso();
  const id = c.poner(utf8('cuatro'));
  c.corromper = true;
  const ch = canal(c);
  await assert.rejects(ch.obtener(id), ErrorIntegridad);
  ch.cerrar();
});

test('todas las instancias caídas: falla con el último error', async () => {
  const c = new ClusterFalso([1, 2]);
  for (const n of c.nodos.values()) n.matar();
  const ch = canal(c);
  await assert.rejects(ch.obtener('ab'.repeat(32)));
  ch.cerrar();
});

test('CacheLRU: expulsa lo menos usado por cantidad y por bytes', () => {
  const k = new CacheLRU(3, 1000);
  k.set('a', new Uint8Array(10));
  k.set('b', new Uint8Array(10));
  k.set('c', new Uint8Array(10));
  k.get('a'); // a pasa a ser el más reciente
  k.set('d', new Uint8Array(10));
  assert.deepEqual([k.has('a'), k.has('b'), k.has('c'), k.has('d')], [true, false, true, true]);
  assert.equal(k.size, 3);

  const m = new CacheLRU(100, 100);
  m.set('x', new Uint8Array(60));
  m.set('y', new Uint8Array(60));
  assert.equal(m.has('x'), false);
  assert.equal(m.has('y'), true);
  assert.equal(m.bytes, 60);
  m.set('y', new Uint8Array(30)); // reemplazar descuenta lo anterior
  assert.equal(m.bytes, 30);
  m.set('z', new Uint8Array(500)); // uno solo, aunque sea mayor que el tope, se conserva
  assert.equal(m.size, 1);
});
