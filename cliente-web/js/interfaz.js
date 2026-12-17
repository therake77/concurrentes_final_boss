// Interfaz del vigilante (solo navegador): tabla de Detecciones en vivo, miniaturas recortadas en el cliente, detalle
// de una detección con el frame y la caja marcada, estado de la conexión, catálogo y Ocurrencias (D-30). La jerga
// técnica (instancia, líder, índice, algoritmo, corrida) va en segundo plano: primero una línea simple y debajo, más
// pequeño, el detalle.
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
const NEON = '#39ff14';

function el(nombre, clase, texto) {
  const e = document.createElement(nombre);
  if (clase) e.className = clase;
  if (texto !== undefined) e.textContent = texto;
  return e;
}

/** El modelo usa null para «desconocido»; la mayúscula se pone aquí. */
function nombreVisible(nombre) {
  return nombre === null ? 'Desconocido' : nombre;
}

/** Nombre en negrita, o la etiqueta naranja «Desconocido». */
function etiquetaPersona(nombre) {
  return nombre === null ? el('span', 'etiqueta desconocido', 'Desconocido') : el('span', 'nombre', nombre);
}

/** Pares `<div><dt><dd>` de una lista de definiciones; `v` puede ser un texto o un nodo. */
function pares(dl, filas) {
  dl.textContent = '';
  for (const [k, v] of filas) {
    const par = el('div');
    const dd = el('dd');
    if (typeof v === 'string') dd.textContent = v;
    else dd.appendChild(v);
    par.append(el('dt', null, k), dd);
    dl.appendChild(par);
  }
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
    const huboFilas = this.añadidas.length > 0 || this.descartadas.length > 0;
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
    document.getElementById('contador').textContent = String(this.filasDom.size);
    if (this.pendienteCatalogo || huboFilas) this._pintarEstado(); // la línea simple lleva la cuenta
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
    tdNombre.appendChild(etiquetaPersona(f.nombre));
    tdNombre.appendChild(el('small', 'similitud', `similitud ${(f.caja.similitud * 100).toFixed(0)}%`));
    const horaCorta = hora.slice(0, 8); // HH:MM:SS; los milisegundos van en el detalle
    tr.append(tdFoto, tdNombre, el('td', 'celda-camara', f.camara), el('td', 'celda-fecha', fecha), el('td', 'celda-hora', horaCorta));
    tr.setAttribute('aria-label', `${nombreVisible(f.nombre)}, ${f.camara}, ${fecha} ${horaCorta}. Ver el detalle`);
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
    this.detalleTecnico = document.getElementById('detalle-tecnico');
    this.mensajeVista = document.getElementById('mensaje-vista');
    this.pieFrame = document.getElementById('pie-frame');
    document.getElementById('cerrar-vista').addEventListener('click', () => this.dialogo.close());
    document.getElementById('cerrar-vista-pie').addEventListener('click', () => this.dialogo.close());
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
    document.getElementById('indice-vista').textContent = `#${f.indice}`;
    document.getElementById('hora-frame').textContent = `${fecha} ${hora.slice(0, 8)}`;
    this.pieFrame.textContent = 'Frame completo';
    pares(this.detalle, [
      ['Persona', etiquetaPersona(f.nombre)],
      ['Cámara', f.camara],
      ['Fecha y hora', el('span', 'mono', `${fecha} ${hora}`)],
    ]);
    pares(this.detalleTecnico, [
      ['Similitud', `${(f.caja.similitud * 100).toFixed(1)} %`],
      ['Instancia', String(f.deteccion.instancia)],
      ['Índice', `#${f.indice}`],
      ['Modelo', `v${f.deteccion.versionModelo}`],
    ]);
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
      // el frame ocupa su columna (8/12 del diálogo) y deja lugar a la cabecera y al pie
      const columna = this.lienzo.parentElement.clientWidth;
      const maxAncho = Math.max(240, Math.min(columna || window.innerWidth - 64, 1100));
      const maxAlto = Math.max(200, window.innerHeight - 240);
      const escala = escalaAjustada(bitmap.width, bitmap.height, maxAncho, maxAlto, 2);
      const w = Math.round(bitmap.width * escala);
      const h = Math.round(bitmap.height * escala);
      this.lienzo.width = w;
      this.lienzo.height = h;
      const ctx = this.lienzo.getContext('2d');
      ctx.drawImage(bitmap, 0, 0, w, h);
      this._dibujarCajas(ctx, f, escala, bitmap.width, bitmap.height);
      this.pieFrame.textContent = `Frame completo · ${bitmap.width}×${bitmap.height}`;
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
      // la caja elegida en neón; las otras caras, en blanco translúcido
      const color = elegida ? NEON : 'rgba(255, 255, 255, 0.75)';
      ctx.save();
      ctx.lineWidth = elegida ? 3 : 1.5;
      ctx.strokeStyle = color;
      ctx.strokeRect(r.x + 0.5, r.y + 0.5, r.ancho, r.alto);
      ctx.restore();
      if (elegida) {
        const texto = nombreVisible(f.nombre);
        const ancho = ctx.measureText(texto).width + 10;
        const y = r.y - 20 >= 0 ? r.y - 20 : r.y + r.alto + 2;
        ctx.fillStyle = color;
        ctx.fillRect(r.x, y, ancho, 18);
        ctx.fillStyle = '#0b0e14';
        ctx.fillText(texto, r.x + 5, y + 2);
      }
    }
  }

  // ------------------------------------------------------------------ estado, catálogo y Ocurrencias

  _pintarEstado() {
    const e = this.sesion.estado;
    const m = this.modelo;
    const n = this.filasDom.size;
    const detecciones = `${n} ${n === 1 ? 'detección' : 'detecciones'}`;
    document.getElementById('punto').className = `punto ${e.conectado ? 'ok' : 'espera'}`;
    document.getElementById('estado-texto').textContent = e.conectado ? `Conectado a la instancia ${e.nodo}` : 'Conectando…';
    document.getElementById('conexion-simple').textContent = e.conectado
      ? `Conectado a la instancia ${e.nodo} · ${detecciones}`
      : `Sin conexión · ${detecciones}`;

    // detalle técnico, más pequeño: «Líder 2 · Confirmado #1532 · Recibido #1532 · …»
    const partes = [];
    if (!e.conectado && e.detalle) partes.push(e.detalle.charAt(0).toUpperCase() + e.detalle.slice(1));
    partes.push(`Líder ${e.lider ? e.lider : 'desconocido'}`);
    partes.push(`Confirmado ${e.indiceConfirmado ? `#${e.indiceConfirmado}` : '—'}`);
    partes.push(`Recibido ${m.iniciado ? `#${m.ultimo}` : '—'}`);
    partes.push(`Algoritmo ${e.algoritmo || '—'}`);
    partes.push(`Corrida ${m.corrida || '—'}`);
    partes.push(`Modelos ${m.iniciado ? `detector v${m.versionDetector} · embeddings v${m.versionEmbeddings}` : '—'}`);
    if (m.sinteticas > 0) partes.push(`Sintéticas ${m.sinteticas} (banco de pruebas, no se listan)`);
    document.getElementById('estado-datos').textContent = partes.join(' · ');

    const cams = document.getElementById('camaras');
    cams.textContent = '';
    for (const [id, nombre] of [...m.camaras].sort((a, b) => a[0] - b[0])) cams.appendChild(el('li', null, `${id} · ${nombre}`));
    if (m.camaras.size === 0) cams.appendChild(el('li', 'tenue', 'Ninguna'));
    const pers = document.getElementById('personas');
    pers.textContent = '';
    for (const [id, nombre] of [...m.personas].sort((a, b) => a[0] - b[0])) {
      const li = el('li');
      li.append(el('span', null, nombre), el('span', 'id', `#${id}`));
      pers.appendChild(li);
    }
    if (m.personas.size === 0) pers.appendChild(el('li', 'tenue', 'Ninguna'));
  }

  _pintarManuales() {
    const lista = document.getElementById('manuales');
    lista.textContent = '';
    for (const r of this.modelo.manuales) {
      const li = el('li');
      li.append(el('span', 'indice', `#${r.indice} ·`), el('span', null, r.texto));
      lista.appendChild(li);
    }
    if (this.modelo.manuales.length === 0) lista.appendChild(el('li', 'tenue', 'Ninguna'));
  }
}
