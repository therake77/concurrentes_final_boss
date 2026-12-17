// Panel de administración (solo navegador): agregar y quitar cámaras y activar un modelo. Las acciones las hace
// Administrador (administracion.js); el estado (cámaras y versiones vigentes) sale del modelo del vigilante, que se
// actualiza solo con los EVENT, así que lo que se confirma aparece aquí y en la tabla sin recargar.
//
// Un solo hilo (bucle de eventos): no hay candados. Mientras una acción está en vuelo los botones se desactivan.

import { Administrador, TipoModelo, explicarError, cabeceraCubw, siguienteCamaraLibre, validarCamara } from './administracion.js';
import { ErrorRemoto } from './mensajes.js';
import { aHex, deHex } from './trama.js';
import { sha256 } from './sha256.js';
import { icono } from './iconos.js';

function el(nombre, clase, texto) {
  const e = document.createElement(nombre);
  if (clase) e.className = clase;
  if (texto !== undefined) e.textContent = texto;
  return e;
}

/** Para el aviso: la explicación arriba y lo que dijo el nodo («ERROR c: mensaje») debajo, más pequeño. */
function describirAviso(e) {
  if (e instanceof ErrorRemoto) {
    const t = explicarError(e.codigo);
    return { texto: t.charAt(0).toUpperCase() + t.slice(1) + '.', detalle: `El nodo respondió ${e.message}` };
  }
  return describir(e);
}

function describir(e) {
  // explicación propia del código y, aparte, lo que dijo el nodo («ERROR c: mensaje»)
  if (e instanceof ErrorRemoto) return `${explicarError(e.codigo)}. El nodo respondió ${e.message}`;
  return (e && e.message) || String(e);
}

export class PanelAdmin {
  /**
   * @param {object} p
   * @param {import('./modelo.js').ModeloVigilante} p.modelo
   * @param {Administrador} p.admin
   */
  constructor({ modelo, admin }) {
    this.modelo = modelo;
    this.admin = admin;
    this.ocupado = false;
    this.shaArchivo = null; // Uint8Array del .cubw elegido
    this.$ = (id) => document.getElementById(id);
    this.dialogo = this.$('admin');
    this.$('abrir-admin').addEventListener('click', () => {
      this.pintar();
      this._sugerirNumero();
      this.dialogo.showModal();
    });
    this.$('cerrar-admin').addEventListener('click', () => this.dialogo.close());
    this.dialogo.addEventListener('click', (ev) => {
      if (ev.target === this.dialogo) this.dialogo.close();
    });
    this.$('form-camara').addEventListener('submit', (ev) => {
      ev.preventDefault();
      void this._agregarCamara();
    });
    this.$('lista-camaras-admin').addEventListener('click', (ev) => {
      const b = ev.target.closest('button[data-camara]');
      if (b) void this._quitarCamara(Number(b.dataset.camara), b.dataset.nombre);
    });
    this.$('archivo-modelo').addEventListener('change', () => void this._leerArchivo());
    this.$('sha-modelo').addEventListener('input', () => {
      if (this.$('sha-modelo').value.trim() !== '') {
        this.shaArchivo = null;
        this.$('archivo-modelo').value = '';
        this.$('info-archivo').textContent = '';
      }
    });
    this.$('form-modelo').addEventListener('submit', (ev) => {
      ev.preventDefault();
      void this._activarModelo();
    });
  }

  /** El modelo del vigilante cambió (cámaras o versiones): repinta si el panel está abierto. */
  alCambiar() {
    if (this.dialogo.open) this.pintar();
  }

  pintar() {
    const m = this.modelo;
    const lista = this.$('lista-camaras-admin');
    lista.textContent = '';
    const camaras = [...m.camaras].sort((a, b) => a[0] - b[0]);
    for (const [id, nombre] of camaras) {
      const li = el('li', 'camara-admin');
      const url = m.urlsCamaras.get(id) || '';
      const codigo = el('code', null, url);
      codigo.title = url;
      const quitar = el('button', 'boton-texto peligro', 'Quitar');
      quitar.type = 'button';
      quitar.dataset.camara = String(id);
      quitar.dataset.nombre = nombre;
      quitar.disabled = this.ocupado;
      quitar.setAttribute('aria-label', `Quitar la cámara ${id} · ${nombre}`);
      li.append(el('span', 'numero', String(id)), el('span', 'nombre', nombre), codigo, quitar);
      lista.appendChild(li);
    }
    if (camaras.length === 0) lista.appendChild(el('li', 'tenue', m.iniciado ? 'Todavía no hay cámaras.' : 'Esperando el catálogo…'));
    const versiones = this.$('versiones-admin');
    versiones.textContent = '';
    if (m.iniciado) {
      versiones.append('En uso: ', el('strong', null, `detector v${m.versionDetector} · embeddings v${m.versionEmbeddings}`));
    } else {
      versiones.textContent = 'Esperando el catálogo…';
    }
  }

  _sugerirNumero() {
    const campo = this.$('numero-camara');
    if (campo.value === '') campo.value = String(siguienteCamaraLibre(new Set(this.modelo.camaras.keys())));
  }

  _ocupar(si) {
    this.ocupado = si;
    for (const b of this.dialogo.querySelectorAll('button:not(#cerrar-admin), input, select')) b.disabled = si;
  }

  /**
   * Aviso verde (ok), naranja (error) o gris (espera). `texto` puede ser `{texto, detalle}`: el detalle técnico (la
   * entrada del log, el código del nodo) va debajo, más pequeño.
   */
  _informar(texto, tipo) {
    const r = this.$('resultado-admin');
    const { texto: principal, detalle } = typeof texto === 'string' ? { texto, detalle: '' } : texto;
    r.textContent = '';
    if (tipo === 'ok') r.appendChild(icono('check_circle'));
    const cuerpo = el('div', null, principal);
    if (detalle) cuerpo.appendChild(el('small', null, detalle));
    r.appendChild(cuerpo);
    r.className = `aviso ${tipo}`;
    r.hidden = false;
  }

  async _accion(enCurso, hacer) {
    if (this.ocupado) return;
    this._ocupar(true);
    this._informar(enCurso, 'espera');
    try {
      this._informar(await hacer(), 'ok');
    } catch (e) {
      this._informar(describirAviso(e), 'error');
    } finally {
      this._ocupar(false);
      this.pintar();
    }
  }

  async _agregarCamara() {
    const id = Number(this.$('numero-camara').value);
    const nombre = this.$('nombre-camara').value.trim();
    const url = this.$('url-camara').value.trim();
    const problema = validarCamara(id, nombre, url);
    if (problema) {
      this._informar(problema, 'error');
      return;
    }
    await this._accion(`Agregando la cámara ${id}…`, async () => {
      const indice = await this.admin.agregarCamara(id, nombre, url);
      this.$('numero-camara').value = '';
      this.$('nombre-camara').value = '';
      this.$('url-camara').value = '';
      this._sugerirNumero();
      return {
        texto: `Cámara ${id} (${nombre}) agregada. La instancia que le toca empieza a leerla.`,
        detalle: `Entrada #${indice} del log`,
      };
    });
  }

  async _quitarCamara(id, nombre) {
    if (!window.confirm(`¿Quitar la cámara ${id} (${nombre})? Las instancias dejan de leerla.`)) return;
    await this._accion(`Quitando la cámara ${id}…`, async () => {
      const indice = await this.admin.quitarCamara(id);
      return { texto: `Cámara ${id} (${nombre}) quitada.`, detalle: `Entrada #${indice} del log` };
    });
  }

  async _leerArchivo() {
    const archivo = this.$('archivo-modelo').files[0];
    const info = this.$('info-archivo');
    this.shaArchivo = null;
    if (!archivo) {
      info.textContent = '';
      return;
    }
    this.$('sha-modelo').value = '';
    info.textContent = 'Calculando el SHA-256…';
    try {
      const bytes = new Uint8Array(await archivo.arrayBuffer());
      const cab = cabeceraCubw(bytes);
      if (cab.tipo === TipoModelo.DETECTOR || cab.tipo === TipoModelo.EMBEDDINGS) this.$('tipo-modelo').value = String(cab.tipo);
      this.shaArchivo = sha256(bytes);
      const tipo = cab.tipo === TipoModelo.DETECTOR ? 'detector' : cab.tipo === TipoModelo.EMBEDDINGS ? 'embeddings' : `tipo ${cab.tipo}`;
      info.textContent = `CUBW v${cab.version}, ${tipo}, ${(bytes.length / 1048576).toFixed(1)} MB · SHA-256 ${aHex(this.shaArchivo)}`;
    } catch (e) {
      info.textContent = `No se pudo leer: ${describir(e)}`;
    }
  }

  async _activarModelo() {
    const tipo = Number(this.$('tipo-modelo').value);
    let sha = this.shaArchivo;
    const texto = this.$('sha-modelo').value.trim();
    if (!sha) {
      if (!/^[0-9a-fA-F]{64}$/.test(texto)) {
        this._informar('Elige el archivo .cubw o pega su SHA-256 (64 caracteres hexadecimales).', 'error');
        return;
      }
      sha = deHex(texto);
    }
    const nombre = tipo === TipoModelo.DETECTOR ? 'detector' : 'embeddings';
    const enCurso = {
      texto: `Activando el modelo de ${nombre}…`,
      detalle: tipo === TipoModelo.EMBEDDINGS ? 'Las instancias recalculan la galería con el modelo nuevo.' : '',
    };
    await this._accion(enCurso, async () => {
      const r = await this.admin.activarModelo(tipo, sha);
      return {
        texto: `Modelo de ${nombre} activo: versión ${r.version}.`,
        detalle: `SHA-256 ${aHex(sha).slice(0, 12)}… · entrada #${r.indice} del log`,
      };
    });
  }
}

export { Administrador };
