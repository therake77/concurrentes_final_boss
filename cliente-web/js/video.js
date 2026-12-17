// Video en vivo de todas las cámaras del catálogo, en una cuadrícula. Cada recuadro es un <img> con el MJPEG que
// relaya la pasarela en GET /api/camara/<id> (el navegador nunca habla con las cámaras). Si un video se corta (sin
// señal, demasiados espectadores, la cámara se reinicia), el recuadro lo dice y reintenta a los pocos segundos.
//
// Sin hilos propios: todo corre en el hilo de la página; los reintentos son setTimeout.

const REINTENTO_MS = 3000;

/** Rutas de la pasarela para una cámara. */
export function urlVideo(id, base = '') {
  return `${base}/api/camara/${encodeURIComponent(id)}`;
}

/**
 * Qué recuadros hay que crear, quitar o renombrar para pasar de `actuales` (Map id -> nombre en pantalla) a `camaras`
 * (Map id -> nombre del catálogo). Las listas salen ordenadas por id.
 */
export function diferencias(actuales, camaras) {
  const crear = [];
  const renombrar = [];
  const quitar = [];
  for (const [id, nombre] of camaras) {
    if (!actuales.has(id)) crear.push(id);
    else if (actuales.get(id) !== nombre) renombrar.push(id);
  }
  for (const id of actuales.keys()) if (!camaras.has(id)) quitar.push(id);
  const orden = (a, b) => a - b;
  return { crear: crear.sort(orden), renombrar: renombrar.sort(orden), quitar: quitar.sort(orden) };
}

export class VideoCamaras {
  /** `cuadricula`: contenedor de los recuadros; `vacio`: mensaje cuando no hay cámaras en el catálogo. */
  constructor({ modelo, cuadricula, vacio, base = '' }) {
    this.modelo = modelo;
    this.cuadricula = cuadricula;
    this.vacio = vacio;
    this.base = base;
    this.recuadros = new Map(); // id -> { fig, img, titulo, aviso, nombre, reintento }
  }

  /** Llamar cuando cambia el catálogo: agrega, quita y renombra recuadros sin cortar los videos que siguen. */
  alCambiar() {
    const camaras = this.modelo.camaras;
    const actuales = new Map([...this.recuadros].map(([id, r]) => [id, r.nombre]));
    const d = diferencias(actuales, camaras);
    for (const id of d.quitar) this.quitar(id);
    for (const id of d.renombrar) {
      const r = this.recuadros.get(id);
      r.nombre = camaras.get(id);
      r.titulo.textContent = `${r.nombre} · cámara ${id}`;
    }
    for (const id of d.crear) this.crear(id, camaras.get(id));
    // Orden por id en pantalla.
    for (const id of [...this.recuadros.keys()].sort((a, b) => a - b)) this.cuadricula.appendChild(this.recuadros.get(id).fig);
    this.vacio.hidden = this.recuadros.size > 0;
  }

  crear(id, nombre) {
    const fig = document.createElement('figure');
    fig.className = 'recuadro';
    const img = document.createElement('img');
    img.alt = `Video en vivo de ${nombre}`;
    img.decoding = 'async';
    const aviso = document.createElement('p');
    aviso.className = 'sin-senal';
    aviso.textContent = 'Conectando…';
    const titulo = document.createElement('figcaption');
    titulo.textContent = `${nombre} · cámara ${id}`;
    fig.append(img, aviso, titulo);
    const r = { fig, img, titulo, aviso, nombre, reintento: null };
    img.addEventListener('load', () => {
      aviso.hidden = true;
      fig.classList.remove('caida');
    });
    img.addEventListener('error', () => this.caida(id));
    this.recuadros.set(id, r);
    this.conectar(id);
  }

  conectar(id) {
    const r = this.recuadros.get(id);
    if (!r) return;
    r.reintento = null;
    // El parámetro evita que el navegador reutilice una respuesta anterior al reintentar.
    r.img.src = `${urlVideo(id, this.base)}?t=${Date.now()}`;
  }

  caida(id) {
    const r = this.recuadros.get(id);
    if (!r || r.reintento) return;
    r.fig.classList.add('caida');
    r.aviso.hidden = false;
    r.aviso.textContent = 'Sin señal; reintentando…';
    r.reintento = setTimeout(() => this.conectar(id), REINTENTO_MS);
  }

  quitar(id) {
    const r = this.recuadros.get(id);
    if (!r) return;
    if (r.reintento) clearTimeout(r.reintento);
    r.img.removeAttribute('src'); // corta la conexión MJPEG
    r.fig.remove();
    this.recuadros.delete(id);
  }

  /** Corta todos los videos (al cerrar la página). */
  cerrar() {
    for (const id of [...this.recuadros.keys()]) this.quitar(id);
  }
}
