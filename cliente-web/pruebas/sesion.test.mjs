// SesionVigilante contra un clúster falso en memoria: secuencia de arranque (§2.3), failover sin perder ni repetir
// filas (D-30), brechas, ERROR 13, instancias congeladas, atrasadas o que repiten EVENT, y cambio de corrida.

import test from 'node:test';
import assert from 'node:assert/strict';
import * as E from '../js/entradas.js';
import { Tipos } from '../js/mensajes.js';
import { ModeloVigilante } from '../js/modelo.js';
import { SesionVigilante } from '../js/sesion.js';
import { ClusterFalso, esperar } from './falsos.mjs';

const PLAZOS = { respuestaMs: 400, latidoMs: 40, silencioMs: 250, esperaMinMs: 10, esperaMaxMs: 40 };

let secuencia = 0;
function detecciones(n, cajas = [0]) {
  return Array.from({ length: n }, () => {
    const cuerpo = E.codificarDeteccion({
      instancia: 1,
      camara: 1,
      horaMs: 1733600000000 + secuencia * 1000,
      versionModelo: 1,
      frame: new Uint8Array(32).fill(secuencia % 250),
      cajas: cajas.map((p) => ({ x: 10, y: 10, ancho: 40, alto: 40, persona: p, similitud: 0.5 })),
    });
    return E.codificarSobre(E.TipoEntrada.DETECTION, 'ms1-1', ++secuencia, cuerpo);
  });
}

function camaraAdd(id, nombre) {
  return E.codificarSobre(E.TipoEntrada.CAMERA_ADD, 'admin-1', ++secuencia, E.codificarAltaCamara(id, 'http://x/video', nombre));
}

async function montar(cluster, extra = {}) {
  const modelo = new ModeloVigilante();
  const estados = [];
  const sesion = new SesionVigilante({
    fabrica: cluster.fabrica,
    modelo,
    nodos: cluster.ids,
    idCliente: 'web-0a1b2c3d',
    plazos: { ...PLAZOS, ...(extra.plazos || {}) },
    alEstado: (e) => estados.push(e),
    inicio: extra.inicio ?? 0,
  });
  sesion.iniciar();
  return { modelo, sesion, estados };
}

/** Las filas deben ser exactamente una por (índice, caja), consecutivas y sin repetir. */
function verificarSinHuecosNiRepetidos(modelo, total) {
  const claves = modelo.filas.map((f) => f.clave);
  assert.equal(new Set(claves).size, claves.length, 'ninguna fila repetida');
  const indices = [...new Set(modelo.filas.map((f) => f.indice))].sort((a, b) => b - a);
  for (let i = 1; i < indices.length; i++) assert.equal(indices[i - 1] - indices[i], 1, 'índices consecutivos');
  assert.equal(modelo.ultimo, total);
}

test('arranque: STATE_REQ, CLIENT_HELLO, CATALOG_REQ, HISTORY_REQ y SUBSCRIBE desde el índice del catálogo', async () => {
  const c = new ClusterFalso();
  c.agregar(camaraAdd(1, 'Puerta'));
  for (const e of detecciones(5)) c.agregar(e);
  const { modelo, sesion, estados } = await montar(c);
  await esperar(() => estados.some((e) => e.conectado), 2000, 'conectado');
  const tipos = c.peticiones.filter((p) => p.nodo === 1).map((p) => p.tipo);
  assert.deepEqual(tipos.slice(0, 5), [Tipos.STATE_REQ, Tipos.CLIENT_HELLO, Tipos.CATALOG_REQ, Tipos.HISTORY_REQ, Tipos.SUBSCRIBE]);
  assert.equal(modelo.filas.length, 5);
  assert.equal(modelo.filas[0].camara, 'Puerta');
  assert.equal(modelo.ultimo, 6);
  const e = estados.at(-1);
  assert.equal(e.nodo, 1);
  assert.equal(e.lider, 1);
  assert.equal(e.algoritmo, 'VR');
  // en vivo
  for (const x of detecciones(3)) c.agregar(x);
  await esperar(() => modelo.filas.length === 8, 2000, '3 filas en vivo');
  verificarSinHuecosNiRepetidos(modelo, 9);
  await sesion.cerrar();
});

test('el historial inicial es de 500 entradas como mucho', async () => {
  const c = new ClusterFalso();
  for (const e of detecciones(700)) c.agregar(e);
  const { modelo, sesion, estados } = await montar(c);
  await esperar(() => estados.some((e) => e.conectado), 3000, 'conectado');
  assert.equal(modelo.filas.length, 500);
  assert.equal(modelo.filas.at(-1).indice, 201);
  assert.equal(modelo.ultimo, 700);
  await sesion.cerrar();
});

test('failover: se mata la instancia conectada y la sesión sigue en otra sin perder ni repetir filas', async () => {
  const c = new ClusterFalso();
  for (const e of detecciones(10)) c.agregar(e);
  const { modelo, sesion, estados } = await montar(c);
  await esperar(() => estados.some((e) => e.conectado && e.nodo === 1), 2000, 'conectado al nodo 1');
  for (const e of detecciones(10)) c.agregar(e);
  await esperar(() => modelo.ultimo === 20, 2000, 'recibe 20');

  c.nodo(1).matar();
  for (const e of detecciones(15)) c.agregar(e); // se confirman mientras el cliente cambia de instancia
  await esperar(() => modelo.ultimo === 35, 3000, 'recibe las 15 entradas siguientes por otra instancia');
  assert.notEqual(estados.at(-1).nodo, 1);
  verificarSinHuecosNiRepetidos(modelo, 35);
  assert.equal(modelo.filas.length, 35);

  // y sigue en vivo por la nueva instancia
  for (const e of detecciones(5)) c.agregar(e);
  await esperar(() => modelo.ultimo === 40, 2000, 'recibe 5 más');
  verificarSinHuecosNiRepetidos(modelo, 40);
  // la nueva instancia recibió SUBSCRIBE desde el último índice que el cliente tenía
  await sesion.cerrar();
});

test('failover en cascada: caen dos instancias seguidas y la tercera completa la tabla', async () => {
  const c = new ClusterFalso();
  for (const e of detecciones(4)) c.agregar(e);
  const { modelo, sesion, estados } = await montar(c);
  await esperar(() => estados.some((e) => e.conectado), 2000, 'conectado');
  c.nodo(1).matar();
  c.nodo(2).matar();
  for (const e of detecciones(6)) c.agregar(e);
  await esperar(() => modelo.ultimo === 10, 4000, 'recibe todo por el nodo 3 o 4');
  assert.ok([3, 4].includes(estados.at(-1).nodo));
  verificarSinHuecosNiRepetidos(modelo, 10);
  await sesion.cerrar();
});

test('SUBSCRIBE al cambiar de instancia usa el último índice recibido', async () => {
  const c = new ClusterFalso();
  for (const e of detecciones(7)) c.agregar(e);
  const { modelo, sesion, estados } = await montar(c);
  await esperar(() => estados.some((e) => e.conectado), 2000, 'conectado');
  c.nodo(1).matar();
  await esperar(() => estados.some((e) => e.conectado && e.nodo !== 1), 3000, 'conectado a otro');
  const nodo = estados.at(-1).nodo;
  // en el nodo nuevo no hizo falta repetir catálogo ni historial: el modelo ya estaba cargado
  const suyas = c.peticiones.filter((p) => p.nodo === nodo).map((p) => p.tipo);
  assert.deepEqual(suyas.slice(0, 3), [Tipos.STATE_REQ, Tipos.CLIENT_HELLO, Tipos.SUBSCRIBE]);
  assert.equal(modelo.ultimo, 7);
  await sesion.cerrar();
});

test('una instancia que repite EVENT ya recibidos no duplica filas', async () => {
  const c = new ClusterFalso();
  for (const e of detecciones(6)) c.agregar(e);
  c.nodo(2).repetir = 4;
  const { modelo, sesion, estados } = await montar(c);
  await esperar(() => estados.some((e) => e.conectado && e.nodo === 1), 2000, 'conectado al nodo 1');
  c.nodo(1).matar();
  await esperar(() => estados.some((e) => e.conectado && e.nodo === 2), 3000, 'conectado al nodo 2');
  for (const e of detecciones(3)) c.agregar(e);
  await esperar(() => modelo.ultimo === 9, 2000, 'recibe 3 más');
  verificarSinHuecosNiRepetidos(modelo, 9);
  assert.equal(modelo.filas.length, 9);
  await sesion.cerrar();
});

test('una instancia atrasada: el cliente espera sus EVENT sin repetir lo que ya tiene', async () => {
  const c = new ClusterFalso();
  for (const e of detecciones(10)) c.agregar(e);
  c.nodo(2).atrasar(3); // el nodo 2 todavía no ve las 3 últimas
  const { modelo, sesion, estados } = await montar(c);
  await esperar(() => modelo.ultimo === 10, 2000, 'recibe 10 por el nodo 1');
  c.nodo(1).matar();
  await esperar(() => estados.some((e) => e.conectado && e.nodo === 2), 3000, 'conectado al nodo 2');
  c.nodo(2).igualar(); // el nodo 2 se pone al día: no reenvía lo que el cliente ya tiene
  for (const e of detecciones(2)) c.agregar(e);
  await esperar(() => modelo.ultimo === 12, 2000, 'recibe 2 nuevas');
  verificarSinHuecosNiRepetidos(modelo, 12);
  assert.equal(modelo.filas.length, 12);
  await sesion.cerrar();
});

test('un EVENT perdido provoca una brecha: la sesión se reconecta y repite SUBSCRIBE sin huecos', async () => {
  const c = new ClusterFalso();
  for (const e of detecciones(3)) c.agregar(e);
  const { modelo, sesion, estados } = await montar(c);
  await esperar(() => estados.some((e) => e.conectado), 2000, 'conectado');
  c.nodo(1).saltar.add(5); // el EVENT 5 se pierde en el camino
  for (const e of detecciones(4)) c.agregar(e);
  await esperar(() => modelo.ultimo === 7, 3000, 'recupera la entrada perdida');
  verificarSinHuecosNiRepetidos(modelo, 7);
  assert.equal(modelo.filas.length, 7);
  await sesion.cerrar();
});

test('instancia congelada (no responde pero no cierra): se detecta por silencio y se cambia', async () => {
  const c = new ClusterFalso();
  for (const e of detecciones(5)) c.agregar(e);
  const { modelo, sesion, estados } = await montar(c);
  await esperar(() => estados.some((e) => e.conectado && e.nodo === 1), 2000, 'conectado al nodo 1');
  c.nodo(1).congelado = true;
  for (const e of detecciones(4)) c.agregar(e);
  await esperar(() => modelo.ultimo === 9, 4000, 'sigue por otra instancia');
  assert.notEqual(estados.at(-1).nodo, 1);
  verificarSinHuecosNiRepetidos(modelo, 9);
  await sesion.cerrar();
});

test('ERROR 13 (brecha mayor que la permitida): se pone al día con HISTORY_REQ y se suscribe', async () => {
  const c = new ClusterFalso();
  for (const e of detecciones(20)) c.agregar(e);
  for (const n of c.nodos.values()) n.maxBrecha = 5;
  const { modelo, sesion, estados } = await montar(c);
  await esperar(() => estados.some((e) => e.conectado), 2000, 'conectado');
  c.nodo(1).matar();
  // mientras la sesión cambia de instancia se acumulan más de 5 entradas
  for (const e of detecciones(12)) c.agregar(e);
  await esperar(() => modelo.ultimo === 32, 4000, 'recupera por historial y sigue');
  verificarSinHuecosNiRepetidos(modelo, 32);
  assert.ok(c.peticiones.filter((p) => p.tipo === Tipos.HISTORY_REQ).length >= 2);
  await sesion.cerrar();
});

test('todas las instancias caídas: reintenta con pausa y se recupera cuando vuelve una', async () => {
  const c = new ClusterFalso([1, 2]);
  for (const e of detecciones(3)) c.agregar(e);
  const { modelo, sesion, estados } = await montar(c);
  await esperar(() => modelo.ultimo === 3, 2000, 'recibe 3');
  c.nodo(1).matar();
  c.nodo(2).matar();
  for (const e of detecciones(2)) c.agregar(e);
  await esperar(() => !estados.at(-1).conectado, 1000, 'desconectado');
  assert.match(estados.at(-1).detalle, /cambiando de instancia|conectando/);
  c.nodo(2).revivir();
  await esperar(() => modelo.ultimo === 5, 4000, 'vuelve por la instancia 2');
  verificarSinHuecosNiRepetidos(modelo, 5);
  await sesion.cerrar();
});

test('otra corrida del clúster: el modelo se reinicia y se carga de nuevo', async () => {
  const c = new ClusterFalso();
  for (const e of detecciones(4)) c.agregar(e);
  const { modelo, sesion, estados } = await montar(c);
  await esperar(() => modelo.ultimo === 4, 2000, 'recibe 4');
  assert.equal(modelo.corrida, 'prueba');
  // el clúster se reinició con otro log y otra corrida
  c.log.length = 0;
  c.corrida = 'otra';
  for (const e of detecciones(2)) c.agregar(e);
  await esperar(() => modelo.corrida === 'otra' && modelo.ultimo === 2, 4000, 'carga la corrida nueva');
  assert.equal(modelo.filas.length, 2);
  await sesion.cerrar();
});

test('la lista de instancias se completa con CLIENT_WELCOME', async () => {
  const c = new ClusterFalso([1, 2, 3]);
  const modelo = new ModeloVigilante();
  const sesion = new SesionVigilante({ fabrica: c.fabrica, modelo, nodos: [2], idCliente: 'web-0a1b2c3d', plazos: PLAZOS, inicio: 0 });
  sesion.iniciar();
  await esperar(() => sesion.candidatos.length === 3, 2000, 'aprende 1, 2 y 3');
  assert.deepEqual([...sesion.candidatos].sort(), [1, 2, 3]);
  await sesion.cerrar();
});

test('cerrar() termina la sesión y cierra el túnel', async () => {
  const c = new ClusterFalso();
  const { sesion, estados } = await montar(c);
  await esperar(() => estados.some((e) => e.conectado), 2000, 'conectado');
  await sesion.cerrar();
  assert.equal(c.nodo(1).tuneles.size, 0);
});
