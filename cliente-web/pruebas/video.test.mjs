// Cuadrícula de video en vivo: qué recuadros se crean, quitan y renombran al cambiar el catálogo, y la ruta del video.

import test from 'node:test';
import assert from 'node:assert/strict';
import { diferencias, urlVideo } from '../js/video.js';

test('video: la ruta es /api/camara/<id> de la pasarela', () => {
  assert.equal(urlVideo(3), '/api/camara/3');
  assert.equal(urlVideo(12, 'http://10.0.0.1:8080'), 'http://10.0.0.1:8080/api/camara/12');
});

test('video: sin recuadros, se crean todas las cámaras en orden de id', () => {
  const d = diferencias(new Map(), new Map([[5, 'Patio'], [1, 'Puerta'], [2, 'Sala']]));
  assert.deepEqual(d, { crear: [1, 2, 5], renombrar: [], quitar: [] });
});

test('video: quita las que salieron del catálogo y renombra las que cambiaron de nombre', () => {
  const actuales = new Map([[1, 'Puerta'], [2, 'Sala'], [3, 'Patio']]);
  const catalogo = new Map([[1, 'Puerta'], [3, 'Patio trasero'], [4, 'Garaje']]);
  assert.deepEqual(diferencias(actuales, catalogo), { crear: [4], renombrar: [3], quitar: [2] });
});

test('video: si nada cambió no hay que tocar nada', () => {
  const m = new Map([[1, 'Puerta'], [2, 'Sala']]);
  assert.deepEqual(diferencias(m, new Map(m)), { crear: [], renombrar: [], quitar: [] });
});
