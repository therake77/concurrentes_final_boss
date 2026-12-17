// Arranque del cliente web vigilante: pide los nodos a la pasarela, genera (una vez) el idCliente `web-<8 hex>` y
// arma sesión, canal de archivos, interfaz y muro de cámaras, y alterna las vistas «Detecciones» y «Cámaras».
// El HTML solo carga este módulo.

import { cargarConfig, abrirTunel } from './transporte.js';
import { ModeloVigilante } from './modelo.js';
import { SesionVigilante } from './sesion.js';
import { CanalArchivos } from './archivos.js';
import { Interfaz } from './interfaz.js';
import { Administrador, PanelAdmin } from './panel-admin.js';
import { Muro } from './muro.js';
import { aHex } from './trama.js';

const CLAVE_ID = 'vigia.idCliente';

/** `web-<8 hex aleatorios>`, generado una vez por instalación (interfaces.md §2.1) y guardado en localStorage. */
export function idClienteGuardado() {
  try {
    const guardado = window.localStorage.getItem(CLAVE_ID);
    if (guardado && /^web-[0-9a-f]{8}$/.test(guardado)) return guardado;
  } catch (e) {
    // localStorage bloqueado: se genera uno para esta pestaña
  }
  const id = `web-${aHex(crypto.getRandomValues(new Uint8Array(4)))}`;
  try {
    window.localStorage.setItem(CLAVE_ID, id);
  } catch (e) {
    // no se pudo guardar; sigue valiendo para esta sesión
  }
  return id;
}

const VISTAS = { detecciones: 'Detecciones', camaras: 'Cámaras' };

/**
 * Vistas «Detecciones» y «Cámaras» de la barra superior. El muro solo pide imágenes mientras su vista se ve (y la
 * pestaña está visible); al salir, las corta. La vista queda en el fragmento (#camaras) para que una recarga la
 * conserve.
 */
function prepararVistas(muro) {
  const botones = document.querySelectorAll('[data-vista]');
  let actual = 'detecciones';
  const mostrar = (vista) => {
    actual = vista in VISTAS ? vista : 'detecciones';
    for (const b of botones) b.setAttribute('aria-current', b.dataset.vista === actual ? 'page' : 'false');
    document.getElementById('vista-detecciones').hidden = actual !== 'detecciones';
    document.getElementById('vista-camaras').hidden = actual !== 'camaras';
    document.title = `Vigía · ${VISTAS[actual]}`;
    if (muro && actual === 'camaras' && document.visibilityState === 'visible') muro.activar();
    else if (muro) muro.desactivar();
  };
  for (const b of botones) {
    b.addEventListener('click', () => {
      const vista = b.dataset.vista;
      history.replaceState(null, '', vista === 'camaras' ? '#camaras' : location.pathname + location.search);
      mostrar(vista);
    });
  }
  document.addEventListener('visibilitychange', () => mostrar(actual));
  mostrar(location.hash === '#camaras' ? 'camaras' : 'detecciones');
}

function mostrarFalla(texto) {
  const caja = document.getElementById('falla');
  caja.textContent = texto;
  caja.hidden = false;
}

async function arrancar() {
  const base = ''; // la pasarela sirve esta página: rutas relativas, mismo origen
  let cfg;
  try {
    cfg = await cargarConfig(base);
  } catch (e) {
    mostrarFalla(
      'No se pudo hablar con la pasarela (/api/config). Esta página tiene que abrirse desde la pasarela, por ejemplo ' +
        'http://127.0.0.1:8080/, no como archivo.'
    );
    prepararVistas(null);
    return;
  }
  if (cfg.nodos.length === 0) {
    mostrarFalla('La pasarela no informa ningún nodo del clúster.');
    prepararVistas(null);
    return;
  }
  const fabrica = (p) => abrirTunel({ ...p, base });
  const idCliente = idClienteGuardado();
  document.getElementById('id-cliente').textContent = idCliente;

  const modelo = new ModeloVigilante();
  const ref = { ui: null };
  const sesion = new SesionVigilante({
    fabrica,
    modelo,
    nodos: cfg.nodos,
    idCliente,
    plazos: { respuestaMs: Math.max(cfg.plazoPeticionMs, 3000) },
    alEstado: (e) => ref.ui && ref.ui.alEstado(e),
  });
  const canal = new CanalArchivos({
    fabrica,
    nodos: () => sesion.candidatos,
    preferido: () => sesion.nodoActual(),
    plazoMs: Math.max(cfg.plazoPeticionMs, 3000) + 3000,
  });
  ref.ui = new Interfaz({ modelo, canal, sesion });
  const admin = new Administrador({
    fabrica,
    nodos: () => sesion.candidatos,
    preferido: () => sesion.nodoActual(),
    idCliente,
  });
  const panel = new PanelAdmin({ modelo, admin });
  const muro = new Muro({ modelo });
  modelo.oyente = (c) => {
    ref.ui.alCambiar(c);
    muro.alCambiar(c);
    if (c.catalogo) panel.alCambiar();
  };
  prepararVistas(muro);
  window.addEventListener('pagehide', () => {
    muro.desactivar();
    sesion.cerrar();
    canal.cerrar();
  });
  void sesion.iniciar();
}

arrancar();
