// Prueba de integración del cliente web contra un clúster real y la pasarela real (sin navegador):
//
//   1. lanza 4 nodos de mainserver-java (VR) y la pasarela, que sirve cliente-web;
//   2. comprueba que la pasarela sirve index.html y todos los módulos;
//   3. con los MISMOS módulos JS que usa el navegador (transporte, sesión, modelo, archivos) y solo por la API HTTP
//      de la pasarela (SSE de bajada + POST de subida):
//        - propone CAMERA_ADD, DETECTION sintéticas y MANUAL_ENTRY por SUBMIT (sigue los REDIRECT);
//        - sube un frame con FILE_PUT por una instancia y lo lee con FILE_GET por otra;
//        - abre la sesión del vigilante (CATALOG_REQ, HISTORY_REQ, SUBSCRIBE) y comprueba que los EVENT llegan;
//        - mata la instancia a la que está conectado y comprueba que sigue por otra sin perder ni repetir entradas;
//   4. apaga todo y borra los temporales.
//
// Uso (desde cliente-web/, tras `cd ../mainserver-java && ./build.sh`):
//   node pruebas/integracion.mjs [--nodo-inicial <id>] [--algoritmo vr|tendermint] [--mantener]
// Código de salida 0 si todo pasó.

import { spawn } from 'node:child_process';
import net from 'node:net';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import assert from 'node:assert/strict';

import { abrirTunel, cargarConfig } from '../js/transporte.js';
import { Conexion } from '../js/conexion.js';
import { Tipos, ErrorRemoto, submit, indice as decodificarIndice, redirect, filePut, filePutOk } from '../js/mensajes.js';
import { SesionVigilante } from '../js/sesion.js';
import { CanalArchivos } from '../js/archivos.js';
import { ModeloVigilante } from '../js/modelo.js';
import * as E from '../js/entradas.js';
import { aHex } from '../js/trama.js';
import { sha256 } from '../js/sha256.js';
import { frameDePrueba } from './imagen.mjs';
import { matarArbol } from './procesos.mjs';

const RAIZ_WEB = path.resolve(import.meta.dirname, '..');
const CLASES = path.resolve(RAIZ_WEB, '../mainserver-java/build/classes');

const args = process.argv.slice(2);
const opcion = (n, por) => (args.includes(n) ? args[args.indexOf(n) + 1] : por);
const NODO_INICIAL = Number(opcion('--nodo-inicial', '1'));
const ALGORITMO = opcion('--algoritmo', 'vr');
const MANTENER = args.includes('--mantener');

const procesos = [];
let t0 = Date.now();
const marca = () => `+${((Date.now() - t0) / 1000).toFixed(2)}s`;
const log = (...x) => console.log(marca().padStart(8), ...x);
const dormir = (ms) => new Promise((r) => setTimeout(r, ms));

async function esperar(condicion, ms, que) {
  const fin = Date.now() + ms;
  while (Date.now() < fin) {
    if (await condicion()) return;
    await dormir(10);
  }
  throw new Error(`tiempo agotado esperando: ${que}`);
}

function puertoLibre() {
  return new Promise((resolver, rechazar) => {
    const s = net.createServer();
    s.listen(0, '127.0.0.1', () => {
      const { port } = s.address();
      s.close(() => resolver(port));
    });
    s.on('error', rechazar);
  });
}

function lanzar(nombre, argumentos, esperaRegex) {
  const p = spawn('java', ['-cp', CLASES, ...argumentos], { stdio: ['ignore', 'pipe', 'pipe'] });
  const cuerpo = { nombre, proc: p, salida: [], listo: null };
  cuerpo.listo = new Promise((resolver, rechazar) => {
    const alLinea = (linea) => {
      cuerpo.salida.push(linea);
      if (esperaRegex.test(linea)) resolver();
    };
    for (const flujo of [p.stdout, p.stderr]) {
      let resto = '';
      flujo.on('data', (d) => {
        resto += d.toString('utf8');
        let i;
        while ((i = resto.indexOf('\n')) >= 0) {
          alLinea(resto.slice(0, i));
          resto = resto.slice(i + 1);
        }
      });
    }
    p.on('exit', (codigo) => {
      cuerpo.salio = true;
      rechazar(new Error(`${nombre} terminó con código ${codigo}: ${cuerpo.salida.slice(-5).join(' | ')}`));
    });
  });
  cuerpo.listo.catch(() => {});
  procesos.push(cuerpo);
  return cuerpo;
}

// ------------------------------------------------------------------ cliente que propone entradas (SUBMIT)

class Proponente {
  constructor(fabrica, ids, idCliente) {
    this.fabrica = fabrica;
    this.ids = ids;
    this.nodo = ids[0];
    this.conn = null;
    this.redir = null;
    this.origen = `${idCliente}-${Date.now()}`;
    this.seq = 0;
  }

  async asegurar() {
    if (this.conn && !this.conn.cerrada) return this.conn;
    const c = await Conexion.abrir(this.fabrica, this.nodo, 'clientes', 4000);
    c.alOtra = (t) => {
      if (t.tipo === Tipos.REDIRECT) {
        this.redir = redirect(t.carga).idNodo;
        c.cerrar('redirect');
      }
    };
    this.conn = c;
    return c;
  }

  /** Propone una entrada y devuelve su índice. Un reintento repite exactamente el mismo (origen, seq). */
  async enviar(tipoEntrada, cuerpo) {
    const entrada = E.codificarSobre(tipoEntrada, this.origen, ++this.seq, cuerpo);
    let ultimo;
    for (let intento = 0; intento < 60; intento++) {
      try {
        const c = await this.asegurar();
        const t = await c.pedir(Tipos.SUBMIT, (id) => submit(id, entrada), 4000);
        return decodificarIndice(t.carga).indice;
      } catch (e) {
        ultimo = e;
        if (e instanceof ErrorRemoto && e.codigo !== 5) throw e; // 12, 31...: no se reintenta
        await dormir(100); // da tiempo al cambio de vista del consenso antes de reintentar
        if (this.redir) {
          this.nodo = this.redir;
          this.redir = null;
        } else if (e instanceof ErrorRemoto) {
          await dormir(150); // 5: sin quórum o líder desconocido
        } else {
          // túnel caído o sin respuesta: probar con otra instancia viva
          this.nodo = this.ids[(this.ids.indexOf(this.nodo) + 1) % this.ids.length];
          if (this.conn) this.conn.cerrar('cambio');
        }
      }
    }
    throw ultimo;
  }

  cerrar() {
    if (this.conn) this.conn.cerrar('fin');
  }
}

const sintetica = (n) =>
  E.codificarDeteccion({
    instancia: 0,
    camara: 0,
    horaMs: 1733600000000 + n,
    versionModelo: 0,
    frame: new Uint8Array(32),
    cajas: [{ x: 0, y: 0, ancho: 1, alto: 1, persona: 0, similitud: 0 }],
  });

// ------------------------------------------------------------------ programa

async function principal() {
  if (!fs.existsSync(path.join(CLASES, 'mainserver/node/Main.class'))) {
    throw new Error(`falta compilar mainserver-java: cd ../mainserver-java && ./build.sh (se busca en ${CLASES})`);
  }
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'vigia-integracion-'));
  try {
    await ejecutar(tmp);
  } finally {
    for (const p of procesos) if (!p.salio) matarArbol(p.proc);
    if (!MANTENER) {
      await dormir(300);
      try {
        fs.rmSync(tmp, { recursive: true, force: true });
      } catch (e) {
        // Windows puede tardar en soltar el WAL; no importa
      }
    }
  }
}

async function ejecutar(tmp) {
  const N = 4;
  const puertos = [];
  for (let i = 0; i < N; i++) puertos.push({ clientes: await puertoLibre(), consenso: await puertoLibre(), archivos: await puertoLibre() });
  const puertoWeb = await puertoLibre();
  const props = [];
  puertos.forEach((p, i) => props.push(`node.${i + 1}=127.0.0.1:${p.clientes}:${p.consenso}:${p.archivos}`));
  props.push('client.connect.timeout=1000', 'client.request.timeout=3000', 'vr.heartbeat=50', 'vr.viewchange.timeout=400');
  props.push('tendermint.timeout.propose=300', 'tendermint.timeout.propose.delta=100', 'tendermint.timeout.prevote=150');
  props.push('tendermint.timeout.prevote.delta=50', 'tendermint.timeout.precommit=150', 'tendermint.timeout.precommit.delta=50');
  const cfg = path.join(tmp, 'cluster.properties');
  fs.writeFileSync(cfg, props.join('\n') + '\n');
  const corrida = `integ${Date.now() % 100000}`;

  log(`1) clúster de ${N} nodos (${ALGORITMO}) y pasarela en http://127.0.0.1:${puertoWeb}/ sirviendo ${RAIZ_WEB}`);
  const nodos = [];
  for (let id = 1; id <= N; id++) {
    nodos.push(
      lanzar(`nodo ${id}`, ['mainserver.node.Main', '--config', cfg, '--id', String(id), '--algorithm', ALGORITMO, '--run', corrida, '--data', path.join(tmp, 'data')], /nodo \d+: activo/)
    );
  }
  await Promise.all(nodos.map((n) => n.listo));
  log('   los 4 nodos están activos');
  const pasarela = lanzar('pasarela', ['mainserver.pasarela.Main', '--config', cfg, '--port', String(puertoWeb), '--static', RAIZ_WEB], /pasarela escuchando/);
  await pasarela.listo;
  const base = `http://127.0.0.1:${puertoWeb}`;

  // ---------------------------------------------------------------- 2) archivos estáticos
  log('2) archivos estáticos por la pasarela');
  const vistos = new Set();
  async function servido(ruta, tipo) {
    const r = await fetch(base + ruta);
    assert.equal(r.status, 200, `${ruta} -> ${r.status}`);
    assert.match(r.headers.get('content-type'), tipo, `${ruta} content-type`);
    vistos.add(ruta);
    return r.text();
  }
  const html = await servido('/', /text\/html/);
  assert.match(html, /<title>Vigía · Detecciones<\/title>/);
  await servido('/estilos.css', /text\/css/);
  // todos los módulos importados, de forma transitiva, a partir de principal.js
  const pendientes = ['/js/principal.js'];
  while (pendientes.length) {
    const ruta = pendientes.pop();
    if (vistos.has(ruta)) continue;
    const fuente = await servido(ruta, /text\/javascript/);
    for (const m of fuente.matchAll(/from '\.\/([\w-]+\.js)'/g)) pendientes.push(`/js/${m[1]}`);
  }
  log(`   ${vistos.size} archivos servidos con su tipo: ${[...vistos].sort().join(' ')}`);
  assert.equal((await fetch(base + '/js/inexistente.js')).status, 404);
  assert.equal((await fetch(base + '/js/../../mainserver-java/build.sh')).status, 404);
  const cfgWeb = await cargarConfig(base);
  assert.deepEqual(cfgWeb.nodos, [1, 2, 3, 4]);
  log(`   /api/config: nodos ${cfgWeb.nodos} (plazo de petición ${cfgWeb.plazoPeticionMs} ms)`);

  const fabrica = (p) => abrirTunel({ ...p, base });

  // ---------------------------------------------------------------- 3) propuestas
  log('3) SUBMIT por la pasarela (sigue los REDIRECT al líder)');
  const prop = new Proponente(fabrica, cfgWeb.nodos, 'admin-0a1b2c3d');
  const extra = new Proponente(fabrica, cfgWeb.nodos, 'bench-0a1b2c3d');
  await assert.rejects(
    prop.enviar(E.TipoEntrada.DETECTION, E.codificarDeteccion({ instancia: 1, camara: 1, horaMs: 1, versionModelo: 1, frame: new Uint8Array(32), cajas: [{ x: 0, y: 0, ancho: 1, alto: 1, persona: 0, similitud: 0 }] })),
    (e) => e instanceof ErrorRemoto && e.codigo === 12
  );
  log('   una DETECTION real por SUBMIT se rechaza con ERROR 12, como dice interfaces.md §2.2');
  const indices = [];
  indices.push(await prop.enviar(E.TipoEntrada.CAMERA_ADD, E.codificarAltaCamara(1, 'http://127.0.0.1:9/video', 'Puerta')));
  indices.push(await prop.enviar(E.TipoEntrada.CAMERA_ADD, E.codificarAltaCamara(2, 'http://127.0.0.1:9/patio', 'Patio')));
  for (let i = 0; i < 3; i++) indices.push(await extra.enviar(E.TipoEntrada.DETECTION, sintetica(i)));
  indices.push(await prop.enviar(E.TipoEntrada.MANUAL_ENTRY, E.codificarManual('prueba de integración 1')));
  log(`   confirmadas en los índices ${indices.join(', ')}`);
  assert.deepEqual(indices, [1, 2, 3, 4, 5, 6]);

  // ---------------------------------------------------------------- 4) frame por el almacén
  log('4) frame: FILE_PUT por la instancia 2, FILE_GET por la instancia 4 (puerto archivos de la pasarela)');
  const png = frameDePrueba(320, 240, [{ x: 100, y: 60, ancho: 90, alto: 110 }]);
  const idFrame = aHex(sha256(png));
  const sube = await Conexion.abrir(fabrica, 2, 'archivos', 4000);
  const ok = filePutOk((await sube.pedir(Tipos.FILE_PUT, (id) => filePut(id, sha256(png), png), 6000)).carga);
  sube.cerrar();
  log(`   subido ${png.length} B, id ${idFrame.slice(0, 16)}…, copias confirmadas: ${ok.copias}`);
  assert.ok(ok.copias >= 3, 'quórum de 3 de 4');
  const canal = new CanalArchivos({ fabrica, nodos: () => cfgWeb.nodos, preferido: () => 4, plazoMs: 4000 });
  const leido = await canal.obtener(idFrame);
  assert.equal(aHex(leido), aHex(png));
  log(`   leído por la instancia 4: ${leido.length} B idénticos (SHA-256 verificado en el cliente)`);
  await assert.rejects(canal.obtener('ab'.repeat(32)), (e) => e.name === 'NoEncontrado');
  log('   un id que no existe da ERROR 10 -> NoEncontrado');

  // ---------------------------------------------------------------- 5) sesión del vigilante
  log(`5) sesión del vigilante (inicia en la instancia ${NODO_INICIAL})`);
  const modelo = new ModeloVigilante();
  const aplicadas = []; // {i, nuevo}
  const original = modelo.aplicar.bind(modelo);
  modelo.aplicar = (i, e) => {
    const nuevo = original(i, e);
    aplicadas.push({ i, nuevo });
    return nuevo;
  };
  const estados = [];
  const sesion = new SesionVigilante({
    fabrica,
    modelo,
    nodos: cfgWeb.nodos,
    idCliente: 'web-0a1b2c3d',
    plazos: { respuestaMs: cfgWeb.plazoPeticionMs, latidoMs: 500, silencioMs: 3000, esperaMinMs: 100, esperaMaxMs: 800 },
    alEstado: (e) => estados.push({ t: Date.now(), ...e }),
    inicio: cfgWeb.nodos.indexOf(NODO_INICIAL),
  });
  void sesion.iniciar();
  await esperar(() => sesion.estado.conectado && modelo.ultimo >= 6, 8000, 'sesión conectada con el historial');
  let e = sesion.estado;
  log(`   conectado a la instancia ${e.nodo}, líder ${e.lider}, ${e.algoritmo}, corrida ${e.corrida}, confirmado #${e.indiceConfirmado}, recibido #${modelo.ultimo}`);
  assert.equal(e.nodo, NODO_INICIAL);
  assert.deepEqual([...modelo.camaras], [[1, 'Puerta'], [2, 'Patio']]);
  assert.equal(modelo.sinteticas, 3);
  assert.equal(modelo.manuales[0].texto, 'prueba de integración 1');
  assert.equal(modelo.filas.length, 0, 'las DETECTION sintéticas no son filas');
  log(`   catálogo: cámaras ${[...modelo.camaras.values()]}; ${modelo.sinteticas} DETECTION sintéticas contadas; registro manual "${modelo.manuales[0].texto}"`);

  // ---------------------------------------------------------------- 6) en vivo
  log('6) entradas en vivo: 3 DETECTION sintéticas + CAMERA_ADD');
  const antes = modelo.ultimo;
  for (let i = 3; i < 6; i++) await extra.enviar(E.TipoEntrada.DETECTION, sintetica(i));
  const ultimaVivo = await prop.enviar(E.TipoEntrada.CAMERA_ADD, E.codificarAltaCamara(3, 'http://127.0.0.1:9/garaje', 'Garaje'));
  await esperar(() => modelo.ultimo === ultimaVivo, 5000, 'EVENT en vivo');
  assert.equal(modelo.ultimo, antes + 4);
  assert.equal(modelo.camaras.get(3), 'Garaje');
  log(`   llegaron los EVENT #${antes + 1}..#${modelo.ultimo} por la instancia ${sesion.estado.nodo}; cámaras: ${[...modelo.camaras.values()]}`);

  // ---------------------------------------------------------------- 7) failover
  const victima = sesion.estado.nodo;
  log(`7) failover: se mata la instancia ${victima} a la que está conectado el vigilante`);
  const tMuerte = Date.now();
  const muerto = new Promise((r) => nodos[victima - 1].proc.once('exit', r));
  matarArbol(nodos[victima - 1].proc);
  await muerto; // kill() es asíncrono: hasta que el proceso sale, la instancia sigue atendiendo
  log(`   proceso de la instancia ${victima} terminado (${Date.now() - tMuerte} ms)`);
  const siguientes = [];
  for (let i = 6; i < 11; i++) siguientes.push(await extra.enviar(E.TipoEntrada.DETECTION, sintetica(i)));
  siguientes.push(await prop.enviar(E.TipoEntrada.MANUAL_ENTRY, E.codificarManual('prueba de integración 2 (tras la caída)')));
  siguientes.push(await prop.enviar(E.TipoEntrada.CAMERA_REMOVE, new Uint8Array([0, 2]))); // quita la cámara 2
  const total = siguientes.at(-1);
  log(`   se confirmaron ${siguientes.length} entradas más sin la instancia ${victima} (#${siguientes[0]}..#${total})`);
  await esperar(() => modelo.ultimo === total, 15000, 'el vigilante llega al último índice por otra instancia');
  const tRecup = Date.now() - tMuerte;
  e = sesion.estado;
  assert.notEqual(e.nodo, victima);
  log(`   el vigilante sigue conectado a la instancia ${e.nodo}; llegó a #${modelo.ultimo} ${tRecup} ms después de la caída`);

  // ninguna entrada perdida ni repetida
  const nuevas = aplicadas.filter((a) => a.nuevo).map((a) => a.i);
  const repetidas = aplicadas.filter((a) => !a.nuevo).length;
  assert.deepEqual(nuevas, Array.from({ length: total }, (_, k) => k + 1), 'cada índice se aplicó una sola vez y en orden');
  log(`   índices aplicados: 1..${total}, cada uno exactamente una vez, en orden (entregas repetidas descartadas por el modelo: ${repetidas})`);
  assert.equal(modelo.sinteticas, 11);
  assert.equal(modelo.manuales.length, 2);
  assert.deepEqual([...modelo.camaras.keys()].sort(), [1, 3], 'la cámara 2 se retiró tras la caída');
  log(`   estado final: ${modelo.sinteticas} sintéticas, ${modelo.manuales.length} registros manuales, cámaras ${[...modelo.camaras.values()]}`);
  const porNodo = [...new Set(estados.filter((s) => s.conectado).map((s) => s.nodo))];
  log(`   instancias por las que pasó el vigilante: ${porNodo.join(' -> ')}`);
  const reconectado = estados.find((s) => s.conectado && s.nodo !== victima && s.t > tMuerte);
  log(`   el vigilante quedó conectado a la instancia ${reconectado.nodo} ${reconectado.t - tMuerte} ms después de la caída (índice local #${reconectado.indiceLocal})`);

  // el canal de archivos también sigue funcionando sin la instancia caída
  const otra = await new CanalArchivos({ fabrica, nodos: () => cfgWeb.nodos, preferido: () => victima, plazoMs: 4000 }).obtener(idFrame);
  assert.equal(aHex(otra), aHex(png));
  log(`   FILE_GET con la instancia ${victima} caída como preferida: el canal pasó a otra y devolvió el frame intacto`);

  await sesion.cerrar();
  canal.cerrar();
  prop.cerrar();
  extra.cerrar();
  log('TODO CORRECTO');
}

const reloj = setTimeout(() => {
  console.error('tiempo total agotado');
  for (const p of procesos) matarArbol(p.proc);
  process.exit(2);
}, 120000);

principal().then(
  () => {
    clearTimeout(reloj);
    process.exit(0);
  },
  (e) => {
    console.error('FALLÓ:', e && e.stack ? e.stack : e);
    for (const p of procesos) console.error(`--- ${p.nombre}: ${p.salida.slice(-6).join('\n    ')}`);
    clearTimeout(reloj);
    for (const p of procesos) matarArbol(p.proc);
    process.exit(1);
  }
);

