// Codificación y decodificación de tramas y mensajes contra los ejemplos en hexadecimal de interfaces.md §1.2 y §2.7
// (copiados verbatim en ejemplos.mjs). Sin red: `node --test`.

import test from 'node:test';
import assert from 'node:assert/strict';
import * as X from './ejemplos.mjs';
import { Acumulador, Escritor, Lector, MalFormada, aHex, codificarTrama, deHex, MAX_CARGA } from '../js/trama.js';
import * as M from '../js/mensajes.js';
import { sha256 } from '../js/sha256.js';

const utf8 = (s) => new TextEncoder().encode(s);

/** Parte un ejemplo `largo tipo carga` y comprueba que el largo sea coherente. */
function trama(hex) {
  const b = deHex(hex);
  const largo = new DataView(b.buffer).getUint32(0);
  assert.equal(largo, b.length - 4, 'el largo del ejemplo cuadra con sus bytes');
  return { tipo: b[4], carga: b.slice(5) };
}

test('primitivas: enteros big-endian, str, bytes, f32', () => {
  const b = new Escritor().u8(1).u16(0x0203).u32(0x04050607).u64(0x0809n).f32(1).str('Añ').bytes(new Uint8Array([9, 9])).aBytes();
  assert.equal(aHex(b), '01' + '0203' + '04050607' + '0000000000000809' + '3f800000' + '0003' + '41c3b1' + '00000002' + '0909');
  const l = new Lector(b);
  assert.equal(l.u8(), 1);
  assert.equal(l.u16(), 0x0203);
  assert.equal(l.u32(), 0x04050607);
  assert.equal(l.u64(), 0x0809);
  assert.equal(l.f32(), 1);
  assert.equal(l.str(), 'Añ');
  assert.deepEqual([...l.bytes()], [9, 9]);
  l.fin();
});

test('Lector: faltan bytes, sobran bytes, UTF-8 inválido y u64 mayor que 2^53', () => {
  assert.throws(() => new Lector(new Uint8Array(3)).u32(), MalFormada);
  assert.throws(() => new Lector(deHex('0005 61')).str(), MalFormada);
  assert.throws(() => new Lector(deHex('0001 ff')).str(), MalFormada);
  const l = new Lector(deHex('0000000000000001 00'));
  l.u64();
  assert.throws(() => l.fin(), MalFormada);
  assert.throws(() => new Lector(deHex('0020000000000000')).u64(), MalFormada); // 2^53
  assert.equal(new Lector(deHex('001fffffffffffff')).u64(), Number.MAX_SAFE_INTEGER);
});

test('CLIENT_HELLO (§2.7): codificación exacta', () => {
  const carga = M.clientHello(1, 'and-1a2b3c4d', M.Papel.VIGILANTE);
  assert.equal(aHex(codificarTrama(M.Tipos.CLIENT_HELLO, carga)), X.CLIENT_HELLO.replace(/\s+/g, ''));
});

test('SUBSCRIBE (§2.7): codificación exacta y SUBSCRIBE_OK decodificado', () => {
  assert.equal(aHex(codificarTrama(M.Tipos.SUBSCRIBE, M.subscribe(2, 40))), X.SUBSCRIBE.replace(/\s+/g, ''));
  const t = trama(X.SUBSCRIBE_OK);
  assert.equal(t.tipo, M.Tipos.SUBSCRIBE_OK);
  assert.deepEqual(M.indice(t.carga), { reqId: 2, indice: 42 });
});

test('CATALOG_REQ (§2.7): codificación exacta', () => {
  assert.equal(aHex(codificarTrama(M.Tipos.CATALOG_REQ, M.catalogReq(5))), X.CATALOG_REQ.replace(/\s+/g, ''));
});

test('CLIENT_WELCOME (§2.7): nodo 2, líder 1, índice 42, instancias 1 y 2', () => {
  const t = trama(X.CLIENT_WELCOME);
  assert.equal(t.tipo, M.Tipos.CLIENT_WELCOME);
  assert.deepEqual(M.clientWelcome(t.carga), {
    reqId: 1,
    idNodo: 2,
    idLider: 1,
    indice: 42,
    instancias: [
      { id: 1, host: '192.168.50.11', puertoClientes: 0x1b59, puertoArchivos: 0x1c21 },
      { id: 2, host: '192.168.50.12', puertoClientes: 0x1b5a, puertoArchivos: 0x1c22 },
    ],
  });
});

test('CATALOG (§2.7): índice 44, embeddings v2, detector v1, persona 1 "Ana", cámara 1 "Puerta"', () => {
  const t = trama(X.CATALOG);
  assert.equal(t.tipo, M.Tipos.CATALOG);
  const c = M.catalog(t.carga);
  assert.equal(c.reqId, 5);
  assert.equal(c.indice, 44);
  assert.equal(c.versionEmbeddings, 2);
  assert.equal(c.versionDetector, 1);
  assert.deepEqual([...c.personas], [[1, 'Ana']]);
  assert.deepEqual(c.camaras, [{ id: 1, nombre: 'Puerta', url: 'http://192.168.50.21:8080/video' }]);
});

test('ERROR (§1.2): ERROR 20 con reqId 3', () => {
  const t = trama(X.ERROR_20);
  assert.equal(t.tipo, M.Tipos.ERROR);
  assert.deepEqual(M.error(t.carga), { codigo: 20, reqId: 3, mensaje: 'la foto 2 no tiene rostro' });
});

test('una carga con bytes sobrantes o truncada no se decodifica', () => {
  const t = trama(X.CLIENT_WELCOME);
  assert.throws(() => M.clientWelcome(new Uint8Array([...t.carga, 0])), MalFormada);
  assert.throws(() => M.clientWelcome(t.carga.slice(0, t.carga.length - 1)), MalFormada);
  const c = trama(X.CATALOG);
  assert.throws(() => M.catalog(c.carga.slice(0, 40)), MalFormada);
});

test('HISTORY_REQ y FILE_GET: codificación campo a campo', () => {
  assert.equal(aHex(M.historyReq(7, 100, 500)), '0000000000000007' + '0000000000000064' + '000001f4');
  const sha = sha256(utf8('foto1'));
  assert.equal(aHex(M.fileGet(9, sha)), '0000000000000009' + '00000020' + aHex(sha));
  assert.equal(aHex(M.filePut(9, sha, new Uint8Array([1, 2]))), '0000000000000009' + '00000020' + aHex(sha) + '00000002' + '0102');
});

test('HISTORY_RESP: decodifica n entradas con su índice y hayMás', () => {
  const e1 = deHex('0102');
  const e2 = deHex('03');
  const carga = new Escritor().u64(7).u8(1).u32(2).u64(101).bytes(e1).u64(102).bytes(e2).aBytes();
  const h = M.historyResp(carga);
  assert.equal(h.reqId, 7);
  assert.equal(h.hayMas, true);
  assert.deepEqual(h.entradas.map((e) => [e.indice, [...e.entrada]]), [[101, [1, 2]], [102, [3]]]);
  assert.throws(() => M.historyResp(carga.slice(0, carga.length - 1)), MalFormada);
});

test('EVENT: índice y entrada', () => {
  const carga = new Escritor().u64(6).bytes(deHex('aabb')).aBytes();
  assert.deepEqual({ ...M.evento(carga), entrada: [...M.evento(carga).entrada] }, { indice: 6, entrada: [0xaa, 0xbb] });
});

test('FILE_DATA y FILE_PUT_OK', () => {
  const sha = sha256(utf8('x'));
  const carga = new Escritor().u64(4).bytes(sha).bytes(utf8('x')).aBytes();
  const d = M.fileData(carga);
  assert.equal(d.reqId, 4);
  assert.equal(aHex(d.id), aHex(sha));
  assert.equal(new TextDecoder().decode(d.datos), 'x');
  assert.deepEqual(M.filePutOk(new Escritor().u64(4).u8(3).aBytes()), { reqId: 4, copias: 3 });
});

test('STATE_RESP: campos de Dog protocolo-cable §3.3 e ignora los contadores', () => {
  const carga = new Escritor()
    .u8(3).str('java').u8(2).str('corrida1').u8(1).u8(2).u64(5).u32(0).u8(3).u64(42).u64(43).bytes(new Uint8Array(32).fill(0xab))
    .u16(1).u8(0x50).u64(1).u64(2).aBytes();
  const s = M.stateResp(carga);
  assert.equal(s.idNodo, 3);
  assert.equal(s.corrida, 'corrida1');
  assert.equal(M.nombreAlgoritmo(s.algoritmo), 'VR');
  assert.equal(s.idLider, 3);
  assert.equal(s.indiceConfirmado, 42);
  assert.equal(s.ultimoIndice, 43);
  assert.equal(s.hashHistorial, 'ab'.repeat(32));
});

test('Acumulador: tramas partidas byte a byte y varias juntas', () => {
  const a = codificarTrama(M.Tipos.SUBSCRIBE, M.subscribe(2, 40));
  const b = codificarTrama(M.Tipos.PONG, new Uint8Array(0));
  const todo = new Uint8Array([...a, ...b, ...a]);
  const ac = new Acumulador();
  const salida = [];
  for (const byte of todo) salida.push(...ac.empujar(new Uint8Array([byte])));
  assert.deepEqual(salida.map((t) => t.tipo), [M.Tipos.SUBSCRIBE, M.Tipos.PONG, M.Tipos.SUBSCRIBE]);
  assert.equal(aHex(salida[0].carga), '0000000000000002' + '0000000000000028');
  const ac2 = new Acumulador();
  assert.equal(ac2.empujar(todo).length, 3);
});

test('Acumulador: largo 0 o mayor que 1 MiB + 1 es un error de protocolo', () => {
  assert.throws(() => new Acumulador().empujar(deHex('00000000 01')), MalFormada);
  assert.throws(() => new Acumulador().empujar(deHex('00100002 01')), MalFormada); // 1 MiB + 2
  assert.equal(new Acumulador().empujar(deHex('00100001')).length, 0); // 1 MiB + 1 es válido: espera la carga
  assert.throws(() => codificarTrama(1, new Uint8Array(MAX_CARGA + 1)), RangeError);
});

test('sha256 a mano coincide con los ejemplos de la documentación', () => {
  // ENROLL de §2.7 lleva SHA-256 de foto1, foto2 y foto3; MODEL_ACTIVATE el de emb2; GET_MODEL el de det
  assert.ok(X.CLIENT_HELLO);
  assert.equal(aHex(sha256(utf8('foto1'))), '1a5918b7cac314aec2ee8f515ef2ecab03fc8d13e9a26ec6d86de8ac88260fff');
  assert.equal(aHex(sha256(utf8('emb2'))), 'ea7edf4550c7a22d9e2b0835aa7d51b36b328c043aee649fcd01b6720d0e0ca5');
  assert.equal(aHex(sha256(utf8('det'))), '3c2d493a01a75bfecc82d86ceb180a1318d50f3ec9ae1a8ca9eca8d26e527906');
});
