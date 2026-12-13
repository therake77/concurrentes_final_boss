// Cliente del túnel de la pasarela con un fetch falso: SSE partido en trozos cualquiera, tramas en base64, POST de un
// solo vuelo con lotes, cierre por `cerrado`, por fin de flujo y por falla de escritura.

import test from 'node:test';
import assert from 'node:assert/strict';
import { abrirTunel, cargarConfig, deBase64, ErrorTunel } from '../js/transporte.js';
import { codificarTrama, aHex } from '../js/trama.js';
import { Tipos } from '../js/mensajes.js';
import { esperar } from './falsos.mjs';

const enc = new TextEncoder();
const b64 = (bytes) => Buffer.from(bytes).toString('base64');

/** fetch falso: el SSE se controla a mano; los POST y DELETE se registran. */
function fetchFalso({ estadoConectar = 200, estadoPost = 204 } = {}) {
  const f = { posts: [], deletes: [], enVuelo: 0, maxEnVuelo: 0, urls: [], controlador: null, abortado: false };
  f.empujar = (texto) => f.controlador.enqueue(enc.encode(texto));
  f.terminar = () => f.controlador.close();
  f.impl = async (url, opts = {}) => {
    f.urls.push(`${opts.method || 'GET'} ${url}`);
    if (url.includes('/api/conectar')) {
      if (estadoConectar !== 200) return new Response('no se pudo conectar al nodo 9\n', { status: estadoConectar });
      const stream = new ReadableStream({
        start(c) {
          f.controlador = c;
          opts.signal?.addEventListener('abort', () => {
            f.abortado = true;
            try {
              c.error(new DOMException('abort', 'AbortError'));
            } catch (e) {
              // ya cerrado
            }
          });
        },
      });
      return new Response(stream, { status: 200, headers: { 'Content-Type': 'text/event-stream' } });
    }
    if (opts.method === 'POST') {
      f.enVuelo++;
      f.maxEnVuelo = Math.max(f.maxEnVuelo, f.enVuelo);
      f.posts.push(new Uint8Array(opts.body));
      await new Promise((r) => setTimeout(r, 15));
      f.enVuelo--;
      return new Response(null, { status: estadoPost });
    }
    if (opts.method === 'DELETE') {
      f.deletes.push(url);
      return new Response(null, { status: 204 });
    }
    throw new Error('url inesperada ' + url);
  };
  return f;
}

test('SSE: abierto, tramas partidas en trozos cualesquiera, comentarios de latido y cerrado', async () => {
  const f = fetchFalso();
  const tramas = [];
  const cierres = [];
  const p = abrirTunel({ base: '', nodo: 3, puerto: 'clientes', fetchImpl: f.impl, alTrama: (t) => tramas.push(t), alCierre: (m) => cierres.push(m) });
  await esperar(() => f.controlador, 500, 'fetch');
  const t1 = codificarTrama(Tipos.PONG, new Uint8Array([1, 2, 3]));
  const t2 = codificarTrama(Tipos.SUBSCRIBE_OK, new Uint8Array(16).fill(5));
  const sse =
    'event: abierto\ndata: 3f2a0000000000000000000000000000\n\n' +
    ': latido\n\n' +
    `event: trama\ndata: ${b64(t1)}\n\n` +
    `event: trama\ndata: ${b64(t2)}\n\n` +
    'event: cerrado\ndata: nodo\n\n';
  // trozos de 7 caracteres: parte eventos, líneas y hasta los saltos de línea dobles
  for (let i = 0; i < sse.length; i += 7) f.empujar(sse.slice(i, i + 7));
  const tunel = await p;
  assert.equal(tunel.id, '3f2a0000000000000000000000000000');
  await esperar(() => cierres.length === 1, 500, 'cierre');
  assert.deepEqual(cierres, ['nodo']);
  assert.deepEqual(tramas.map((t) => [t.tipo, aHex(t.carga)]), [
    [Tipos.PONG, '010203'],
    [Tipos.SUBSCRIBE_OK, '05'.repeat(16)],
  ]);
  assert.match(f.urls[0], /GET \/api\/conectar\?nodo=3&puerto=clientes/);
  assert.equal(tunel.cerrado, true);
});

test('POST: un solo vuelo a la vez; las tramas acumuladas viajan juntas en el siguiente', async () => {
  const f = fetchFalso();
  const p = abrirTunel({ base: '', nodo: 1, puerto: 'clientes', fetchImpl: f.impl, alTrama() {}, alCierre() {} });
  await esperar(() => f.controlador, 500, 'fetch');
  f.empujar('event: abierto\ndata: abc\n\n');
  const tunel = await p;
  const a = codificarTrama(Tipos.PING, new Uint8Array([1]));
  const b = codificarTrama(Tipos.PING, new Uint8Array([2]));
  const c = codificarTrama(Tipos.PING, new Uint8Array([3]));
  tunel.enviar(a);
  tunel.enviar(b);
  tunel.enviar(c);
  await esperar(() => f.posts.length === 2, 1000, 'dos POST');
  assert.equal(f.maxEnVuelo, 1);
  assert.equal(aHex(f.posts[0]), aHex(a));
  assert.equal(aHex(f.posts[1]), aHex(b) + aHex(c));
  assert.match(f.urls.find((u) => u.startsWith('POST')), /POST \/api\/tunel\/abc/);
  tunel.cerrar();
  await esperar(() => f.deletes.length === 1, 500, 'DELETE');
  assert.match(f.deletes[0], /\/api\/tunel\/abc$/);
  assert.equal(f.abortado, true);
});

test('el lote de un POST no pasa de maxBody (siempre cabe al menos una trama)', async () => {
  const f = fetchFalso();
  const p = abrirTunel({ base: '', nodo: 1, puerto: 'clientes', fetchImpl: f.impl, alTrama() {}, alCierre() {}, maxBody: 20 });
  await esperar(() => f.controlador, 500, 'fetch');
  f.empujar('event: abierto\ndata: abc\n\n');
  const tunel = await p;
  const t = codificarTrama(Tipos.PING, new Uint8Array(6)); // 11 bytes
  for (let i = 0; i < 4; i++) tunel.enviar(t);
  await esperar(() => f.posts.length >= 3, 1500, 'POST');
  await esperar(() => f.posts.reduce((n, x) => n + x.length, 0) === 44, 1500, 'las cuatro tramas');
  for (const x of f.posts) assert.ok(x.length === 11 || x.length === 11, 'una trama de 11 B por POST con maxBody 20');
  tunel.cerrar();
});

test('un POST que no responde 204 cierra el túnel con motivo escritura', async () => {
  const f = fetchFalso({ estadoPost: 502 });
  const cierres = [];
  const p = abrirTunel({ base: '', nodo: 1, puerto: 'clientes', fetchImpl: f.impl, alTrama() {}, alCierre: (m) => cierres.push(m) });
  await esperar(() => f.controlador, 500, 'fetch');
  f.empujar('event: abierto\ndata: abc\n\n');
  const tunel = await p;
  tunel.enviar(codificarTrama(Tipos.PING));
  await esperar(() => cierres.length === 1, 1000, 'cierre');
  assert.deepEqual(cierres, ['escritura']);
  assert.throws(() => tunel.enviar(codificarTrama(Tipos.PING)), ErrorTunel);
});

test('si la pasarela no puede conectar al nodo (502) el túnel no se abre y el error trae el estado', async () => {
  const f = fetchFalso({ estadoConectar: 502 });
  await assert.rejects(
    abrirTunel({ base: '', nodo: 9, puerto: 'clientes', fetchImpl: f.impl, alTrama() {}, alCierre() {} }),
    (e) => e instanceof ErrorTunel && e.estado === 502 && /nodo 9/.test(e.message)
  );
});

test('si el flujo termina antes de `abierto`, falla; si termina después, cierra con motivo fin', async () => {
  const f = fetchFalso();
  const p = abrirTunel({ base: '', nodo: 1, puerto: 'clientes', fetchImpl: f.impl, alTrama() {}, alCierre() {} });
  await esperar(() => f.controlador, 500, 'fetch');
  f.terminar();
  await assert.rejects(p, ErrorTunel);

  const g = fetchFalso();
  const cierres = [];
  const q = abrirTunel({ base: '', nodo: 1, puerto: 'clientes', fetchImpl: g.impl, alTrama() {}, alCierre: (m) => cierres.push(m) });
  await esperar(() => g.controlador, 500, 'fetch');
  g.empujar('event: abierto\ndata: abc\n\n');
  await q;
  g.terminar();
  await esperar(() => cierres.length === 1, 500, 'cierre');
  assert.deepEqual(cierres, ['fin']);
});

test('una trama con largo inválido en el flujo cierra el túnel por protocolo', async () => {
  const f = fetchFalso();
  const cierres = [];
  const p = abrirTunel({ base: '', nodo: 1, puerto: 'clientes', fetchImpl: f.impl, alTrama() {}, alCierre: (m) => cierres.push(m) });
  await esperar(() => f.controlador, 500, 'fetch');
  f.empujar('event: abierto\ndata: abc\n\n');
  await p;
  f.empujar(`event: trama\ndata: ${b64(new Uint8Array([0, 0, 0, 0, 1]))}\n\n`);
  await esperar(() => cierres.length === 1, 500, 'cierre');
  assert.deepEqual(cierres, ['protocolo']);
});

test('base64 estándar con relleno y /api/config', async () => {
  assert.deepEqual([...deBase64('AAAAFREACDE1NzRhZDYyAwEAAAAAAAAAAA==')].slice(0, 5), [0, 0, 0, 0x15, 0x11]);
  assert.deepEqual([...deBase64('')], []);
  const fetchImpl = async () => new Response('nodos=1,2,3,4\nclient.connect.timeout=3000\nclient.request.timeout=5000\n', { status: 200 });
  assert.deepEqual(await cargarConfig('', fetchImpl), { nodos: [1, 2, 3, 4], plazoConexionMs: 3000, plazoPeticionMs: 5000 });
  await assert.rejects(cargarConfig('', async () => new Response('x', { status: 404 })), ErrorTunel);
});
