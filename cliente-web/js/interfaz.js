// Interfaz del vigilante (solo navegador): tabla en vivo, miniaturas recortadas en el cliente, frame ampliado con la
// caja marcada, estado de la conexión, catálogo y registros manuales (D-30).
//
// Memoria acotada: el modelo conserva como mucho MAX_FILAS filas; cada fila lleva una miniatura (JPEG de 64×64 como
// data URL, unos 2 KB); los frames completos viven en una caché LRU de CACHE_FRAMES entradas y CACHE_BYTES bytes y
// los mapas de bitmaps se cierran apenas se recorta. Todo corre en el hilo de la página (sin candados).

import { CacheLRU, NoEncontrado } from './archivos.js';
import { aHex } from './trama.js';
import { rectMiniatura, escalaAjustada, cajaEnLienzo, recortarCaja, fechaHora } from './geometria.js';

const LADO_MINIATURA = 64;
const CACHE_FRAMES = 40;
const CACHE_BYTES = 12 * 1024 * 1024;
const SIMULTANEOS = 4;
const REINTENTOS_MINIATURA = [1000, 3000, 8000];

function el(nombre, clase, texto) {
  const e = document.createElement(nombre);
  if (clase) e.className = clase;
  if (texto !== undefined) e.textContent = texto;
  return e;
}

export class Interfaz {
  /**
   * @param {object} p
   * @param {import('./modelo.js').ModeloVigilante} p.modelo
   * @param {import('./archivos.js').CanalArchivos} p.canal
   * @param {import('./sesion.js').SesionVigilante} p.sesion
   */
  constructor({ modelo, canal, sesion }) {
    this.modelo = modelo;
    this.canal = canal;
    this.sesion = sesion;
    this.tbody = document.getElementById('filas');
    this.vacio = document.getElementById('vacio');
    this.filasDom = new Map(); // clave -> <tr>
    this.cacheFrames = new CacheLRU(CACHE_FRAMES, CACHE_BYTES);
    // miniaturas
    this.esperando = new Map(); // shaHex -> filas que necesitan su recorte
    this.pila = []; // shaHex, lo más reciente al final (se atiende primero)
    this.trabajando = 0;
    this.intentos = new Map(); // shaHex -> reintentos ya hechos
    // repintado agrupado
    this.añadidas = [];
    this.descartadas = [];
    this.pendienteCatalogo = false;
    this.pendienteManual = false;
    this.programado = false;
    this.vistaAbierta = null;
    this._prepararDialogo();
    document.getElementById('recargar').addEventListener('click', () => this.sesion.recargar());
    this.tbody.addEventListener('click', (ev) => this._clic(ev));
    this.tbody.addEventListener('keydown', (ev) => {
      if (ev.key === 'Enter' || ev.key === ' ') {
        ev.preventDefault();
        this._clic(ev);
      }
    });
  }

  // ------------------------------------------------------------------ cambios del modelo

  /** Oyente del modelo: acumula y repinta una vez por cuadro. */
  alCambiar(cambio) {
    if (cambio.reinicio) {
      this.añadidas = [];
      this.descartadas = [];
      this._limpiarTabla();
    } else {
      for (const f of cambio.descartadas) this.descartadas.push(f);
    }
    for (const f of cambio.añadidas) this.añadidas.push(f);
    if (cambio.catalogo) this.pendienteCatalogo = true;
    if (cambio.manual) this.pendienteManual = true;
    this._programar();
  }

  alEstado() {
    this.pendienteCatalogo = true;
    this._programar();
  }

  _programar() {
    if (this.programado) return;
    this.programado = true;
    requestAnimationFrame(() => {
      this.programado = false;
      this._pintar();
    });
  }

  _limpiarTabla() {
    this.tbody.textContent = '';
    this.filasDom.clear();
    this.esperando.clear();
    this.pila = [];
    this.pendienteCatalogo = true;
    this.pendienteManual = true;
  }

  _pintar() {
    // descartadas primero: así una fila que entra y sale en el mismo cuadro no llega a dibujarse
    for (const f of this.descartadas) this._quitarFila(f);
    const descartadas = new Set(this.descartadas.map((f) => f.clave));
    const frag = document.createDocumentFragment();
    for (const f of this.añadidas) {
      if (descartadas.has(f.clave)) continue;
      const tr = this._crearFila(f);
      this.filasDom.set(f.clave, tr);
      frag.prepend(tr); // más reciente arriba
      this._pedirMiniatura(f);
    }
    this.tbody.prepend(frag);
    this.añadidas = [];
    this.descartadas = [];
    this.vacio.hidden = this.filasDom.size > 0;
    if (this.pendienteCatalogo) this._pintarEstado();
    if (this.pendienteManual) this._pintarManuales();
    this.pendienteCatalogo = false;
    this.pendienteManual = false;
    this._bombearMiniaturas();
  }

  _quitarFila(f) {
    const tr = this.filasDom.get(f.clave);
    if (tr) tr.remove();
    this.filasDom.delete(f.clave);
    const sha = aHex(f.deteccion.frame);
    const lista = this.esperando.get(sha);
    if (lista) {
      const i = lista.indexOf(f);
      if (i >= 0) lista.splice(i, 1);
      if (lista.length === 0) this.esperando.delete(sha);
    }
  }

  _crearFila(f) {
    const tr = el('tr', 'fila');
    tr.dataset.clave = f.clave;
    tr.tabIndex = 0;
    tr.setAttribute('role', 'button');
    const { fecha, hora } = fechaHora(f.deteccion.horaMs);
    const tdFoto = el('td', 'celda-rostro');
    tdFoto.appendChild(this._imagenMiniatura(f));
    const tdNombre = el('td', 'celda-persona');
    if (f.nombre === null) {
      tdNombre.appendChild(el('span', 'etiqueta desconocido', 'desconocido'));
    } else {
      tdNombre.appendChild(el('span', 'nombre', f.nombre));
    }
    tdNombre.appendChild(el('small', 'similitud', `similitud ${(f.caja.similitud * 100).toFixed(0)}%`));
    tr.append(tdFoto, tdNombre, el('td', 'celda-camara', f.camara), el('td', 'celda-fecha', fecha), el('td', 'celda-hora', hora));
    tr.setAttribute('aria-label', `${f.nombre === null ? 'desconocido' : f.nombre}, ${f.camara}, ${fecha} ${hora}. Abrir frame`);
    return tr;
  }

  _imagenMiniatura(f) {
    const marco = el('div', 'miniatura');
    if (f.miniatura && f.miniatura !== 'x') {
      const img = el('img');
      img.alt = '';
      img.src = f.miniatura;
      marco.appendChild(img);
    } else {
      marco.classList.add(f.miniatura === 'x' ? 'sin-imagen' : 'cargando');
      marco.textContent = f.miniatura === 'x' ? '×' : '';
    }
    return marco;
  }

  _repintarMiniatura(f) {
    const tr = this.filasDom.get(f.clave);
    if (!tr) return;
    const celda = tr.firstElementChild;
    celda.textContent = '';
    celda.appendChild(this._imagenMiniatura(f));
  }

  // ------------------------------------------------------------------ miniaturas

  _pedirMiniatura(f) {
    const sha = aHex(f.deteccion.frame);
    if (!this.esperando.has(sha)) {
      this.esperando.set(sha, []);
      this.pila.push(sha);
    }
    this.esperando.get(sha).push(f);
  }

  _bombearMiniaturas() {
    while (this.trabajando < SIMULTANEOS && this.pila.length > 0) {
      const sha = this.pila.pop(); // lo más reciente primero: es lo que se ve arriba de la tabla
      if (!this.esperando.has(sha)) continue;
      this.trabajando++;
      this._procesarFrame(sha).finally(() => {
        this.trabajando--;
        this._bombearMiniaturas();
      });
    }
  }

  async _procesarFrame(sha) {
    let bytes;
    try {
      bytes = await this._frame(sha);
    } catch (e) {
      const intento = this.intentos.get(sha) ?? 0;
      const espera = REINTENTOS_MINIATURA[intento];
      if (espera !== undefined && this.esperando.has(sha)) {
        this.intentos.set(sha, intento + 1);
        setTimeout(() => {
          if (!this.esperando.has(sha)) return;
          this.pila.push(sha);
          this._bombearMiniaturas();
        }, espera);
        return;
      }
      this.intentos.delete(sha);
      this._marcarFallo(sha);
      return;
    }
    this.intentos.delete(sha);
    const filas = this.esperando.get(sha) || [];
    this.esperando.delete(sha);
    if (filas.length === 0) return;
    let bitmap;
    try {
      bitmap = await createImageBitmap(new Blob([bytes]));
    } catch (e) {
      for (const f of filas) {
        f.miniatura = 'x';
        this._repintarMiniatura(f);
      }
      return;
    }
    try {
      const lienzo = document.createElement('canvas');
      lienzo.width = lienzo.height = LADO_MINIATURA;
      const ctx = lienzo.getContext('2d');
      for (const f of filas) {
        const caja = recortarCaja(f.caja, bitmap.width, bitmap.height);
        const r = rectMiniatura(caja.ancho > 0 && caja.alto > 0 ? caja : f.caja, bitmap.width, bitmap.height);
        ctx.clearRect(0, 0, LADO_MINIATURA, LADO_MINIATURA);
        ctx.drawImage(bitmap, r.sx, r.sy, r.lado, r.lado, 0, 0, LADO_MINIATURA, LADO_MINIATURA);
        f.miniatura = lienzo.toDataURL('image/jpeg', 0.85);
        this._repintarMiniatura(f);
      }
    } finally {
      bitmap.close();
    }
  }

  _marcarFallo(sha) {
    const filas = this.esperando.get(sha) || [];
    this.esperando.delete(sha);
    for (const f of filas) {
      f.miniatura = 'x';
      this._repintarMiniatura(f);
    }
  }

  /** Bytes del frame: de la caché o del almacén (siempre verificados contra su SHA-256 por el canal). */
  async _frame(sha) {
    const guardado = this.cacheFrames.get(sha);
    if (guardado) return guardado;
    const datos = await this.canal.obtener(sha);
    this.cacheFrames.set(sha, datos);
    return datos;
  }

  // ------------------------------------------------------------------ frame ampliado

  _prepararDialogo() {
    this.dialogo = document.getElementById('vista');
    this.lienzo = document.getElementById('lienzo');
    this.detalle = document.getElementById('detalle');
    this.mensajeVista = document.getElementById('mensaje-vista');
    document.getElementById('cerrar-vista').addEventListener('click', () => this.dialogo.close());
    this.dialogo.addEventListener('click', (ev) => {
      if (ev.target === this.dialogo) this.dialogo.close(); // clic fuera de la tarjeta
    });
    this.dialogo.addEventListener('close', () => {
      this.vistaAbierta = null;
      this.lienzo.width = this.lienzo.height = 0;
    });
    window.addEventListener('resize', () => {
      if (this.vistaAbierta) void this._dibujarVista(this.vistaAbierta);
    });
  }

  _clic(ev) {
    const tr = ev.target.closest('tr');
    if (!tr) return;
    const f = this.modelo.filas.find((x) => x.clave === tr.dataset.clave);
    if (f) void this.abrirVista(f);
  }

  async abrirVista(f) {
    this.vistaAbierta = f;
    const { fecha, hora } = fechaHora(f.deteccion.horaMs);
    this.detalle.textContent = '';
    const filas = [
      ['Persona', f.nombre === null ? 'desconocido' : f.nombre],
      ['Similitud', `${(f.caja.similitud * 100).toFixed(1)}%`],
      ['Cámara', f.camara],
      ['Captura', `${fecha} ${hora}`],
      ['Instancia', String(f.deteccion.instancia)],
      ['Entrada del log', `#${f.indice}`],
    ];
    for (const [k, v] of filas) {
      const par = el('div');
      par.append(el('dt', null, k), el('dd', null, v));
      this.detalle.appendChild(par);
    }
    this.mensajeVista.textContent = 'Cargando el frame…';
    this.mensajeVista.hidden = false;
    this.lienzo.hidden = true;
    if (!this.dialogo.open) this.dialogo.showModal();
    await this._dibujarVista(f);
  }

  async _dibujarVista(f) {
    let bitmap;
    try {
      const bytes = await this._frame(aHex(f.deteccion.frame));
      bitmap = await createImageBitmap(new Blob([bytes]));
    } catch (e) {
      if (this.vistaAbierta !== f) return;
      this.mensajeVista.textContent =
        e instanceof NoEncontrado ? 'El almacén no tiene este frame.' : `No se pudo cargar el frame (${e && e.message}).`;
      this.mensajeVista.hidden = false;
      this.lienzo.hidden = true;
      return;
    }
    try {
      if (this.vistaAbierta !== f) return;
      const maxAncho = Math.max(240, Math.min(window.innerWidth - 64, 1100));
      const maxAlto = Math.max(200, window.innerHeight - 260);
      const escala = escalaAjustada(bitmap.width, bitmap.height, maxAncho, maxAlto, 2);
      const w = Math.round(bitmap.width * escala);
      const h = Math.round(bitmap.height * escala);
      this.lienzo.width = w;
      this.lienzo.height = h;
      const ctx = this.lienzo.getContext('2d');
      ctx.drawImage(bitmap, 0, 0, w, h);
      this._dibujarCajas(ctx, f, escala, bitmap.width, bitmap.height);
      this.mensajeVista.hidden = true;
      this.lienzo.hidden = false;
    } finally {
      bitmap.close();
    }
  }

  _dibujarCajas(ctx, f, escala, anchoImg, altoImg) {
    const d = f.deteccion;
    ctx.font = '600 13px system-ui, sans-serif';
    ctx.textBaseline = 'top';
    const orden = d.cajas.map((c, k) => k).filter((k) => k !== f.k);
    orden.push(f.k); // la elegida al final para que quede encima
    for (const k of orden) {
      const caja = d.cajas[k];
      const elegida = k === f.k;
      const r = cajaEnLienzo(recortarCaja(caja, anchoImg, altoImg), escala);
      const color = caja.persona === 0 ? '#f5a524' : '#2fc27d';
      ctx.save();
      ctx.lineWidth = elegida ? 3 : 1.5;
      ctx.strokeStyle = color;
      ctx.globalAlpha = elegida ? 1 : 0.7;
      if (!elegida) ctx.setLineDash([6, 4]);
      ctx.strokeRect(r.x + 0.5, r.y + 0.5, r.ancho, r.alto);
      ctx.restore();
      if (elegida) {
        const texto = f.nombre === null ? 'desconocido' : f.nombre;
        const ancho = ctx.measureText(texto).width + 10;
        const y = r.y - 20 >= 0 ? r.y - 20 : r.y + r.alto + 2;
        ctx.fillStyle = color;
        ctx.fillRect(r.x, y, ancho, 18);
        ctx.fillStyle = '#10151c';
        ctx.fillText(texto, r.x + 5, y + 2);
      }
    }
  }

  // ------------------------------------------------------------------ estado, catálogo, registros manuales

  _pintarEstado() {
    const e = this.sesion.estado;
    const m = this.modelo;
    const punto = document.getElementById('punto');
    const texto = document.getElementById('estado-texto');
    punto.className = `punto ${e.conectado ? 'ok' : 'espera'}`;
    texto.textContent = e.conectado ? 'Conectado' : e.detalle || 'Conectando…';
    const datos = document.getElementById('estado-datos');
    datos.textContent = '';
    const par = (k, v) => datos.append(el('dt', null, k), el('dd', null, v));
    par('Instancia', e.conectado ? String(e.nodo) : '—');
    par('Líder', e.lider ? String(e.lider) : 'desconocido');
    par('Confirmado', e.indiceConfirmado ? `#${e.indiceConfirmado}` : '—');
    par('Recibido', m.iniciado ? `#${m.ultimo}` : '—');
    par('Algoritmo', e.algoritmo || '—');
    par('Corrida', m.corrida || '—');
    par('Modelos', m.iniciado ? `detector v${m.versionDetector} · embeddings v${m.versionEmbeddings}` : '—');
    if (m.sinteticas > 0) par('Sintéticas', `${m.sinteticas} (banco de pruebas, no se listan)`);
    document.getElementById('contador').textContent = String(this.filasDom.size);

    const cams = document.getElementById('camaras');
    cams.textContent = '';
    for (const [id, nombre] of [...m.camaras].sort((a, b) => a[0] - b[0])) cams.appendChild(el('li', null, `${nombre} (cámara ${id})`));
    if (m.camaras.size === 0) cams.appendChild(el('li', 'tenue', 'ninguna'));
    const pers = document.getElementById('personas');
    pers.textContent = '';
    for (const [id, nombre] of [...m.personas].sort((a, b) => a[0] - b[0])) pers.appendChild(el('li', null, `${nombre} (persona ${id})`));
    if (m.personas.size === 0) pers.appendChild(el('li', 'tenue', 'ninguna'));
  }

  _pintarManuales() {
    const lista = document.getElementById('manuales');
    lista.textContent = '';
    for (const r of this.modelo.manuales) {
      const li = el('li');
      li.append(el('span', 'indice', `#${r.indice}`), el('span', null, r.texto));
      lista.appendChild(li);
    }
    if (this.modelo.manuales.length === 0) lista.appendChild(el('li', 'tenue', 'ninguno'));
  }
}
