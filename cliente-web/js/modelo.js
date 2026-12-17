// Estado del vigilante: las filas recientes (acotadas), los nombres de personas y cámaras y los registros manuales.
// Se alimenta con las entradas del log en orden y sin huecos, así que nunca pierde ni repite una fila (D-30):
// una entrada con índice ya aplicado se ignora y un salto de índice lanza Brecha (la sesión se vuelve a suscribir
// desde el último índice aplicado). Misma semántica que ModeloVigilante de cliente-android.
//
// Una fila por rostro detectado (por caja de la DETECTION). Las DETECTION sintéticas del banco de pruebas
// (idInstancia 0) no tienen rostro ni frame: se cuentan y no se muestran.

import * as E from './entradas.js';

export const MAX_FILAS = 1000;
export const MAX_MANUALES = 100;

/** Falta al menos un índice entre el último aplicado y el que llegó. */
export class Brecha extends Error {
  constructor(ultimo, llega) {
    super(`faltan entradas entre ${ultimo} y ${llega}`);
    this.name = 'Brecha';
    this.ultimo = ultimo;
    this.llega = llega;
  }
}

export class ModeloVigilante {
  /**
   * @param {{maxFilas?: number, maxManuales?: number}} [opciones]
   */
  constructor({ maxFilas = MAX_FILAS, maxManuales = MAX_MANUALES } = {}) {
    this.maxFilas = maxFilas;
    this.maxManuales = maxManuales;
    /** Se llama después de cada cambio con {añadidas, descartadas, catalogo, manual}; la UI lo usa para pintar. */
    this.oyente = null;
    this._vaciar();
  }

  _vaciar() {
    /** Más reciente primero. */
    this.filas = [];
    /** Más reciente primero. */
    this.manuales = [];
    this.personas = new Map();
    this.camaras = new Map();
    /** URL de cada cámara del catálogo (para el panel de administración). */
    this.urlsCamaras = new Map();
    /** Nombres vistos en CAMERA_ADD, para filas de cámaras que ya no están en el catálogo. */
    this.camarasVistas = new Map();
    this.iniciado = false;
    this.corrida = '';
    this.indiceCatalogo = 0;
    this.ultimo = 0;
    this.versionEmbeddings = 0;
    this.versionDetector = 0;
    this.sinteticas = 0;
  }

  _avisar(cambio) {
    if (this.oyente) this.oyente(cambio);
  }

  /** Olvida todo (otra corrida del clúster o recarga pedida por el usuario). */
  reiniciar() {
    const descartadas = this.filas;
    this._vaciar();
    this._avisar({ añadidas: [], descartadas, catalogo: true, manual: true, reinicio: true });
  }

  /**
   * Carga el catálogo al índice `catalogo.indice`. Las entradas se aplicarán a partir de `desde + 1`; las que no
   * pasen del índice del catálogo dan filas pero no vuelven a cambiar personas ni cámaras (ya están en el catálogo).
   */
  iniciar(catalogo, desde, corrida) {
    const descartadas = this.filas;
    this._vaciar();
    this.iniciado = true;
    this.corrida = corrida;
    this.indiceCatalogo = catalogo.indice;
    this.ultimo = desde;
    this.versionEmbeddings = catalogo.versionEmbeddings;
    this.versionDetector = catalogo.versionDetector;
    for (const [id, nombre] of catalogo.personas) this.personas.set(id, nombre);
    for (const c of catalogo.camaras) {
      this.camaras.set(c.id, c.nombre);
      this.urlsCamaras.set(c.id, c.url);
    }
    this._avisar({ añadidas: [], descartadas, catalogo: true, manual: true, reinicio: true });
  }

  /**
   * Aplica la entrada del índice `indice`. Una ya aplicada se ignora; si se salta alguna, lanza {@link Brecha}.
   * @returns {boolean} true si la entrada era nueva
   */
  aplicar(indice, entrada) {
    if (!this.iniciado || indice <= this.ultimo) return false;
    if (indice !== this.ultimo + 1) throw new Brecha(this.ultimo, indice);
    this.ultimo = indice;
    const cambio = { añadidas: [], descartadas: [], catalogo: false, manual: false, reinicio: false };
    try {
      const s = E.sobre(entrada);
      const posterior = indice > this.indiceCatalogo;
      switch (s.tipo) {
        case E.TipoEntrada.DETECTION:
          this._agregar(indice, E.deteccion(s.cuerpo), cambio);
          break;
        case E.TipoEntrada.MANUAL_ENTRY:
          this.manuales.unshift({ indice, origen: s.origen, texto: E.textoManual(s.cuerpo) });
          if (this.manuales.length > this.maxManuales) this.manuales.length = this.maxManuales;
          cambio.manual = true;
          break;
        case E.TipoEntrada.PERSON_ADD:
          if (posterior) {
            this.personas.set(this.personas.size + 1, E.nombrePersona(s.cuerpo));
            cambio.catalogo = true;
          }
          break;
        case E.TipoEntrada.CAMERA_ADD: {
          const c = E.altaCamara(s.cuerpo);
          this.camarasVistas.set(c.id, c.nombre);
          if (posterior) {
            this.camaras.set(c.id, c.nombre);
            this.urlsCamaras.set(c.id, c.url);
          }
          cambio.catalogo = true;
          break;
        }
        case E.TipoEntrada.CAMERA_REMOVE:
          if (posterior) {
            const id = E.bajaCamara(s.cuerpo);
            this.camaras.delete(id);
            this.urlsCamaras.delete(id);
            cambio.catalogo = true;
          }
          break;
        case E.TipoEntrada.MODEL_ACTIVE:
          if (posterior) {
            if (E.tipoModelo(s.cuerpo) === 1) this.versionDetector++;
            else this.versionEmbeddings++;
            cambio.catalogo = true;
          }
          break;
        default:
          // lápidas y tipos que este cliente no usa
          break;
      }
    } catch (e) {
      // Una entrada que este cliente no entiende no detiene la tabla: el índice ya cuenta como recibido.
      if (e.name !== 'MalFormada') throw e;
    }
    if (cambio.añadidas.length || cambio.descartadas.length || cambio.catalogo || cambio.manual) this._avisar(cambio);
    return true;
  }

  _agregar(indice, d, cambio) {
    if (E.esSintetica(d)) {
      this.sinteticas++;
      cambio.catalogo = true; // el contador sale en el estado
      return;
    }
    const camara = this._nombreCamara(indice, d.camara);
    // De la última caja a la primera: con unshift, la caja 0 queda arriba.
    for (let k = d.cajas.length - 1; k >= 0; k--) {
      const id = d.cajas[k].persona;
      let nombre = null;
      if (id !== 0) nombre = this.personas.has(id) ? this.personas.get(id) : `persona ${id}`;
      const fila = { clave: `${indice}.${k}`, indice, k, deteccion: d, caja: d.cajas[k], camara, nombre, miniatura: null };
      this.filas.unshift(fila);
      cambio.añadidas.push(fila);
    }
    while (this.filas.length > this.maxFilas) cambio.descartadas.push(this.filas.pop());
  }

  _nombreCamara(indice, id) {
    // En el historial manda lo visto hasta ese índice; en vivo, el catálogo al día.
    const vivo = indice > this.indiceCatalogo;
    const primero = vivo ? this.camaras : this.camarasVistas;
    const segundo = vivo ? this.camarasVistas : this.camaras;
    const n = primero.get(id) ?? segundo.get(id);
    return n === undefined ? `cámara ${id}` : n;
  }
}
