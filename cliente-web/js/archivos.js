// Lectura de frames del almacén por su SHA-256 (interfaces.md §2.4, `FILE_GET` 0x72 -> `FILE_DATA` 0x73 o `ERROR 10`)
// y caché acotada. El almacén vive en el puerto de archivos de cada nodo: la pasarela lo alcanza con
// `GET /api/conectar?nodo=<id>&puerto=archivos`, un túnel distinto del de clientes.
//
// Cualquier nodo sirve cualquier trozo (si no lo tiene, lo pide a los demás), así que este canal tiene su propio
// failover: abre el túnel hacia la instancia preferida (la de la sesión) y, si falla, hacia las otras.

import { Tipos, ErrorRemoto, CodigoError, fileGet, fileData } from './mensajes.js';
import { Conexion } from './conexion.js';
import { aHex, deHex, iguales } from './trama.js';
import { sha256 } from './sha256.js';

/** Ningún nodo tiene el trozo (ERROR 10). */
export class NoEncontrado extends Error {
  constructor(sha) {
    super(`el almacén no tiene ${sha}`);
    this.name = 'NoEncontrado';
  }
}

/** Los datos recibidos no coinciden con el SHA-256 pedido. */
export class ErrorIntegridad extends Error {
  constructor(sha) {
    super(`los datos de ${sha} no coinciden con su SHA-256`);
    this.name = 'ErrorIntegridad';
  }
}

/** Caché LRU acotada por cantidad de entradas y por bytes (los frames son JPEG de decenas de KB). */
export class CacheLRU {
  constructor(maxEntradas = 64, maxBytes = 16 * 1024 * 1024) {
    this.maxEntradas = maxEntradas;
    this.maxBytes = maxBytes;
    this.mapa = new Map(); // el orden de inserción es el de uso: lo más viejo primero
    this.bytes = 0;
  }

  get(clave) {
    if (!this.mapa.has(clave)) return undefined;
    const v = this.mapa.get(clave);
    this.mapa.delete(clave);
    this.mapa.set(clave, v);
    return v;
  }

  has(clave) {
    return this.mapa.has(clave);
  }

  set(clave, datos) {
    if (this.mapa.has(clave)) {
      this.bytes -= this.mapa.get(clave).length;
      this.mapa.delete(clave);
    }
    this.mapa.set(clave, datos);
    this.bytes += datos.length;
    while (this.mapa.size > 1 && (this.mapa.size > this.maxEntradas || this.bytes > this.maxBytes)) {
      const [k, v] = this.mapa.entries().next().value;
      this.mapa.delete(k);
      this.bytes -= v.length;
    }
  }

  get size() {
    return this.mapa.size;
  }
}

export class CanalArchivos {
  /**
   * @param {object} p
   * @param {Function} p.fabrica        fábrica de túneles (ver conexion.js)
   * @param {() => number[]} p.nodos    ids de las instancias conocidas
   * @param {() => number} p.preferido  instancia a la que conectar primero
   * @param {number} [p.plazoMs]
   * @param {number} [p.maxEnVuelo]     peticiones simultáneas
   */
  constructor({ fabrica, nodos, preferido, plazoMs = 8000, maxEnVuelo = 4 }) {
    this.fabrica = fabrica;
    this.nodos = nodos;
    this.preferido = preferido;
    this.plazoMs = plazoMs;
    this.maxEnVuelo = maxEnVuelo;
    this.conn = null;
    this._abriendo = null;
    this._enVuelo = 0;
    this._espera = [];
    this.cerrado = false;
  }

  cerrar() {
    this.cerrado = true;
    if (this.conn) this.conn.cerrar('local');
    this.conn = null;
  }

  /**
   * Trae el trozo cuyo SHA-256 es `shaHex` y verifica que lo sea.
   * @returns {Promise<Uint8Array>}
   * @throws {NoEncontrado} si ningún nodo lo tiene; otras fallas si no hubo ninguna instancia alcanzable
   */
  async obtener(shaHex) {
    await this._turno();
    try {
      const id = deHex(shaHex);
      const orden = [this.preferido(), ...this.nodos().filter((n) => n !== this.preferido())];
      let ultimo = null;
      for (const nodo of orden) {
        if (this.cerrado) break;
        try {
          const c = await this._conexion(nodo);
          const t = await c.pedir(Tipos.FILE_GET, (r) => fileGet(r, id), this.plazoMs);
          const d = fileData(t.carga);
          if (!iguales(d.id, id) || !iguales(sha256(d.datos), id)) throw new ErrorIntegridad(shaHex);
          return d.datos;
        } catch (e) {
          if (e instanceof ErrorRemoto && e.codigo === CodigoError.BLOB_NO_ENCONTRADO) throw new NoEncontrado(shaHex);
          if (e instanceof ErrorIntegridad) throw e;
          ultimo = e;
          if (this.conn) this.conn.cerrar('falla'); // la próxima petición abre otro túnel
        }
      }
      throw ultimo || new Error('canal de archivos cerrado');
    } finally {
      this._liberar();
    }
  }

  _turno() {
    if (this._enVuelo < this.maxEnVuelo) {
      this._enVuelo++;
      return Promise.resolve();
    }
    return new Promise((resolver) => this._espera.push(resolver));
  }

  _liberar() {
    const siguiente = this._espera.shift();
    if (siguiente) siguiente(); // el turno pasa directo al que espera
    else this._enVuelo--;
  }

  async _conexion(nodo) {
    if (this.conn && !this.conn.cerrada) return this.conn;
    if (!this._abriendo) {
      this._abriendo = Conexion.abrir(this.fabrica, nodo, 'archivos', this.plazoMs)
        .then((c) => {
          this.conn = c;
          return c;
        })
        .finally(() => {
          this._abriendo = null;
        });
    }
    return this._abriendo;
  }
}

export { aHex };
