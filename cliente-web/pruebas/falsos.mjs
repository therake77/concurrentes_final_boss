// Clúster falso en memoria para las pruebas unitarias de la sesión y del canal de archivos: habla el protocolo real
// (tramas y cargas de interfaces.md §2 y §2.4) pero sin red. Cada nodo ve el mismo log; se puede matar, congelar,
// atrasar, hacerle perder un EVENT o repetirle EVENT viejos.

import { Acumulador, Escritor, Lector, codificarTrama } from '../js/trama.js';
import { Tipos } from '../js/mensajes.js';
import { sha256 } from '../js/sha256.js';
import { aHex } from '../js/trama.js';
import * as E from '../js/entradas.js';
import { ErrorTunel } from '../js/transporte.js';

function cargaError(codigo, reqId, mensaje) {
  return new Escritor().u16(codigo).u64(reqId).str(mensaje).aBytes();
}

export class ClusterFalso {
  constructor(ids = [1, 2, 3, 4], corrida = 'prueba') {
    this.ids = ids;
    this.corrida = corrida;
    /** log[i-1] = vista para clientes de la entrada i */
    this.log = [];
    this.nodos = new Map(ids.map((id) => [id, new NodoFalso(this, id)]));
    this.almacen = new Map(); // shaHex -> bytes
    /** Peticiones recibidas, para las aserciones: {nodo, tipo, ...} */
    this.peticiones = [];
    // Administración: SUBMIT y MODEL_ACTIVATE.
    this.lider = 0; // si no es 0, los demás nodos responden REDIRECT hacia él
    this.sinQuorum = 0; // cuántos SUBMIT/MODEL_ACTIVATE más responden ERROR 5
    this.claves = new Map(); // `${origen}#${seq}` -> índice (idempotencia)
    this.modelos = new Set(); // shaHex de los modelos «importados en los AIController»
  }

  /** Estado de cámaras y versiones al final del log (lo que validaría la máquina de estados). */
  estadoActual() {
    const camaras = new Set();
    const versiones = { 1: 0, 2: 0 };
    for (const e of this.log) {
      const s = E.sobre(e);
      if (s.tipo === E.TipoEntrada.CAMERA_ADD) camaras.add(E.altaCamara(s.cuerpo).id);
      else if (s.tipo === E.TipoEntrada.CAMERA_REMOVE) camaras.delete(E.bajaCamara(s.cuerpo));
      else if (s.tipo === E.TipoEntrada.MODEL_ACTIVE) versiones[E.tipoModelo(s.cuerpo)]++;
    }
    return { camaras, versiones };
  }

  nodo(id) {
    return this.nodos.get(id);
  }

  /** Agrega una entrada al log y la reparte a los nodos vivos suscritos. Devuelve su índice. */
  agregar(entrada) {
    this.log.push(entrada);
    const indice = this.log.length;
    for (const n of this.nodos.values()) n.alAgregar(indice);
    return indice;
  }

  poner(bytes) {
    const id = aHex(sha256(bytes));
    this.almacen.set(id, bytes);
    return id;
  }

  /** Fábrica de túneles compatible con Conexion.abrir. */
  fabrica = async ({ nodo, puerto, alTrama, alCierre }) => {
    const n = this.nodos.get(nodo);
    if (!n || !n.vivo) throw new ErrorTunel(502, `no se pudo conectar al nodo ${nodo}`);
    await new Promise((r) => setImmediate(r));
    if (!n.vivo) throw new ErrorTunel(502, `no se pudo conectar al nodo ${nodo}`);
    return n.abrir(puerto, alTrama, alCierre);
  };
}

export class NodoFalso {
  constructor(cluster, id) {
    this.cluster = cluster;
    this.id = id;
    this.vivo = true;
    this.congelado = false; // no responde nada pero tampoco cierra
    this.atraso = 0; // cuántas entradas del final del log no ve todavía
    this.saltar = new Set(); // índices cuyo EVENT en vivo se pierde (para provocar una brecha)
    this.repetir = 0; // al suscribirse, reenvía este número de EVENT anteriores a `desde + 1`
    this.maxBrecha = Infinity; // SUBSCRIBE con una brecha mayor responde ERROR 13
    this.tuneles = new Set();
  }

  get visible() {
    return Math.max(0, this.cluster.log.length - this.atraso);
  }

  matar() {
    this.vivo = false;
    for (const t of [...this.tuneles]) t.cierreRemoto('nodo');
  }

  revivir() {
    this.vivo = true;
  }

  /** Deja de ver `n` entradas del final (nodo atrasado). */
  atrasar(n) {
    this.atraso = n;
  }

  igualar() {
    this.atraso = 0;
    for (const t of this.tuneles) if (t.desde !== null) t.empujarPendientes();
  }

  abrir(puerto, alTrama, alCierre) {
    const nodo = this;
    const acum = new Acumulador();
    const t = {
      puerto,
      desde: null, // índice desde el que está suscrito (null: no suscrito)
      enviado: 0, // último índice entregado como EVENT
      cerrado: false,
      enviar(bytes) {
        if (t.cerrado) throw new Error('túnel cerrado');
        setImmediate(() => {
          if (t.cerrado || !nodo.vivo || nodo.congelado) return;
          for (const tr of acum.empujar(bytes)) nodo.atender(t, tr);
        });
      },
      cerrar() {
        if (t.cerrado) return;
        t.cerrado = true;
        nodo.tuneles.delete(t);
        alCierre('local');
      },
      cierreRemoto(motivo) {
        if (t.cerrado) return;
        t.cerrado = true;
        nodo.tuneles.delete(t);
        setImmediate(() => alCierre(motivo));
      },
      responder(tipo, carga) {
        if (t.cerrado || nodo.congelado) return;
        setImmediate(() => {
          if (!t.cerrado) alTrama({ tipo, carga });
        });
      },
      empujarPendientes() {
        if (t.desde === null) return;
        for (let i = t.enviado + 1; i <= nodo.visible; i++) {
          t.enviado = i;
          if (nodo.saltar.has(i)) continue;
          t.responder(Tipos.EVENT, new Escritor().u64(i).bytes(nodo.cluster.log[i - 1]).aBytes());
        }
      },
    };
    this.tuneles.add(t);
    return t;
  }

  alAgregar() {
    for (const t of this.tuneles) t.empujarPendientes();
  }

  atender(t, tr) {
    const l = new Lector(tr.carga);
    this.cluster.peticiones.push({ nodo: this.id, tipo: tr.tipo, puerto: t.puerto });
    switch (tr.tipo) {
      case Tipos.STATE_REQ:
        t.responder(
          Tipos.STATE_RESP,
          new Escritor()
            .u8(this.id).str('js').u8(2).str(this.cluster.corrida).u8(1).u8(this.id === 1 ? 2 : 0).u64(0).u32(0)
            .u8(1).u64(this.visible).u64(this.visible).bytes(new Uint8Array(32)).u16(0).aBytes()
        );
        break;
      case Tipos.CLIENT_HELLO: {
        const reqId = l.u64();
        const w = new Escritor().u64(reqId).u8(this.id).u8(1).u64(this.visible).u16(this.cluster.ids.length);
        for (const id of this.cluster.ids) w.u8(id).str('127.0.0.1').u16(7000 + id).u16(7100 + id);
        t.responder(Tipos.CLIENT_WELCOME, w.aBytes());
        break;
      }
      case Tipos.CATALOG_REQ:
        t.responder(Tipos.CATALOG, this.catalogo(l.u64()));
        break;
      case Tipos.HISTORY_REQ: {
        const reqId = l.u64();
        const despues = l.u64();
        const limite = l.u32();
        const items = [];
        let i = despues;
        while (i < this.visible && items.length < limite) {
          i++;
          items.push(new Escritor().u64(i).bytes(this.cluster.log[i - 1]).aBytes());
        }
        t.responder(
          Tipos.HISTORY_RESP,
          new Escritor().u64(reqId).u8(i < this.visible ? 1 : 0).u32(items.length).crudo(concat(items)).aBytes()
        );
        break;
      }
      case Tipos.SUBSCRIBE: {
        const reqId = l.u64();
        const desde = l.u64();
        if (desde < this.visible && this.visible - desde > this.maxBrecha) {
          t.responder(Tipos.ERROR, cargaError(13, reqId, 'brecha demasiado grande'));
          break;
        }
        t.responder(Tipos.SUBSCRIBE_OK, new Escritor().u64(reqId).u64(this.visible).aBytes());
        t.desde = desde;
        // Un nodo atrasado (desde > visible) entrega los índices que le faltan cuando los aplica, pero nunca los
        // que el cliente ya tiene (Applier.suscribir: la suscripción queda en `desde`). `repetir` reenvía además
        // los `repetir` anteriores, para probar que el cliente descarta repetidos.
        t.enviado = Math.max(0, desde - this.repetir);
        t.empujarPendientes();
        break;
      }
      case Tipos.SUBMIT: {
        const reqId = l.u64();
        const entrada = l.bytes();
        if (this._redirigir(t) || this._sinQuorum(t, reqId)) break;
        const s = E.sobre(entrada);
        const clave = `${s.origen}#${s.seq}`;
        if (this.cluster.claves.has(clave)) {
          t.responder(Tipos.SUBMIT_OK, new Escritor().u64(reqId).u64(this.cluster.claves.get(clave)).aBytes());
          break;
        }
        const { camaras } = this.cluster.estadoActual();
        let codigo = 0;
        if (s.tipo === E.TipoEntrada.CAMERA_ADD && camaras.has(E.altaCamara(s.cuerpo).id)) codigo = 32;
        else if (s.tipo === E.TipoEntrada.CAMERA_REMOVE && !camaras.has(E.bajaCamara(s.cuerpo))) codigo = 33;
        if (codigo) {
          t.responder(Tipos.ERROR, cargaError(codigo, reqId, codigo === 32 ? 'ya existe' : 'no existe'));
          break;
        }
        const indice = this.cluster.agregar(entrada);
        this.cluster.claves.set(clave, indice);
        t.responder(Tipos.SUBMIT_OK, new Escritor().u64(reqId).u64(indice).aBytes());
        break;
      }
      case Tipos.MODEL_ACTIVATE: {
        const reqId = l.u64();
        const tipo = l.u8();
        const sha = l.bytes();
        if (this._redirigir(t) || this._sinQuorum(t, reqId)) break;
        if (!this.cluster.modelos.has(aHex(sha))) {
          t.responder(Tipos.ERROR, cargaError(10, reqId, 'modelo no encontrado'));
          break;
        }
        const cuerpo = new Escritor().u8(tipo).bytes(sha).aBytes();
        const indice = this.cluster.agregar(E.codificarSobre(E.TipoEntrada.MODEL_ACTIVE, `modelo-${aHex(sha).slice(0, 16)}`, 1, cuerpo));
        const version = this.cluster.estadoActual().versiones[tipo];
        t.responder(Tipos.MODEL_ACTIVATE_OK, new Escritor().u64(reqId).u64(indice).u32(version).aBytes());
        break;
      }
      case Tipos.FILE_GET: {
        const reqId = l.u64();
        const id = l.bytes();
        const datos = this.cluster.almacen.get(aHex(id));
        if (datos) {
          t.responder(Tipos.FILE_DATA, new Escritor().u64(reqId).bytes(id).bytes(this.cluster.corromper ? datos.slice(1) : datos).aBytes());
        } else {
          t.responder(Tipos.ERROR, cargaError(10, reqId, 'blob no encontrado'));
        }
        break;
      }
      default:
        break;
    }
  }

  _redirigir(t) {
    const lider = this.cluster.lider;
    if (!lider || lider === this.id) return false;
    t.responder(Tipos.REDIRECT, new Escritor().u8(lider).str('127.0.0.1').u16(7000 + lider).aBytes());
    return true;
  }

  _sinQuorum(t, reqId) {
    if (this.cluster.sinQuorum <= 0) return false;
    this.cluster.sinQuorum--;
    t.responder(Tipos.ERROR, cargaError(5, reqId, 'sin quórum'));
    return true;
  }

  /** CATALOG con el estado al último índice visible. */
  catalogo(reqId) {
    const personas = [];
    const camaras = new Map();
    let vEmb = 0;
    let vDet = 0;
    for (let i = 1; i <= this.visible; i++) {
      const s = E.sobre(this.cluster.log[i - 1]);
      if (s.tipo === E.TipoEntrada.PERSON_ADD) personas.push(E.nombrePersona(s.cuerpo));
      else if (s.tipo === E.TipoEntrada.CAMERA_ADD) {
        const c = E.altaCamara(s.cuerpo);
        camaras.set(c.id, c);
      } else if (s.tipo === E.TipoEntrada.CAMERA_REMOVE) camaras.delete(E.bajaCamara(s.cuerpo));
      else if (s.tipo === E.TipoEntrada.MODEL_ACTIVE) {
        if (E.tipoModelo(s.cuerpo) === 1) vDet++;
        else vEmb++;
      }
    }
    const w = new Escritor().u64(reqId).u64(this.visible).u32(vEmb).u32(vDet).u16(personas.length);
    personas.forEach((n, i) => w.u32(i + 1).str(n));
    w.u16(camaras.size);
    for (const c of camaras.values()) w.u16(c.id).str(c.nombre).str(c.url);
    return w.aBytes();
  }
}

function concat(partes) {
  const w = new Escritor();
  for (const p of partes) w.crudo(p);
  return w.aBytes();
}

/** Espera hasta que `condicion()` sea verdadera (o falla con `mensaje`). */
export async function esperar(condicion, ms = 3000, mensaje = 'condición') {
  const fin = Date.now() + ms;
  while (Date.now() < fin) {
    if (condicion()) return;
    await new Promise((r) => setTimeout(r, 5));
  }
  throw new Error(`tiempo agotado esperando: ${mensaje}`);
}

export { codificarTrama };
