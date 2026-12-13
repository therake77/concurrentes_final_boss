// Cliente del túnel de la pasarela (misma API que usa el SDK del navegador de Dog Messenger, pasarela-web.md §5).
// Un navegador no abre sockets TCP y el enunciado prohíbe WebSocket: la pasarela escrita a mano abre un socket al
// nodo y lo parte en dos mitades.
//   bajada: GET /api/conectar?nodo=<id>&puerto=clientes|archivos  ->  text/event-stream; cada trama completa del nodo
//           llega como `event: trama` con la trama entera en base64; `event: abierto` trae el id del túnel y
//           `event: cerrado` el motivo.
//   subida: POST /api/tunel/<id> con una o más tramas completas en binario (204 = entregadas al nodo).
//
// La bajada se lee con fetch y un lector de flujo (en lugar de EventSource) para que el mismo módulo corra en el
// navegador y en Node (las pruebas de integración). Una reconexión automática de EventSource abriría otro túnel con
// otro id, así que aquí nunca hay reconexión implícita: quien usa el túnel decide.
//
// Hilos: ninguno propio; todo es asíncrono sobre el bucle de eventos. Un solo POST a la vez por túnel (el orden de
// las tramas es el orden del código); las tramas que se acumulan mientras tanto van juntas en el siguiente POST.

import { Acumulador, concatenar, MalFormada } from './trama.js';

/** Falla al abrir o usar un túnel. `estado` es el código HTTP (0 si no hubo respuesta). */
export class ErrorTunel extends Error {
  constructor(estado, mensaje) {
    super(mensaje);
    this.name = 'ErrorTunel';
    this.estado = estado;
  }
}

const MAX_BODY_POR_OMISION = 2097152; // web.maxBody

export function deBase64(texto) {
  const bin = atob(texto);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

/** `GET /api/config`: líneas `clave=valor`. Devuelve {nodos: number[], plazoConexionMs, plazoPeticionMs}. */
export async function cargarConfig(base, fetchImpl = fetch) {
  const r = await fetchImpl(`${base}/api/config`, { cache: 'no-store' });
  if (!r.ok) throw new ErrorTunel(r.status, `/api/config respondió ${r.status}`);
  const kv = {};
  for (const linea of (await r.text()).split('\n')) {
    const i = linea.indexOf('=');
    if (i > 0) kv[linea.slice(0, i).trim()] = linea.slice(i + 1).trim();
  }
  const nodos = (kv.nodos || '')
    .split(',')
    .map((s) => parseInt(s, 10))
    .filter((n) => Number.isInteger(n) && n > 0);
  return {
    nodos,
    plazoConexionMs: parseInt(kv['client.connect.timeout'], 10) || 3000,
    plazoPeticionMs: parseInt(kv['client.request.timeout'], 10) || 5000,
  };
}

/**
 * Abre un túnel y espera el evento `abierto`.
 *
 * @param {object} p
 * @param {string} p.base       origen de la pasarela, sin barra final ('' en el navegador: rutas relativas)
 * @param {number} p.nodo       id del nodo (el navegador nunca ve hosts ni puertos)
 * @param {'clientes'|'archivos'} p.puerto
 * @param {(t: {tipo:number, carga:Uint8Array}) => void} p.alTrama   una llamada por trama, en orden
 * @param {(motivo: string) => void} p.alCierre   una sola vez: 'nodo', 'protocolo', 'escritura', 'cliente', 'fin',
 *                                                'error' o 'local'
 * @returns {Promise<{id:string, enviar:(trama:Uint8Array)=>void, cerrar:()=>void, cerrado:boolean}>}
 */
export async function abrirTunel({ base, nodo, puerto, alTrama, alCierre, fetchImpl = fetch, maxBody = MAX_BODY_POR_OMISION }) {
  const ctl = new AbortController();
  let resp;
  try {
    resp = await fetchImpl(`${base}/api/conectar?nodo=${nodo}&puerto=${puerto}`, {
      signal: ctl.signal,
      cache: 'no-store',
      headers: { Accept: 'text/event-stream' },
    });
  } catch (e) {
    throw new ErrorTunel(0, `no se pudo contactar a la pasarela: ${e && e.message}`);
  }
  if (!resp.ok) {
    let texto = '';
    try {
      texto = (await resp.text()).trim();
    } catch (e) {
      // sin cuerpo
    }
    throw new ErrorTunel(resp.status, texto || `HTTP ${resp.status}`);
  }

  const t = {
    id: null,
    cerrado: false,
    cola: [],
    enviando: false,
    enviar(trama) {
      if (t.cerrado) throw new ErrorTunel(0, 'túnel cerrado');
      t.cola.push(trama);
      void t._bombear();
    },
    cerrar() {
      terminar('local');
    },
    async _bombear() {
      if (t.enviando) return;
      t.enviando = true;
      try {
        while (t.cola.length > 0 && !t.cerrado) {
          // juntar tramas completas hasta web.maxBody (siempre al menos una)
          const lote = [t.cola.shift()];
          let total = lote[0].length;
          while (t.cola.length > 0 && total + t.cola[0].length <= maxBody) {
            total += t.cola[0].length;
            lote.push(t.cola.shift());
          }
          const r = await fetchImpl(`${base}/api/tunel/${t.id}`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/octet-stream' },
            body: lote.length === 1 ? lote[0] : concatenar(lote),
            cache: 'no-store',
          });
          if (r.status !== 204) {
            try {
              await r.text();
            } catch (e) {
              // sin cuerpo
            }
            terminar('escritura');
            return;
          }
        }
      } catch (e) {
        terminar('escritura');
      } finally {
        t.enviando = false;
      }
    },
  };

  let avisado = false;
  function terminar(motivo) {
    if (t.cerrado) return;
    t.cerrado = true;
    t.cola.length = 0;
    if (t.id) {
      try {
        // Cierra el túnel en la pasarela sin esperar (si el SSE ya se fue, responde 404 y da igual).
        Promise.resolve(fetchImpl(`${base}/api/tunel/${t.id}`, { method: 'DELETE', cache: 'no-store' })).then(
          (r) => r.text().catch(() => ''),
          () => {}
        );
      } catch (e) {
        // sin pasarela
      }
    }
    ctl.abort();
    if (!avisado) {
      avisado = true;
      if (t.id) alCierre(motivo); // un túnel que nunca llegó a abrirse lo informa la promesa rechazada
    }
  }

  // Lector del SSE: abre la promesa en cuanto llega `abierto`; el resto sigue en segundo plano.
  await new Promise((resolver, rechazar) => {
    let abierto = false;
    const acumulador = new Acumulador();
    const lector = resp.body.getReader();
    const texto = new TextDecoder();
    let buf = '';

    function evento(nombre, datos) {
      if (nombre === 'abierto') {
        t.id = datos;
        abierto = true;
        resolver();
      } else if (nombre === 'trama') {
        let tramas;
        try {
          tramas = acumulador.empujar(deBase64(datos));
        } catch (e) {
          terminar(e instanceof MalFormada ? 'protocolo' : 'error');
          return;
        }
        for (const tr of tramas) {
          if (t.cerrado) return;
          alTrama(tr);
        }
      } else if (nombre === 'cerrado') {
        terminar(datos || 'nodo');
      }
    }

    (async () => {
      try {
        for (;;) {
          const { value, done } = await lector.read();
          if (done) break;
          buf += texto.decode(value, { stream: true });
          let i;
          while ((i = buf.indexOf('\n\n')) >= 0) {
            const bloque = buf.slice(0, i);
            buf = buf.slice(i + 2);
            let nombre = 'message';
            const datos = [];
            for (const linea of bloque.split('\n')) {
              if (linea.startsWith(':')) continue; // comentario (latido de la pasarela)
              if (linea.startsWith('event:')) nombre = linea.slice(6).trim();
              else if (linea.startsWith('data:')) datos.push(linea.slice(5).trimStart());
            }
            if (datos.length > 0 || nombre !== 'message') evento(nombre, datos.join('\n'));
          }
        }
        if (!abierto) rechazar(new ErrorTunel(0, 'la pasarela cerró antes de abrir el túnel'));
        terminar('fin');
      } catch (e) {
        if (!abierto) rechazar(new ErrorTunel(0, `error leyendo el túnel: ${e && e.message}`));
        terminar(t.cerrado ? 'local' : 'error');
      }
    })();
  });
  return t;
}
