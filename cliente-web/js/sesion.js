// La sesión del vigilante (docs/interfaces.md §2.3): catálogo, historial reciente, suscripción y cambio de instancia
// sin perder ni repetir filas (criterio D-30). Se reconecta sola hasta `cerrar()`.
//
// Al conectarse:  STATE_REQ -> CLIENT_HELLO -> CATALOG_REQ -> HISTORY_REQ desde max(0, i-500) -> SUBSCRIBE desde i.
// Cambia de instancia cuando: el túnel o el nodo se cierran; no llega ninguna trama del nodo en `silencioMs` (se
// envía STATE_REQ cada `latidoMs`: sirve de latido y trae líder e índice confirmado); una petición vence; faltan
// índices (Brecha); o cambió la corrida del clúster. Al cambiar repite SUBSCRIBE con el último índice aplicado y el
// modelo descarta lo ya aplicado por índice, así que no se pierden ni se repiten filas.
//
// Un solo hilo (bucle de eventos): no hay candados. La instancia a la que se está conectado se compara con `this.conn`
// en cada callback para ignorar lo que llegue de una conexión que ya se abandonó.

import { Tipos, ErrorRemoto, CodigoError, Papel, clientHello, catalogReq, historyReq, subscribe, clientWelcome, catalog, historyResp, stateResp, nombreAlgoritmo } from './mensajes.js';
import { Brecha } from './modelo.js';
import { Conexion } from './conexion.js';

export const HISTORIAL_INICIAL = 500;
const PAGINA_HISTORIAL = 5000;

export const PLAZOS_POR_OMISION = Object.freeze({
  respuestaMs: 5000, // petición sin respuesta: se da por perdida la instancia (client.request.timeout)
  latidoMs: 2000, // STATE_REQ cada tanto
  silencioMs: 6000, // sin ninguna trama del nodo: se da por muerta aunque el socket siga abierto
  esperaMinMs: 300, // pausa tras una vuelta entera de instancias sin suerte; se duplica hasta esperaMaxMs
  esperaMaxMs: 3000,
});

function describir(e) {
  if (!e) return 'error desconocido';
  if (e.name === 'ErrorTunel') return e.estado ? `la pasarela respondió ${e.estado}: ${e.message}` : e.message;
  if (e.name === 'ErrorCerrado') return `conexión cerrada (${e.motivo})`;
  return e.message || String(e);
}

export class SesionVigilante {
  /**
   * @param {object} p
   * @param {Function} p.fabrica   fábrica de túneles (ver conexion.js)
   * @param {import('./modelo.js').ModeloVigilante} p.modelo
   * @param {number[]} p.nodos     ids de nodo iniciales (de /api/config)
   * @param {string} p.idCliente   `web-<8 hex>`
   * @param {object} [p.plazos]
   * @param {(estado: object) => void} [p.alEstado]
   * @param {number} [p.inicio]    posición inicial en la lista de nodos (por omisión al azar)
   */
  constructor({ fabrica, modelo, nodos, idCliente, plazos = {}, alEstado = () => {}, inicio }) {
    if (!nodos || nodos.length === 0) throw new Error('no hay instancias');
    this.fabrica = fabrica;
    this.modelo = modelo;
    this.candidatos = [...nodos];
    this.idCliente = idCliente;
    this.plazos = { ...PLAZOS_POR_OMISION, ...plazos };
    this.alEstado = alEstado;
    this.actual = inicio === undefined ? Math.floor(Math.random() * this.candidatos.length) : inicio % this.candidatos.length;
    this.cerrada = false;
    this.conn = null;
    this.suscrita = false;
    this._pausa = null;
    this.estado = this._estadoBase({ detalle: 'sin iniciar' });
    this.fin = null;
  }

  _estadoBase(extra) {
    return {
      conectado: false,
      nodo: this.candidatos[this.actual % this.candidatos.length],
      lider: 0,
      rol: 0,
      indiceConfirmado: 0,
      indiceLocal: this.modelo.ultimo,
      corrida: this.modelo.corrida,
      algoritmo: '',
      detalle: '',
      instancias: [...this.candidatos],
      ...extra,
    };
  }

  _informar(cambios) {
    this.estado = this._estadoBase({
      lider: this.estado.lider,
      rol: this.estado.rol,
      indiceConfirmado: this.estado.indiceConfirmado,
      algoritmo: this.estado.algoritmo,
      ...cambios,
    });
    this.alEstado(this.estado);
  }

  /** Comienza a conectar. Devuelve una promesa que termina cuando se llama a `cerrar()`. */
  iniciar() {
    this.fin = this._ejecutar();
    return this.fin;
  }

  /** Instancia a la que está conectada ahora (o a la que intenta conectar). */
  nodoActual() {
    return this.candidatos[this.actual % this.candidatos.length];
  }

  /** Vuelve a cargar catálogo e historial desde cero. */
  recargar() {
    this.modelo.reiniciar();
    if (this.conn) this.conn.cerrar('recarga');
  }

  async cerrar() {
    this.cerrada = true;
    if (this._pausa) this._pausa.despertar();
    if (this.conn) this.conn.cerrar('local');
    if (this.fin) await this.fin;
  }

  // ------------------------------------------------------------------ bucle principal

  async _ejecutar() {
    let espera = this.plazos.esperaMinMs;
    let fallos = 0;
    while (!this.cerrada) {
      const nodo = this.nodoActual();
      let motivo = 'conexión cerrada';
      try {
        await this._atender(nodo);
      } catch (e) {
        motivo = describir(e);
      }
      if (this.cerrada) break;
      const estuvo = this.suscrita;
      this.suscrita = false;
      this._informar({ conectado: false, nodo, detalle: `${motivo}; cambiando de instancia` });
      if (estuvo) {
        fallos = 0;
        espera = this.plazos.esperaMinMs;
      } else {
        fallos++;
      }
      this.actual = (this.actual + 1) % this.candidatos.length;
      // Una pausa por cada vuelta entera sin suerte, no entre instancia e instancia.
      if (fallos > 0 && fallos % this.candidatos.length === 0) {
        await this._dormir(espera);
        espera = Math.min(espera * 2, this.plazos.esperaMaxMs);
      }
    }
  }

  _dormir(ms) {
    return new Promise((resolver) => {
      const timer = setTimeout(resolver, ms);
      this._pausa = {
        despertar: () => {
          clearTimeout(timer);
          resolver();
        },
      };
    });
  }

  /** Una conexión de principio a fin; solo termina (con una excepción o no) cuando la conexión se cierra. */
  async _atender(nodo) {
    this._informar({ conectado: false, nodo, detalle: `conectando con la instancia ${nodo}…` });
    const c = await Conexion.abrir(this.fabrica, nodo, 'clientes', this.plazos.respuestaMs);
    this.conn = c;
    let latido = null;
    try {
      if (this.cerrada) return;
      const est = stateResp((await c.pedirEstado()).carga);
      const hola = clientWelcome((await c.pedir(Tipos.CLIENT_HELLO, (id) => clientHello(id, this.idCliente, Papel.VIGILANTE))).carga);
      this._aprender(hola.instancias);
      // Otra corrida es otro log: los índices guardados ya no significan nada.
      if (this.modelo.iniciado && this.modelo.corrida !== est.corrida) this.modelo.reiniciar();
      if (!this.modelo.iniciado) await this._cargar(c, est.corrida);
      c.alEvento = (e) => this._recibir(c, e);
      await this._suscribir(c);

      this.suscrita = true;
      this._informar({
        conectado: true,
        nodo: hola.idNodo || nodo,
        lider: est.idLider,
        rol: est.rol,
        indiceConfirmado: est.indiceConfirmado,
        corrida: est.corrida,
        algoritmo: nombreAlgoritmo(est.algoritmo),
        detalle: '',
      });

      latido = setInterval(() => this._latir(c), this.plazos.latidoMs);
      const motivo = await new Promise((resolver) => {
        if (c.cerrada) resolver(c.motivo);
        else c.alCerrar = resolver;
      });
      throw new Error(`conexión con la instancia ${nodo} cerrada (${motivo})`);
    } finally {
      if (latido) clearInterval(latido);
      c.cerrar('fin de sesión');
      if (this.conn === c) this.conn = null;
    }
  }

  async _cargar(c, corrida) {
    const cat = catalog((await c.pedir(Tipos.CATALOG_REQ, (id) => catalogReq(id))).carga);
    const desde = Math.max(0, cat.indice - HISTORIAL_INICIAL);
    this.modelo.iniciar(cat, desde, corrida);
    while (!this.cerrada && this.modelo.ultimo < cat.indice) {
      const h = await this._historia(c, this.modelo.ultimo, cat.indice - this.modelo.ultimo);
      if (h.entradas.length === 0) break;
      for (const e of h.entradas) this.modelo.aplicar(e.indice, e.entrada);
    }
  }

  async _suscribir(c) {
    for (;;) {
      if (this.cerrada) return;
      try {
        await c.pedir(Tipos.SUBSCRIBE, (id) => subscribe(id, this.modelo.ultimo));
        return;
      } catch (e) {
        if (!(e instanceof ErrorRemoto) || e.codigo !== CodigoError.BRECHA_GRANDE) throw e;
      }
      // ERROR 13: ponerse al día por páginas de HISTORY_REQ y volver a pedir la suscripción.
      this._informar({ conectado: false, detalle: `poniéndose al día desde el índice ${this.modelo.ultimo}…` });
      const h = await this._historia(c, this.modelo.ultimo, PAGINA_HISTORIAL);
      if (h.entradas.length === 0) throw new Error('ERROR 13 y HISTORY_REQ no avanza');
      for (const e of h.entradas) this.modelo.aplicar(e.indice, e.entrada);
    }
  }

  async _historia(c, despuesDe, limite) {
    return historyResp((await c.pedir(Tipos.HISTORY_REQ, (id) => historyReq(id, despuesDe, limite))).carga);
  }

  _recibir(c, e) {
    if (c !== this.conn) return;
    try {
      this.modelo.aplicar(e.indice, e.entrada);
    } catch (err) {
      if (err instanceof Brecha) c.cerrar('brecha'); // se reconecta y repite SUBSCRIBE desde el último índice
      else throw err;
    }
    if (this.estado.indiceLocal !== this.modelo.ultimo) {
      this.estado = { ...this.estado, indiceLocal: this.modelo.ultimo };
      this.alEstado(this.estado);
    }
  }

  /** STATE_REQ de latido: comprueba que la instancia sigue ahí y refresca líder e índice confirmado. */
  _latir(c) {
    if (c !== this.conn || c.cerrada) return;
    if (Date.now() - c.ultimaTramaMs > this.plazos.silencioMs) {
      c.cerrar('silencio');
      return;
    }
    c.pedirEstado().then(
      (t) => {
        if (c !== this.conn) return;
        const est = stateResp(t.carga);
        if (est.corrida !== this.modelo.corrida) {
          c.cerrar('corrida'); // el clúster se reinició con otra corrida: cargar de nuevo
          return;
        }
        this._informar({
          conectado: true,
          nodo: est.idNodo,
          lider: est.idLider,
          rol: est.rol,
          indiceConfirmado: est.indiceConfirmado,
          corrida: est.corrida,
          algoritmo: nombreAlgoritmo(est.algoritmo),
          detalle: '',
        });
      },
      () => {} // un STATE_REQ sin respuesta lo detecta el plazo de silencio
    );
  }

  /** Lo anunciado por CLIENT_WELCOME completa la lista de instancias conocidas (solo se usan los ids). */
  _aprender(anunciadas) {
    for (const a of anunciadas) if (!this.candidatos.includes(a.id)) this.candidatos.push(a.id);
  }
}
