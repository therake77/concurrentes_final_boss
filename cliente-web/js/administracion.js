// Acciones de administración (papel 4 de interfaces.md §2): registrar y quitar cámaras (`SUBMIT` de `CAMERA_ADD` y
// `CAMERA_REMOVE`, maquina-estados.md §2.6 y §2.7) y activar un modelo ya importado en los AIController
// (`MODEL_ACTIVATE`, interfaces.md §2.6). El servidor no distingue papeles: cualquier cliente puede hacerlo.
//
// Cada acción abre su propia conexión al puerto de clientes (no la del vigilante, para no mezclar sus plazos con el
// latido de la sesión), sigue los REDIRECT, y ante ERROR 5 o una instancia caída prueba la siguiente. Otro ERROR es
// definitivo y se lanza como ErrorRemoto. Un reintento repite exactamente la misma entrada (misma clave origen+seq),
// así que nunca se aplica dos veces.
//
// Sin DOM: corre igual en el navegador y en Node. Un solo hilo (bucle de eventos): no hay candados.

import { Tipos, ErrorRemoto, CodigoError, submit, modelActivate, modelActivateOk, indice as decodificarIndice, redirect } from './mensajes.js';
import * as E from './entradas.js';
import { Conexion, ErrorTiempo } from './conexion.js';

export const TipoModelo = Object.freeze({ DETECTOR: 1, EMBEDDINGS: 2 });

const CODIFICADOR = new TextEncoder();

/** Texto para el usuario de un código de ERROR (interfaces.md §1.2 y maquina-estados.md §3). */
export function explicarError(codigo) {
  switch (codigo) {
    case 1:
      return 'petición mal formada';
    case 5:
      return 'sin quórum o líder desconocido';
    case 10:
      return 'ningún AIController tiene ese modelo: primero hay que importarlo (aicontroller importar)';
    case 12:
      return 'tipo de entrada no permitido a clientes';
    case 23:
      return 'el subsistema de IA no está disponible';
    case 30:
      return 'entrada mal formada';
    case 31:
      return 'valor fuera de rango';
    case 32:
      return 'ya existe: la cámara ya está registrada o el modelo ya es el vigente';
    case 33:
      return 'no existe: la cámara no está registrada';
    case 34:
      return 'versión obsoleta: el modelo cambió mientras tanto';
    case 35:
      return 'galería desactualizada: se dio de alta alguien mientras tanto; reintentar';
    case 99:
      return 'error interno del servidor';
    default:
      return `error ${codigo}`;
  }
}

/** Valida los campos de `CAMERA_ADD` como la máquina de estados (§2.6). Devuelve el problema o null. */
export function validarCamara(id, nombre, url) {
  if (!Number.isInteger(id) || id < 1 || id > 65535) return 'El número de cámara va de 1 a 65535.';
  const n = CODIFICADOR.encode(nombre).length;
  if (n < 1 || n > 60) return 'El nombre debe tener de 1 a 60 bytes.';
  const u = CODIFICADOR.encode(url).length;
  if (u < 1 || u > 200) return 'La URL debe tener de 1 a 200 bytes.';
  if (!url.startsWith('http://')) return 'La URL debe empezar por http:// (por ejemplo http://192.168.50.21:8081/video).';
  return null;
}

/** El menor número de cámara libre. */
export function siguienteCamaraLibre(ocupadas) {
  let n = 1;
  while (ocupadas.has(n)) n++;
  return n;
}

/**
 * Cabecera de un archivo CUBW (interfaces.md §7.1): magic "CUBW", versión y tipo de modelo, int32 big-endian.
 * @returns {{version:number, tipo:number}}
 */
export function cabeceraCubw(bytes) {
  if (bytes.length < 12 || String.fromCharCode(bytes[0], bytes[1], bytes[2], bytes[3]) !== 'CUBW') {
    throw new Error('no es un archivo CUBW');
  }
  const v = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  return { version: v.getInt32(4), tipo: v.getInt32(8) };
}

/** La instancia respondió REDIRECT hacia otra. */
class Redireccion extends Error {
  constructor(idNodo) {
    super(`redirigido a la instancia ${idNodo}`);
    this.idNodo = idNodo;
  }
}

export class Administrador {
  /**
   * @param {object} p
   * @param {Function} p.fabrica          fábrica de túneles (ver conexion.js)
   * @param {() => number[]} p.nodos      ids de las instancias conocidas
   * @param {() => number} p.preferido    instancia a la que pedir primero (la de la sesión)
   * @param {string} p.idCliente          `web-<8 hex>`
   * @param {number} [p.plazoMs]          plazo de una acción completa, con reintentos
   * @param {number} [p.plazoModeloMs]    ídem para MODEL_ACTIVATE (el nodo recalcula la galería antes de responder)
   * @param {number} [p.pausaMs]          pausa entre instancias
   */
  constructor({ fabrica, nodos, preferido, idCliente, plazoMs = 20000, plazoModeloMs = 120000, pausaMs = 200 }) {
    this.fabrica = fabrica;
    this.nodos = nodos;
    this.preferido = preferido;
    this.plazoMs = plazoMs;
    this.plazoModeloMs = plazoModeloMs;
    this.pausaMs = pausaMs;
    // Clave de idempotencia (interfaces.md §2.1): origen = <idCliente>-<arranqueMs>, seq desde 1.
    this.origen = `${idCliente}-${Date.now()}`;
    this.seq = 0;
  }

  /** `CAMERA_ADD`. @returns {Promise<number>} índice de la entrada confirmada */
  agregarCamara(id, nombre, url) {
    const problema = validarCamara(id, nombre, url);
    if (problema) return Promise.reject(new Error(problema));
    return this._proponer(E.TipoEntrada.CAMERA_ADD, E.codificarAltaCamara(id, url, nombre));
  }

  /** `CAMERA_REMOVE`. @returns {Promise<number>} índice de la entrada confirmada */
  quitarCamara(id) {
    if (!Number.isInteger(id) || id < 1 || id > 65535) return Promise.reject(new Error('El número de cámara va de 1 a 65535.'));
    return this._proponer(E.TipoEntrada.CAMERA_REMOVE, E.codificarBajaCamara(id));
  }

  /**
   * `MODEL_ACTIVATE` de un modelo ya guardado en los AIController.
   * @returns {Promise<{indice:number, version:number}>}
   */
  async activarModelo(tipo, sha) {
    if (tipo !== TipoModelo.DETECTOR && tipo !== TipoModelo.EMBEDDINGS) throw new Error('tipo de modelo desconocido');
    if (!(sha instanceof Uint8Array) || sha.length !== 32) throw new Error('el SHA-256 debe tener 32 bytes');
    const r = await this._pedir(Tipos.MODEL_ACTIVATE, (reqId) => modelActivate(reqId, tipo, sha), this.plazoModeloMs);
    const ok = modelActivateOk(r.carga);
    return { indice: ok.indice, version: ok.version };
  }

  async _proponer(tipoEntrada, cuerpo) {
    const entrada = E.codificarSobre(tipoEntrada, this.origen, ++this.seq, cuerpo);
    const r = await this._pedir(Tipos.SUBMIT, (reqId) => submit(reqId, entrada), this.plazoMs);
    return decodificarIndice(r.carga).indice;
  }

  /** Una petición con failover; devuelve la trama de respuesta. */
  async _pedir(tipo, construir, plazoMs) {
    const fin = Date.now() + plazoMs;
    const nodos = () => {
      const lista = this.nodos();
      return lista.length > 0 ? lista : [this.preferido()];
    };
    let nodo = this.preferido();
    let ultimo = null;
    while (Date.now() < fin) {
      let c = null;
      try {
        c = await Conexion.abrir(this.fabrica, nodo, 'clientes', Math.max(1000, fin - Date.now()));
        // REDIRECT no lleva reqId: la conexión lo entrega por alOtra.
        const redir = new Promise((_, rechazar) => {
          c.alOtra = (t) => {
            if (t.tipo === Tipos.REDIRECT) rechazar(new Redireccion(redirect(t.carga).idNodo));
          };
        });
        redir.catch(() => {});
        return await Promise.race([c.pedir(tipo, construir, Math.max(1000, fin - Date.now())), redir]);
      } catch (e) {
        if (e instanceof Redireccion && nodos().includes(e.idNodo) && e.idNodo !== nodo) {
          nodo = e.idNodo;
          continue;
        }
        if (e instanceof ErrorRemoto && e.codigo !== CodigoError.SIN_QUORUM) throw e;
        ultimo = e;
        const lista = nodos();
        nodo = lista[(lista.indexOf(nodo) + 1) % lista.length];
        await new Promise((r) => setTimeout(r, this.pausaMs));
      } finally {
        if (c) c.cerrar('fin de la acción');
      }
    }
    throw new ErrorTiempo(`ninguna instancia confirmó la acción a tiempo${ultimo ? ` (último: ${ultimo.message})` : ''}`);
  }
}
