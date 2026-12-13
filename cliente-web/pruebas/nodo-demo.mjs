// Demostración del cliente web SIN cámaras ni clúster: levanta N "nodos" de mentira por sockets TCP que hablan el
// protocolo de clientes y de archivos de verdad (CATALOG, HISTORY, SUBSCRIBE, EVENT, FILE_GET, PING, STATE_REQ),
// con un log que se va llenando de DETECTION con rostros, nombres, cámaras y frames PNG generados al vuelo. Sirve para
// ver la interfaz con filas reales (el SUBMIT de un cliente solo admite DETECTION sintéticas, interfaces.md §2.2, y las
// reales vienen de las cámaras) y para probar el failover a mano. Los frames de verdad son JPEG de las cámaras.
//
//   node pruebas/nodo-demo.mjs [--nodos 3] [--cada 2500] [--pasarela 8080] [--sin-historial]
//
// Con --pasarela <puerto> arranca también la pasarela de mainserver-java (build/classes) sirviendo cliente-web y
// escribe la URL. Sin ella, imprime la línea de comando. Comandos por la entrada estándar:
//   matar <id>      cierra la instancia (y sus túneles): el vigilante debe pasar a otra
//   revivir <id>    la vuelve a abrir
//   salir
//
// No es parte del sistema ni del zip de entrega más allá de esta carpeta de pruebas.

import net from 'node:net';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import readline from 'node:readline';
import { spawn } from 'node:child_process';

import { ClusterFalso } from './falsos.mjs';
import { frameDePrueba } from './imagen.mjs';
import { matarArbol } from './procesos.mjs';
import { codificarTrama } from '../js/trama.js';
import { sha256 } from '../js/sha256.js';
import * as E from '../js/entradas.js';

const RAIZ_WEB = path.resolve(import.meta.dirname, '..');
const CLASES = path.resolve(RAIZ_WEB, '../mainserver-java/build/classes');
const args = process.argv.slice(2);
const opcion = (n, por) => (args.includes(n) ? args[args.indexOf(n) + 1] : por);
const N = Number(opcion('--nodos', '3'));
const CADA = Number(opcion('--cada', '2500'));
const PUERTO_WEB = opcion('--pasarela', null);

const cluster = new ClusterFalso(Array.from({ length: N }, (_, i) => i + 1), 'demo');
let semilla = 1;
const PERSONAS = ['Ana', 'Beto', 'Carla'];
const TONOS = [[224, 172, 140], [198, 134, 100], [241, 194, 160], [141, 85, 60]];

function propuesta(tipo, cuerpo, origen = 'demo-1') {
  return cluster.agregar(E.codificarSobre(tipo, origen, ++semilla, cuerpo));
}

function nuevaDeteccion(horaMs) {
  const k = 1 + Math.floor(Math.random() * 3); // 1 a 3 rostros
  const rostros = [];
  for (let i = 0; i < k; i++) {
    const ancho = 50 + Math.floor(Math.random() * 40);
    rostros.push({
      x: 10 + i * 100 + Math.floor(Math.random() * 15),
      y: 40 + Math.floor(Math.random() * 90),
      ancho,
      alto: Math.round(ancho * 1.2),
      tono: TONOS[Math.floor(Math.random() * TONOS.length)],
    });
  }
  const png = frameDePrueba(320, 240, rostros, semilla);
  cluster.poner(png);
  const camara = 1 + Math.floor(Math.random() * 2);
  const cuerpo = E.codificarDeteccion({
    instancia: 1 + Math.floor(Math.random() * N),
    camara,
    horaMs,
    versionModelo: 1,
    frame: sha256(png),
    cajas: rostros.map((r) => ({
      x: r.x,
      y: r.y,
      ancho: r.ancho,
      alto: r.alto,
      persona: Math.random() < 0.3 ? 0 : 1 + Math.floor(Math.random() * PERSONAS.length),
      similitud: 0.55 + Math.random() * 0.4,
    })),
  });
  return propuesta(E.TipoEntrada.DETECTION, cuerpo, `ms${1 + Math.floor(Math.random() * N)}-1`);
}

// historial inicial
propuesta(E.TipoEntrada.CAMERA_ADD, E.codificarAltaCamara(1, 'http://127.0.0.1:9/puerta', 'Puerta'), 'admin-1');
propuesta(E.TipoEntrada.CAMERA_ADD, E.codificarAltaCamara(2, 'http://127.0.0.1:9/patio', 'Patio'), 'admin-1');
for (const n of PERSONAS) propuesta(E.TipoEntrada.PERSON_ADD, new Uint8Array([0, n.length, ...Buffer.from(n), 0, 0]), 'ms1-1');
propuesta(E.TipoEntrada.MANUAL_ENTRY, E.codificarManual('Entrada de prueba escrita a mano'), 'and-1a2b3c4d-1');
if (!args.includes('--sin-historial')) {
  for (let i = 0; i < 12; i++) nuevaDeteccion(Date.now() - (12 - i) * 20000);
}
// un frame que el almacén no tiene (la miniatura debe quedar con la marca de error y el clic avisar)
{
  const cuerpo = E.codificarDeteccion({
    instancia: 1, camara: 1, horaMs: Date.now() - 5000, versionModelo: 1, frame: sha256(new TextEncoder().encode('no existe')),
    cajas: [{ x: 20, y: 20, ancho: 40, alto: 40, persona: 2, similitud: 0.9 }],
  });
  propuesta(E.TipoEntrada.DETECTION, cuerpo, 'ms2-1');
}

// ------------------------------------------------------------------ TCP

const puertos = [];
const servidores = new Map(); // `${id}:${puerto}` -> {server, sockets}

function escuchar(id, nombre, puerto) {
  const nodo = cluster.nodo(id);
  const sockets = new Set();
  const server = net.createServer((s) => {
    if (!nodo.vivo) return s.destroy();
    sockets.add(s);
    s.setNoDelay(true);
    const t = nodo.abrir(nombre, (tr) => s.writable && s.write(codificarTrama(tr.tipo, tr.carga)), () => s.destroy());
    s.on('data', (d) => {
      try {
        t.enviar(new Uint8Array(d));
      } catch (e) {
        s.destroy();
      }
    });
    s.on('close', () => {
      sockets.delete(s);
      t.cerrar();
    });
    s.on('error', () => {});
  });
  server.listen(puerto, '127.0.0.1');
  servidores.set(`${id}:${nombre}`, { server, sockets, puerto });
}

function libre() {
  return new Promise((resolver) => {
    const s = net.createServer();
    s.listen(0, '127.0.0.1', () => {
      const { port } = s.address();
      s.close(() => resolver(port));
    });
  });
}

const lineas = [];
for (let id = 1; id <= N; id++) {
  const p = { clientes: await libre(), consenso: await libre(), archivos: await libre() };
  puertos.push(p);
  escuchar(id, 'clientes', p.clientes);
  escuchar(id, 'archivos', p.archivos);
  lineas.push(`node.${id}=127.0.0.1:${p.clientes}:${p.consenso}:${p.archivos}`);
}
lineas.push('client.connect.timeout=1000', 'client.request.timeout=3000');
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'vigia-demo-'));
const cfg = path.join(tmp, 'cluster-demo.properties');
fs.writeFileSync(cfg, lineas.join('\n') + '\n');
console.log(`nodos de demostración: ${N} (corrida "demo"), configuración en ${cfg}`);

let pasarela = null;
if (PUERTO_WEB) {
  pasarela = spawn('java', ['-cp', CLASES, 'mainserver.pasarela.Main', '--config', cfg, '--port', PUERTO_WEB, '--static', RAIZ_WEB], { stdio: 'inherit' });
  console.log(`abre http://127.0.0.1:${PUERTO_WEB}/`);
} else {
  console.log(`pasarela: java -cp ${CLASES} mainserver.pasarela.Main --config ${cfg} --port 8080 --static ${RAIZ_WEB}`);
}

const reloj = setInterval(() => {
  const i = nuevaDeteccion(Date.now());
  console.log(`DETECTION #${i}`);
}, CADA);

function matarInstancia(id) {
  cluster.nodo(id).matar();
  for (const nombre of ['clientes', 'archivos']) for (const s of servidores.get(`${id}:${nombre}`).sockets) s.destroy();
  console.log(`instancia ${id} caída`);
}

// --matar-en <ms>: ese tiempo después de que se conecte el primer cliente, cae la instancia a la que está conectado
// (para probar el failover sin teclado)
if (opcion('--matar-en', null)) {
  const espera = setInterval(() => {
    const n = [...cluster.nodos.values()].find((x) => x.vivo && x.tuneles.size > 0);
    if (!n) return;
    clearInterval(espera);
    setTimeout(() => matarInstancia(n.id), Number(opcion('--matar-en', '0')));
  }, 200);
}

function apagar() {
  clearInterval(reloj);
  if (pasarela) matarArbol(pasarela);
  process.exit(0);
}

const rl = readline.createInterface({ input: process.stdin });
rl.on('line', (l) => {
  const [cmd, a] = l.trim().split(/\s+/);
  const id = Number(a);
  if (cmd === 'matar' && cluster.nodo(id)) {
    matarInstancia(id);
  } else if (cmd === 'revivir' && cluster.nodo(id)) {
    cluster.nodo(id).revivir();
    console.log(`instancia ${id} de vuelta`);
  } else if (cmd === 'salir') {
    apagar();
  }
});
rl.on('close', () => {
  if (!PUERTO_WEB) return; // sin pasarela propia, queda en marcha hasta Ctrl+C
});
process.on('SIGINT', apagar);
