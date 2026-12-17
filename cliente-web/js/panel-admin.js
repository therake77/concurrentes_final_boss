// Panel de administración (solo navegador): registrar y quitar cámaras y activar un modelo. Las acciones las hace
// Administrador (administracion.js); el estado (cámaras y versiones vigentes) sale del modelo del vigilante, que se
// actualiza solo con los EVENT, así que lo que se confirma aparece aquí y en la tabla sin recargar.
//
// Un solo hilo (bucle de eventos): no hay candados. Mientras una acción está en vuelo los botones se desactivan.

import { Administrador, TipoModelo, explicarError, cabeceraCubw, siguienteCamaraLibre, validarCamara } from './administracion.js';
import { ErrorRemoto } from './mensajes.js';
import { aHex, deHex } from './trama.js';
import { sha256 } from './sha256.js';

function el(nombre, clase, texto) {
  const e = document.createElement(nombre);
  if (clase) e.className = clase;
  if (texto !== undefined) e.textContent = texto;
  return e;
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
      const texto = el('div');
      texto.append(el('strong', null, `${id} · ${nombre}`), el('code', null, m.urlsCamaras.get(id) || ''));
      const quitar = el('button', 'peligro', 'Quitar');
      quitar.type = 'button';
      quitar.dataset.camara = String(id);
      quitar.dataset.nombre = nombre;
      quitar.disabled = this.ocupado;
      li.append(texto, quitar);
      lista.appendChild(li);
    }
    if (camaras.length === 0) lista.appendChild(el('li', 'tenue', m.iniciado ? 'Ninguna cámara registrada.' : 'Esperando el catálogo…'));
    this.$('versiones-admin').textContent = m.iniciado
      ? `Vigentes: detector v${m.versionDetector} · embeddings v${m.versionEmbeddings}`
      : 'Esperando el catálogo…';
  }

  _sugerirNumero() {
    const campo = this.$('numero-camara');
    if (campo.value === '') campo.value = String(siguienteCamaraLibre(new Set(this.modelo.camaras.keys())));
  }

  _ocupar(si) {
    this.ocupado = si;
    for (const b of this.dialogo.querySelectorAll('button:not(#cerrar-admin), input, select')) b.disabled = si;
  }

  _informar(texto, tipo) {
    const r = this.$('resultado-admin');
    r.textContent = texto;
    r.className = `resultado ${tipo}`;
    r.hidden = false;
  }

  async _accion(enCurso, hacer) {
    if (this.ocupado) return;
    this._ocupar(true);
    this._informar(enCurso, 'espera');
    try {
      this._informar(await hacer(), 'ok');
    } catch (e) {
      this._informar(describir(e), 'error');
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
    await this._accion(`Registrando la cámara ${id}…`, async () => {
      const indice = await this.admin.agregarCamara(id, nombre, url);
      this.$('numero-camara').value = '';
      this.$('nombre-camara').value = '';
      this.$('url-camara').value = '';
      this._sugerirNumero();
      return `Cámara ${id} (${nombre}) registrada en la entrada #${indice}. La instancia que le toca empieza a leerla.`;
    });
  }

  async _quitarCamara(id, nombre) {
    if (!window.confirm(`¿Quitar la cámara ${id} (${nombre})? Las instancias dejan de leerla.`)) return;
    await this._accion(`Quitando la cámara ${id}…`, async () => {
      const indice = await this.admin.quitarCamara(id);
      return `Cámara ${id} quitada en la entrada #${indice}.`;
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
    await this._accion(`Activando el modelo de ${nombre}… (con embeddings, las instancias recalculan la galería)`, async () => {
      const r = await this.admin.activarModelo(tipo, sha);
      return `Modelo de ${nombre} ${aHex(sha).slice(0, 12)}… activo: versión ${r.version} (entrada #${r.indice}).`;
    });
  }
}

export { Administrador };
