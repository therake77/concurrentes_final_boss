// Muro de cámaras (vista «Cámaras»): un recuadro por cámara del catálogo con su imagen en vivo, que llega por la
// pasarela, y encima la última persona detectada en esa cámara, sacada de las DETECTION que el modelo del vigilante
// ya recibe. No decide nada: la asignación de cámaras a instancias (D-12) no cambia, la vista solo muestra.
//
// Conexiones: el navegador abre unas 6 conexiones HTTP/1.1 por servidor y el vigilante ya usa 2 (los túneles SSE).
// Por eso la cuadrícula no abre un MJPEG por cámara: cada recuadro pide `GET /api/camara/<id>/foto?t=<n>` encadenado
// (la siguiente sale cuando termina la anterior, más PAUSA_FOTO_MS), así hay como mucho una petición por cámara.
// Solo el recuadro ampliado usa el MJPEG `GET /api/camara/<id>` (una conexión); mientras tanto los demás se pausan.
//
// La lógica pura (ultimaPorCamara, esperaReintento, haceTexto) no toca el DOM y corre igual en Node.
//
// Hilos: ninguno propio. Todo corre en el hilo de la página (bucle de eventos), así que no hay candados.
// Temporizadores: uno de 1 s mientras la vista está activa (etiquetas «hace N s», plazos y MJPEG quieto) y uno por
// recuadro (la siguiente foto o el reintento). Al salir de la vista se cancelan todos y se quitan los `src`.

import { icono } from './iconos.js';

export const ESPERA_MIN_MS = 2000;
export const ESPERA_MAX_MS = 30000;
/** Pausa entre el fin de una foto y la petición de la siguiente. */
const PAUSA_FOTO_MS = 300;
/** Una foto sin respuesta, o un MJPEG sin primer frame, en este plazo cuenta como «Sin señal». */
const PLAZO_MS = 10000;
/** MJPEG sin frames nuevos durante este tiempo: la pasarela lo cerró (Chrome no avisa) y se reabre. */
const QUIETO_MS = 15000;
const LADO_MUESTRA = 32;

/**
 * Última detección de cada cámara en las filas del modelo (una por rostro, la más reciente primero).
 * @param {Array<{nombre: string|null, deteccion: {camara: number, horaMs: number}}>} filas
 * @returns {Map<number, {nombre: string|null, horaMs: number}>} `nombre` null es «desconocido»
 */
export function ultimaPorCamara(filas) {
  const ultimas = new Map();
  for (const f of filas) {
    const id = f.deteccion.camara;
    const horaMs = f.deteccion.horaMs;
    const previa = ultimas.get(id);
    // a igual hora (varios rostros de un mismo frame) queda la primera fila, la de la caja 0
    if (!previa || horaMs > previa.horaMs) ultimas.set(id, { nombre: f.nombre, horaMs });
  }
  return ultimas;
}

/** Espera antes del reintento número `n` (desde 0): 2, 4, 8, 16 s… hasta 30 s. */
export function esperaReintento(n) {
  return Math.min(ESPERA_MIN_MS * 2 ** Math.max(0, n), ESPERA_MAX_MS);
}

/** «hace 12 s», «hace 3 min», «hace 2 h», «hace 1 d»; menos de un segundo (o reloj adelantado) es «ahora». */
export function haceTexto(ms) {
  if (!(ms >= 1000)) return 'ahora';
  const s = Math.floor(ms / 1000);
  if (s < 60) return `hace ${s} s`;
  const min = Math.floor(s / 60);
  if (min < 60) return `hace ${min} min`;
  const h = Math.floor(min / 60);
  if (h < 24) return `hace ${h} h`;
  return `hace ${Math.floor(h / 24)} d`;
}

// ---------------------------------------------------------------------------------------------- DOM (solo navegador)

function el(nombre, clase, texto) {
  const e = document.createElement(nombre);
  if (clase) e.className = clase;
  if (texto !== undefined) e.textContent = texto;
  return e;
}

const TEXTO_ESTADO = { parado: 'Detenida', conectando: 'Conectando…', vivo: 'En vivo', 'sin-senal': 'Sin señal' };
const CLASE_PUNTO = { parado: 'punto', conectando: 'punto espera', vivo: 'punto ok', 'sin-senal': 'punto error' };

/**
 * Cada recuadro tiene un modo (qué pide) y un estado (qué se ve):
 * - modo `foto`: sondeo encadenado de `/foto` (cuadrícula); `video`: MJPEG (ampliado); `pausa`: otro está ampliado;
 *   `parado`: la vista no se ve.
 * - estado `conectando` (punto naranja con pulso), `vivo` (verde), `sin-senal` (rojo, con reintento) o `parado`.
 */
export class Muro {
  /** @param {{modelo: import('./modelo.js').ModeloVigilante}} p */
  constructor({ modelo }) {
    this.modelo = modelo;
    this.cuadricula = document.getElementById('muro');
    this.vacio = document.getElementById('muro-vacio');
    this.cuenta = document.getElementById('cuenta-camaras');
    /** id de cámara -> estado del recuadro */
    this.recuadros = new Map();
    this.activo = false;
    this.reloj = null;
    this.ampliado = null;
    this.ultimas = new Map();
    this.ultimasSucias = true;
    this.programado = false;
    this.serie = 0; // va en ?t= para que el navegador no use una respuesta guardada
    const lienzo = document.createElement('canvas');
    lienzo.width = LADO_MUESTRA;
    lienzo.height = (LADO_MUESTRA * 3) / 4;
    this.muestra = lienzo.getContext('2d', { willReadFrequently: true });

    this.cuadricula.addEventListener('click', (ev) => this._alternar(ev.target.closest('.recuadro')));
    this.cuadricula.addEventListener('keydown', (ev) => {
      if (ev.key !== 'Enter' && ev.key !== ' ') return;
      ev.preventDefault();
      this._alternar(ev.target.closest('.recuadro'));
    });
    document.addEventListener('keydown', (ev) => {
      if (ev.key === 'Escape' && this.ampliado && !document.querySelector('dialog[open]')) this._reducir(true);
    });
    this.sincronizar();
  }

  // ------------------------------------------------------------------ eventos del modelo

  /** Oyente del modelo: el catálogo cambió (CAMERA_ADD, CAMERA_REMOVE, recarga) o llegaron o se fueron filas. */
  alCambiar(cambio) {
    if (cambio.reinicio || cambio.añadidas.length || cambio.descartadas.length) this.ultimasSucias = true;
    if (cambio.catalogo || cambio.reinicio) this.sincronizar();
    else if (this.activo && this.ultimasSucias) this._programar();
  }

  _programar() {
    if (this.programado) return;
    this.programado = true;
    requestAnimationFrame(() => {
      this.programado = false;
      if (this.activo) this._pintarEtiquetas(Date.now());
    });
  }

  /** Un recuadro por cámara del catálogo, en orden de número. */
  sincronizar() {
    const m = this.modelo;
    const ids = [...m.camaras.keys()].sort((a, b) => a - b);
    const vigentes = new Set(ids);
    for (const r of this.recuadros.values()) if (!vigentes.has(r.id)) this._quitar(r);
    let anterior = null;
    for (const id of ids) {
      const nombre = m.camaras.get(id);
      let r = this.recuadros.get(id);
      if (!r) {
        r = this._crear(id, nombre);
        this.recuadros.set(id, r);
        this._poner(r, this._modoBase());
      } else if (r.nombre !== nombre) {
        r.nombre = nombre;
        r.titulo.textContent = `${id} · ${nombre}`;
        this._pintarEstado(r);
      }
      const lugar = anterior ? anterior.el.nextSibling : this.cuadricula.firstChild;
      if (lugar !== r.el) this.cuadricula.insertBefore(r.el, lugar);
      anterior = r;
    }
    this.cuenta.textContent = String(ids.length);
    this.vacio.textContent = m.iniciado
      ? 'Todavía no hay cámaras. Agrégalas desde Administración.'
      : 'Esperando el catálogo…';
    this.vacio.hidden = ids.length > 0;
    if (this.activo) this._pintarEtiquetas(Date.now());
  }

  // ------------------------------------------------------------------ vista

  /** La vista «Cámaras» se muestra: empieza el sondeo de fotos y el reloj de 1 s. */
  activar() {
    if (this.activo) return;
    this.activo = true;
    for (const r of this.recuadros.values()) this._poner(r, 'foto');
    this._pintarEtiquetas(Date.now());
    this.reloj = setInterval(() => this._tic(), 1000);
  }

  /** La vista se oculta (u otra pestaña, o se cierra la página): detiene los sondeos y quita los `src`. */
  desactivar() {
    if (!this.activo) return;
    this.activo = false;
    clearInterval(this.reloj);
    this.reloj = null;
    if (this.ampliado) {
      this.ampliado.el.classList.remove('ampliado');
      this.ampliado = null;
    }
    for (const r of this.recuadros.values()) this._poner(r, 'parado');
  }

  _modoBase() {
    if (!this.activo) return 'parado';
    return this.ampliado ? 'pausa' : 'foto';
  }

  // ------------------------------------------------------------------ recuadros

  _crear(id, nombre) {
    const fig = el('figure', 'recuadro');
    fig.dataset.camara = String(id);
    fig.tabIndex = 0;
    fig.setAttribute('role', 'button');
    const cabecera = el('figcaption', 'recuadro-cabecera');
    const titulo = el('span', 'recuadro-titulo', `${id} · ${nombre}`);
    const estado = el('span', 'recuadro-estado');
    const punto = el('span', 'punto');
    punto.setAttribute('aria-hidden', 'true');
    const estadoTexto = el('span');
    estado.append(punto, estadoTexto);
    cabecera.append(titulo, estado);
    const marco = el('div', 'recuadro-video');
    // el nombre accesible lo lleva el recuadro; con alt vacío no se pinta texto mientras no hay imagen
    const img = el('img', 'foto');
    img.alt = '';
    const video = el('img', 'video');
    video.alt = '';
    const aviso = el('div', 'sin-senal');
    const avisoDetalle = el('small');
    aviso.append(icono('videocam'), el('strong', null, 'Sin señal'), avisoDetalle);
    const ultima = el('span', 'ultima');
    ultima.hidden = true;
    marco.append(img, video, aviso, ultima);
    fig.append(cabecera, marco);
    const r = {
      id,
      nombre,
      el: fig,
      titulo,
      punto,
      estadoTexto,
      img,
      video,
      aviso,
      avisoDetalle,
      ultima,
      modo: 'parado',
      estado: 'parado',
      intentos: 0,
      temporizador: null,
      enVuelo: false, // hay una foto pedida
      proximo: 0, // hora del próximo reintento
      desde: 0, // hora de la última petición (foto o MJPEG)
      firma: 0, // resumen del último frame visto del MJPEG
      cambio: 0, // última vez que llegó un frame del MJPEG
    };
    img.addEventListener('load', () => {
      if (!this.activo || r.modo !== 'foto' || !r.enVuelo) return;
      r.enVuelo = false;
      r.intentos = 0; // la espera vuelve a 2 s
      this._marcarVivo(r);
      r.temporizador = setTimeout(() => this._pedirFoto(r), PAUSA_FOTO_MS);
    });
    img.addEventListener('error', () => {
      // 503 (sin señal o demasiados espectadores), 404 o red caída: el <img> no distingue
      if (!this.activo || r.modo !== 'foto' || !r.enVuelo) return;
      r.enVuelo = false;
      this._sinSenal(r);
    });
    video.addEventListener('load', () => {
      // Chrome avisa con el primer frame del MJPEG; Firefox, con cada uno
      if (!this.activo || r.modo !== 'video') return;
      r.intentos = 0;
      r.cambio = Date.now();
      this._marcarVivo(r);
    });
    video.addEventListener('error', () => {
      if (!this.activo || r.modo !== 'video' || r.estado === 'sin-senal') return;
      this._sinSenal(r);
    });
    this._pintarEstado(r);
    return r;
  }

  _quitar(r) {
    if (this.ampliado === r) this._reducir(false);
    this._poner(r, 'parado');
    r.el.remove();
    this.recuadros.delete(r.id);
  }

  /** Cambia lo que pide el recuadro: corta lo anterior y arranca lo nuevo. */
  _poner(r, modo) {
    clearTimeout(r.temporizador);
    r.temporizador = null;
    if (modo !== 'video') r.video.removeAttribute('src'); // corta el MJPEG
    if (modo === 'parado') r.img.removeAttribute('src'); // corta la foto en vuelo
    r.enVuelo = false;
    r.modo = modo;
    r.intentos = 0;
    if (modo === 'foto' || modo === 'video') {
      this._arrancar(r);
    } else {
      r.estado = 'parado';
      this._pintarEstado(r);
    }
  }

  _arrancar(r) {
    r.temporizador = null;
    if (!this.activo || (r.modo !== 'foto' && r.modo !== 'video')) return;
    r.estado = 'conectando';
    this._pintarEstado(r);
    if (r.modo === 'foto') {
      this._pedirFoto(r);
    } else {
      r.desde = Date.now();
      r.firma = 0;
      r.cambio = r.desde;
      r.video.src = `/api/camara/${r.id}?t=${++this.serie}`;
    }
  }

  _pedirFoto(r) {
    r.temporizador = null;
    if (!this.activo || r.modo !== 'foto') return;
    r.enVuelo = true;
    r.desde = Date.now();
    r.img.src = `/api/camara/${r.id}/foto?t=${++this.serie}`;
  }

  _marcarVivo(r) {
    if (r.estado === 'vivo') return;
    r.estado = 'vivo';
    this._pintarEstado(r);
  }

  /** Error, 503 o corte: «Sin señal» y reintento con espera creciente (2 a 30 s). */
  _sinSenal(r) {
    const espera = esperaReintento(r.intentos);
    r.intentos++;
    clearTimeout(r.temporizador);
    if (r.modo === 'video') r.video.removeAttribute('src');
    r.estado = 'sin-senal';
    r.proximo = Date.now() + espera;
    this._pintarEstado(r);
    r.temporizador = setTimeout(() => this._arrancar(r), espera);
  }

  _pintarEstado(r) {
    r.el.dataset.estado = r.estado;
    r.punto.className = CLASE_PUNTO[r.estado];
    r.estadoTexto.textContent = TEXTO_ESTADO[r.estado];
    r.aviso.hidden = r.estado !== 'sin-senal';
    if (r.estado === 'sin-senal') this._pintarCuentaAtras(r, Date.now());
    const accion = this.ampliado === r ? 'Volver a la cuadrícula' : 'Ver en grande';
    r.el.setAttribute('aria-label', `Cámara ${r.id} · ${r.nombre}: ${TEXTO_ESTADO[r.estado]}. ${accion}`);
  }

  _pintarCuentaAtras(r, ahora) {
    const s = Math.max(1, Math.ceil((r.proximo - ahora) / 1000));
    r.avisoDetalle.textContent = `Nuevo intento en ${s} s`;
  }

  /** Resumen barato de lo que muestra un `<img>` (32×24 píxeles); 0 si todavía no hay imagen. */
  _firma(img) {
    if (!img.naturalWidth) return 0;
    try {
      const c = this.muestra;
      c.drawImage(img, 0, 0, c.canvas.width, c.canvas.height);
      const d = c.getImageData(0, 0, c.canvas.width, c.canvas.height).data;
      let h = 2166136261;
      for (let i = 0; i < d.length; i++) h = Math.imul(h ^ d[i], 16777619);
      return h >>> 0 || 1;
    } catch (e) {
      return 0;
    }
  }

  _tic() {
    const ahora = Date.now();
    for (const r of this.recuadros.values()) {
      if (r.estado === 'sin-senal') {
        this._pintarCuentaAtras(r, ahora);
      } else if (r.modo === 'foto') {
        if (r.enVuelo && ahora - r.desde > PLAZO_MS) {
          r.enVuelo = false;
          r.img.removeAttribute('src'); // cancela la petición colgada
          this._sinSenal(r);
        }
      } else if (r.modo === 'video') {
        if (r.estado === 'conectando') {
          if (ahora - r.desde > PLAZO_MS) this._sinSenal(r);
        } else if (r.estado === 'vivo') {
          // Un MJPEG que la pasarela cierra (cámara callada 5 s) no avisa en Chrome: la imagen se queda quieta.
          const f = this._firma(r.video);
          if (f !== 0 && f !== r.firma) {
            r.firma = f;
            r.cambio = ahora;
          } else if (ahora - r.cambio > QUIETO_MS) {
            this._arrancar(r); // si la cámara no responde, el error lleva a «Sin señal»
          }
        }
      }
    }
    this._pintarEtiquetas(ahora);
  }

  /** Etiqueta «Ana Torres · hace 12 s» (o «Desconocido», en naranja) de cada recuadro. */
  _pintarEtiquetas(ahora) {
    if (this.ultimasSucias) {
      this.ultimas = ultimaPorCamara(this.modelo.filas);
      this.ultimasSucias = false;
    }
    for (const r of this.recuadros.values()) {
      const u = this.ultimas.get(r.id);
      if (!u) {
        r.ultima.hidden = true;
        continue;
      }
      const desconocido = u.nombre === null;
      r.ultima.textContent = `${desconocido ? 'Desconocido' : u.nombre} · ${haceTexto(ahora - u.horaMs)}`;
      r.ultima.classList.toggle('desconocido', desconocido);
      r.ultima.hidden = false;
    }
  }

  // ------------------------------------------------------------------ ampliar

  _alternar(fig) {
    if (!fig || !this.activo) return;
    const r = this.recuadros.get(Number(fig.dataset.camara));
    if (!r) return;
    if (this.ampliado === r) this._reducir(true);
    else if (!this.ampliado) this._ampliar(r);
  }

  /** El recuadro ocupa la vista con el MJPEG; los demás se pausan (no se ven y no gastan conexiones). */
  _ampliar(r) {
    this.ampliado = r;
    r.el.classList.add('ampliado');
    for (const x of this.recuadros.values()) this._poner(x, x === r ? 'video' : 'pausa');
  }

  /** Vuelve a la cuadrícula: quita el `src` del MJPEG y retoma el sondeo de fotos. */
  _reducir(enfocar) {
    const r = this.ampliado;
    if (!r) return;
    this.ampliado = null;
    r.el.classList.remove('ampliado');
    for (const x of this.recuadros.values()) this._poner(x, this._modoBase());
    if (enfocar) r.el.focus();
  }
}
