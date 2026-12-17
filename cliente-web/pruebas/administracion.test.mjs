// Administrador (cámaras y modelos) contra el clúster falso: codificación con los ejemplos de los contratos,
// REDIRECT, ERROR 5 con reintento sin duplicar, errores definitivos sin reintento, instancia caída y validaciones.

import test from 'node:test';
import assert from 'node:assert/strict';
import * as E from '../js/entradas.js';
import { Tipos, ErrorRemoto, modelActivate, modelActivateOk } from '../js/mensajes.js';
import { codificarTrama, deHex, aHex, Lector } from '../js/trama.js';
import { sha256 } from '../js/sha256.js';
import { ModeloVigilante } from '../js/modelo.js';
import { Administrador, TipoModelo, validarCamara, siguienteCamaraLibre, cabeceraCubw, explicarError } from '../js/administracion.js';
import { ClusterFalso } from './falsos.mjs';
import * as X from './ejemplos.mjs';

function montar(cluster, preferido = 1) {
  return new Administrador({
    fabrica: cluster.fabrica,
    nodos: () => cluster.ids,
    preferido: () => preferido,
    idCliente: 'web-0a1b2c3d',
    plazoMs: 2000,
    plazoModeloMs: 2000,
    pausaMs: 5,
  });
}

const enviados = (c, tipo) => c.peticiones.filter((p) => p.tipo === tipo);

test('MODEL_ACTIVATE y MODEL_ACTIVATE_OK coinciden con los ejemplos de interfaces.md §2.7', () => {
  const sha = sha256(new TextEncoder().encode('emb2'));
  assert.equal(aHex(codificarTrama(Tipos.MODEL_ACTIVATE, modelActivate(4, TipoModelo.EMBEDDINGS, sha))), aHex(deHex(X.MODEL_ACTIVATE)));
  const ok = deHex(X.MODEL_ACTIVATE_OK);
  assert.deepEqual(modelActivateOk(ok.subarray(5)), { reqId: 4, indice: 44, version: 2 });
});

test('CAMERA_ADD y CAMERA_REMOVE coinciden con el kit de maquina-estados.md', () => {
  const kitAdd = deHex(X.KIT_CAMERA_ADD_1);
  const s = E.sobre(kitAdd);
  const c = E.altaCamara(s.cuerpo);
  assert.equal(aHex(E.codificarSobre(6, s.origen, s.seq, E.codificarAltaCamara(c.id, c.url, c.nombre))), aHex(kitAdd));
  assert.equal(
    aHex(E.codificarSobre(7, 'admin-1733600000000', 4, E.codificarBajaCamara(1))),
    aHex(deHex(X.KIT_CAMERA_REMOVE_22))
  );
});

test('registrar y quitar una cámara: una entrada cada una, con origen del cliente y seq creciente', async () => {
  const c = new ClusterFalso();
  const a = montar(c);
  assert.equal(await a.agregarCamara(3, 'Puerta', 'http://192.168.50.21:8081/video'), 1);
  assert.equal(await a.quitarCamara(3), 2);
  const s1 = E.sobre(c.log[0]);
  const s2 = E.sobre(c.log[1]);
  assert.equal(s1.tipo, E.TipoEntrada.CAMERA_ADD);
  assert.match(s1.origen, /^web-0a1b2c3d-\d+$/);
  assert.equal(s1.seq, 1);
  assert.deepEqual(E.altaCamara(s1.cuerpo), { id: 3, url: 'http://192.168.50.21:8081/video', nombre: 'Puerta' });
  assert.equal(s2.tipo, E.TipoEntrada.CAMERA_REMOVE);
  assert.equal(s2.origen, s1.origen);
  assert.equal(s2.seq, 2);
});

test('sigue el REDIRECT hacia el líder', async () => {
  const c = new ClusterFalso();
  c.lider = 3;
  const a = montar(c, 1);
  assert.equal(await a.agregarCamara(1, 'Patio', 'http://10.0.0.5:8081/video'), 1);
  assert.deepEqual(enviados(c, Tipos.SUBMIT).map((p) => p.nodo), [1, 3]);
});

test('ERROR 5 se reintenta en otra instancia con la misma entrada, que queda una sola vez', async () => {
  const c = new ClusterFalso();
  c.sinQuorum = 2;
  const a = montar(c, 1);
  assert.equal(await a.agregarCamara(1, 'Patio', 'http://10.0.0.5:8081/video'), 1);
  assert.deepEqual(enviados(c, Tipos.SUBMIT).map((p) => p.nodo), [1, 2, 3]);
  assert.equal(c.log.length, 1);
});

test('instancia caída: pasa a la siguiente', async () => {
  const c = new ClusterFalso();
  c.nodo(1).matar();
  const a = montar(c, 1);
  assert.equal(await a.agregarCamara(1, 'Patio', 'http://10.0.0.5:8081/video'), 1);
  assert.deepEqual(enviados(c, Tipos.SUBMIT).map((p) => p.nodo), [2]);
});

test('cámara repetida (32) e inexistente (33): error definitivo, sin reintentar en otras instancias', async () => {
  const c = new ClusterFalso();
  const a = montar(c);
  await a.agregarCamara(1, 'Patio', 'http://10.0.0.5:8081/video');
  await assert.rejects(a.agregarCamara(1, 'Otra', 'http://10.0.0.6:8081/video'), (e) => e instanceof ErrorRemoto && e.codigo === 32);
  await assert.rejects(a.quitarCamara(9), (e) => e instanceof ErrorRemoto && e.codigo === 33);
  assert.equal(enviados(c, Tipos.SUBMIT).length, 3);
  assert.equal(c.log.length, 1);
});

test('activar un modelo: ERROR 10 si no está importado; si lo está, devuelve la versión nueva', async () => {
  const c = new ClusterFalso();
  const a = montar(c);
  const sha = sha256(new TextEncoder().encode('emb-5000'));
  await assert.rejects(a.activarModelo(TipoModelo.EMBEDDINGS, sha), (e) => e instanceof ErrorRemoto && e.codigo === 10);
  c.modelos.add(aHex(sha));
  assert.deepEqual(await a.activarModelo(TipoModelo.EMBEDDINGS, sha), { indice: 1, version: 1 });
  const s = E.sobre(c.log[0]);
  assert.equal(s.tipo, E.TipoEntrada.MODEL_ACTIVE);
  assert.equal(E.tipoModelo(s.cuerpo), TipoModelo.EMBEDDINGS);
  await assert.rejects(a.activarModelo(3, sha), /tipo de modelo/);
  await assert.rejects(a.activarModelo(TipoModelo.DETECTOR, new Uint8Array(31)), /32 bytes/);
});

test('validaciones de CAMERA_ADD como la máquina de estados (§2.6), sin enviar nada', async () => {
  assert.equal(validarCamara(1, 'Patio', 'http://10.0.0.5:8081/video'), null);
  assert.match(validarCamara(0, 'Patio', 'http://x'), /1 a 65535/);
  assert.match(validarCamara(65536, 'Patio', 'http://x'), /1 a 65535/);
  assert.match(validarCamara(1.5, 'Patio', 'http://x'), /1 a 65535/);
  assert.match(validarCamara(1, '', 'http://x'), /nombre/);
  assert.match(validarCamara(1, 'ñ'.repeat(31), 'http://x'), /nombre/); // 62 bytes en UTF-8
  assert.match(validarCamara(1, 'Patio', 'https://x'), /http:\/\//);
  assert.match(validarCamara(1, 'Patio', 'http://' + 'a'.repeat(194)), /200 bytes/);
  const c = new ClusterFalso();
  await assert.rejects(montar(c).agregarCamara(1, 'Patio', 'rtsp://x'), /http:\/\//);
  assert.equal(c.peticiones.length, 0);
});

test('siguiente número libre, cabecera CUBW y textos de error', () => {
  assert.equal(siguienteCamaraLibre(new Set()), 1);
  assert.equal(siguienteCamaraLibre(new Set([1, 2, 4])), 3);
  const cubw = deHex('43 55 42 57 00 00 00 02 00 00 00 02 00 00 00 01');
  assert.deepEqual(cabeceraCubw(cubw), { version: 2, tipo: 2 });
  assert.throws(() => cabeceraCubw(new TextEncoder().encode('PNG.........')), /CUBW/);
  assert.match(explicarError(10), /importar/);
  assert.match(explicarError(32), /ya existe/);
});

test('el modelo del vigilante guarda la URL de cada cámara (catálogo y EVENT)', () => {
  const m = new ModeloVigilante();
  m.iniciar({ indice: 0, versionEmbeddings: 0, versionDetector: 0, personas: new Map(), camaras: [{ id: 1, nombre: 'A', url: 'http://a/video' }] }, 0, 'c');
  m.aplicar(1, E.codificarSobre(6, 'admin-1', 1, E.codificarAltaCamara(2, 'http://b/video', 'B')));
  assert.deepEqual([...m.urlsCamaras], [[1, 'http://a/video'], [2, 'http://b/video']]);
  m.aplicar(2, E.codificarSobre(7, 'admin-1', 2, E.codificarBajaCamara(1)));
  assert.deepEqual([...m.urlsCamaras], [[2, 'http://b/video']]);
});
