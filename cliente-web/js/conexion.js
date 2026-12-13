// Una conexión lógica a un puerto de un nodo (por un túnel de la pasarela): correlaciona cada respuesta con su
// petición por `reqId` (interfaces.md §1), aplica plazos y reparte lo que no es respuesta (EVENT, PONG, ...).
// El túnel viene de una fábrica inyectada: en el navegador y en las pruebas de integración es `abrirTunel` de
// transporte.js; en las pruebas unitarias, un clúster falso en memoria.
//
// Todo corre en el bucle de eventos (un solo hilo): no hay candados. Las tramas de un túnel llegan en orden y
// `alEvento` se invoca de forma síncrona, así que un EVENT que sigue a un SUBSCRIBE_OK nunca se adelanta a él.

import { Tipos, ErrorRemoto, RESPUESTAS_CON_REQID, error as decodificarError, evento as decodificarEvento } from './mensajes.js';
import { Lector, codificarTrama, MalFormada } from './trama.js';

/** La petición no recibió respuesta en el plazo. */
export class ErrorTiempo extends Error {
  constructor(mensaje) {
    super(mensaje);
    this.name = 'ErrorTiempo';
  }
}

/** La conexión se cerró con peticiones pendientes. */
export class ErrorCerrado extends Error {
  constructor(motivo) {
    super(`conexión cerrada (${motivo})`);
    this.name = 'ErrorCerrado';
    this.motivo = motivo;
  }
}

export class Conexion {
  /**
   * @param {(p:{nodo:number, puerto:string, alTrama:Function, alCierre:Function}) => Promise<{enviar:Function, cerrar:Function}>} fabrica
   */
  static async abrir(fabrica, nodo, puerto, plazoMs = 5000) {
    const c = new Conexion(nodo, puerto, plazoMs);
    c.tunel = await fabrica({
      nodo,
      puerto,
      alTrama: (t) => c._trama(t),
      alCierre: (m) => c._cierre(m),
    });
    // El túnel pudo cerrarse mientras se esperaba el `abierto`.
    if (c.cerrada) c.tunel.cerrar();
    return c;
  }

  constructor(nodo, puerto, plazoMs) {
    this.nodo = nodo;
    this.puerto = puerto;
    this.plazoMs = plazoMs;
    this.tunel = null;
    this.cerrada = false;
    this.motivo = null;
    this.siguienteReq = 0;
    /** reqId -> {resolver, rechazar, timer} */
    this.pendientes = new Map();
    /** Esperas de tramas sin reqId (STATE_RESP), en orden. */
    this.esperasEstado = [];
    this.ultimaTramaMs = Date.now();
    /** @type {(e:{indice:number, entrada:Uint8Array}) => void} */
    this.alEvento = null;
    /** @type {(t:{tipo:number, carga:Uint8Array}) => void} */
    this.alOtra = null;
    /** @type {(motivo:string) => void} */
    this.alCerrar = null;
  }

  proximoReqId() {
    return ++this.siguienteReq;
  }

  enviar(tipo, carga) {
    if (this.cerrada) throw new ErrorCerrado(this.motivo);
    this.tunel.enviar(codificarTrama(tipo, carga));
  }

  /**
   * Envía una petición y espera su respuesta. `construir(reqId)` devuelve la carga. Un `ERROR` con ese reqId
   * rechaza la promesa con {@link ErrorRemoto}.
   * @returns {Promise<{tipo:number, carga:Uint8Array}>}
   */
  pedir(tipo, construir, plazoMs = this.plazoMs) {
    if (this.cerrada) return Promise.reject(new ErrorCerrado(this.motivo));
    const reqId = this.proximoReqId();
    return new Promise((resolver, rechazar) => {
      const timer = setTimeout(() => {
        this.pendientes.delete(reqId);
        rechazar(new ErrorTiempo(`sin respuesta a 0x${tipo.toString(16)} en ${plazoMs} ms`));
      }, plazoMs);
      this.pendientes.set(reqId, { resolver, rechazar, timer });
      try {
        this.enviar(tipo, construir(reqId));
      } catch (e) {
        clearTimeout(timer);
        this.pendientes.delete(reqId);
        rechazar(e);
      }
    });
  }

  /** `STATE_REQ` y espera el siguiente `STATE_RESP` (no lleva reqId). */
  pedirEstado(plazoMs = this.plazoMs) {
    if (this.cerrada) return Promise.reject(new ErrorCerrado(this.motivo));
    return new Promise((resolver, rechazar) => {
      const espera = { resolver, rechazar, timer: null };
      espera.timer = setTimeout(() => {
        const i = this.esperasEstado.indexOf(espera);
        if (i >= 0) this.esperasEstado.splice(i, 1);
        rechazar(new ErrorTiempo(`sin STATE_RESP en ${plazoMs} ms`));
      }, plazoMs);
      this.esperasEstado.push(espera);
      try {
        this.enviar(Tipos.STATE_REQ, new Uint8Array(0));
      } catch (e) {
        clearTimeout(espera.timer);
        this.esperasEstado.pop();
        rechazar(e);
      }
    });
  }

  cerrar(motivo = 'local') {
    if (this.cerrada) return;
    this._cierre(motivo);
    if (this.tunel) this.tunel.cerrar();
  }

  // ------------------------------------------------------------------ entrada del túnel

  _trama(t) {
    this.ultimaTramaMs = Date.now();
    try {
      if (t.tipo === Tipos.EVENT) {
        if (this.alEvento) this.alEvento(decodificarEvento(t.carga));
      } else if (t.tipo === Tipos.ERROR) {
        const e = decodificarError(t.carga);
        const p = this.pendientes.get(e.reqId);
        if (e.reqId !== 0 && p) {
          this.pendientes.delete(e.reqId);
          clearTimeout(p.timer);
          p.rechazar(new ErrorRemoto(e.codigo, e.mensaje, e.reqId));
        } else if (this.alOtra) {
          this.alOtra(t);
        }
      } else if (RESPUESTAS_CON_REQID.has(t.tipo)) {
        const reqId = new Lector(t.carga).u64();
        const p = this.pendientes.get(reqId);
        if (p) {
          this.pendientes.delete(reqId);
          clearTimeout(p.timer);
          p.resolver(t);
        }
        // sin pendiente: respuesta tardía a una petición que ya venció; se descarta
      } else if (t.tipo === Tipos.STATE_RESP && this.esperasEstado.length > 0) {
        const e = this.esperasEstado.shift();
        clearTimeout(e.timer);
        e.resolver(t);
      } else if (this.alOtra) {
        this.alOtra(t);
      }
    } catch (e) {
      if (e instanceof MalFormada) {
        this.cerrar('protocolo'); // una trama que no se puede leer: no se sigue confiando en esta conexión
      } else {
        throw e;
      }
    }
  }

  _cierre(motivo) {
    if (this.cerrada) return;
    this.cerrada = true;
    this.motivo = motivo;
    const falla = new ErrorCerrado(motivo);
    for (const p of this.pendientes.values()) {
      clearTimeout(p.timer);
      p.rechazar(falla);
    }
    this.pendientes.clear();
    for (const e of this.esperasEstado) {
      clearTimeout(e.timer);
      e.rechazar(falla);
    }
    this.esperasEstado.length = 0;
    if (this.alCerrar) this.alCerrar(motivo);
  }
}
