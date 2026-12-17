// Mensajes cliente <-> MainServer (docs/interfaces.md §1.2, §2 y §2.4). Codifican las peticiones y decodifican las
// respuestas. Sin estado y sin dependencias del navegador.

import { Escritor, Lector, MalFormada, aHex } from './trama.js';

export const Tipos = Object.freeze({
  ERROR: 0x01,
  PING: 0x02,
  PONG: 0x03,
  STATE_REQ: 0x04,
  STATE_RESP: 0x05,
  CLIENT_HELLO: 0x10,
  CLIENT_WELCOME: 0x11,
  REDIRECT: 0x12,
  SUBMIT: 0x13,
  SUBMIT_OK: 0x14,
  EVENT: 0x15,
  HISTORY_REQ: 0x16,
  HISTORY_RESP: 0x17,
  SUBSCRIBE: 0x18,
  SUBSCRIBE_OK: 0x19,
  ENROLL: 0x1a,
  ENROLL_OK: 0x1b,
  MODEL_ACTIVATE: 0x1c,
  MODEL_ACTIVATE_OK: 0x1d,
  CATALOG_REQ: 0x1e,
  CATALOG: 0x1f,
  FILE_PUT: 0x70,
  FILE_PUT_OK: 0x71,
  FILE_GET: 0x72,
  FILE_DATA: 0x73,
});

/** Papel declarado en CLIENT_HELLO. */
export const Papel = Object.freeze({ VIGILANTE: 1, REGISTROS: 2, ALTA: 3, ADMINISTRACION: 4, BANCO: 5 });

/** Códigos de ERROR que el cliente distingue (interfaces.md §1.2). */
export const CodigoError = Object.freeze({
  MAL_FORMADA: 1,
  SIN_QUORUM: 5,
  BLOB_NO_ENCONTRADO: 10,
  TIPO_NO_PERMITIDO: 12,
  BRECHA_GRANDE: 13,
});

/** `ERROR` recibido del nodo. */
export class ErrorRemoto extends Error {
  constructor(codigo, mensaje, reqId = 0) {
    super(`ERROR ${codigo}: ${mensaje}`);
    this.name = 'ErrorRemoto';
    this.codigo = codigo;
    this.reqId = reqId;
  }
}

// ------------------------------------------------------------------ peticiones

export function clientHello(reqId, idCliente, papel) {
  return new Escritor().u64(reqId).str(idCliente).u8(papel).aBytes();
}

export function submit(reqId, entrada) {
  return new Escritor().u64(reqId).bytes(entrada).aBytes();
}

export function historyReq(reqId, despuesDeIndice, limite) {
  return new Escritor().u64(reqId).u64(despuesDeIndice).u32(limite).aBytes();
}

export function subscribe(reqId, desdeIndice) {
  return new Escritor().u64(reqId).u64(desdeIndice).aBytes();
}

export function catalogReq(reqId) {
  return new Escritor().u64(reqId).aBytes();
}

/** `MODEL_ACTIVATE`: u64 reqId, u8 tipoModelo (1 detector, 2 embeddings), sha modelo. */
export function modelActivate(reqId, tipoModelo, sha) {
  return new Escritor().u64(reqId).u8(tipoModelo).bytes(sha).aBytes();
}

export function filePut(reqId, sha, datos) {
  return new Escritor().u64(reqId).bytes(sha).bytes(datos).aBytes();
}

export function fileGet(reqId, sha) {
  return new Escritor().u64(reqId).bytes(sha).aBytes();
}

// ------------------------------------------------------------------ respuestas

/** `ERROR`: u16 código, u64 reqId (0 si no aplica), str mensaje. */
export function error(carga) {
  const l = new Lector(carga);
  const codigo = l.u16();
  const reqId = l.u64();
  const mensaje = l.str();
  l.fin();
  return { codigo, reqId, mensaje };
}

/** `CLIENT_WELCOME`: reqId, idNodo, idLíder (0 = desconocido), índiceConfirmado y la lista de instancias. */
export function clientWelcome(carga) {
  const l = new Lector(carga);
  const b = { reqId: l.u64(), idNodo: l.u8(), idLider: l.u8(), indice: l.u64(), instancias: [] };
  const n = l.u16();
  for (let i = 0; i < n; i++) {
    b.instancias.push({ id: l.u8(), host: l.str(), puertoClientes: l.u16(), puertoArchivos: l.u16() });
  }
  l.fin();
  return b;
}

export function redirect(carga) {
  const l = new Lector(carga);
  const r = { idNodo: l.u8(), host: l.str(), puertoClientes: l.u16() };
  l.fin();
  return r;
}

/** `SUBMIT_OK`, `SUBSCRIBE_OK`: reqId e índice. */
export function indice(carga) {
  const l = new Lector(carga);
  const r = { reqId: l.u64(), indice: l.u64() };
  l.fin();
  return r;
}

/** `EVENT`: u64 índice, bytes entrada (vista para clientes, maquina-estados.md §5). */
export function evento(carga) {
  const l = new Lector(carga);
  const e = { indice: l.u64(), entrada: l.bytes() };
  l.fin();
  return e;
}

/** `HISTORY_RESP`: reqId, hayMás, n × (índice, entrada). */
export function historyResp(carga) {
  const l = new Lector(carga);
  const h = { reqId: l.u64(), hayMas: l.u8() !== 0, entradas: [] };
  const n = l.u32();
  for (let i = 0; i < n; i++) h.entradas.push({ indice: l.u64(), entrada: l.bytes() });
  l.fin();
  return h;
}

/** `MODEL_ACTIVATE_OK`: reqId, índice de la entrada `MODEL_ACTIVE` y la versión nueva de ese tipo de modelo. */
export function modelActivateOk(carga) {
  const l = new Lector(carga);
  const r = { reqId: l.u64(), indice: l.u64(), version: l.u32() };
  l.fin();
  return r;
}

/** `CATALOG`: estado de personas y cámaras al índice dado. */
export function catalog(carga) {
  const l = new Lector(carga);
  const c = {
    reqId: l.u64(),
    indice: l.u64(),
    versionEmbeddings: l.u32(),
    versionDetector: l.u32(),
    personas: new Map(),
    camaras: [],
  };
  const np = l.u16();
  for (let i = 0; i < np; i++) {
    const id = l.u32();
    c.personas.set(id, l.str());
  }
  const nc = l.u16();
  for (let i = 0; i < nc; i++) {
    const id = l.u16();
    const nombre = l.str();
    c.camaras.push({ id, nombre, url: l.str() });
  }
  l.fin();
  return c;
}

/** `FILE_PUT_OK`: reqId y cantidad de copias. */
export function filePutOk(carga) {
  const l = new Lector(carga);
  const r = { reqId: l.u64(), copias: l.u8() };
  l.fin();
  return r;
}

/** `FILE_DATA`: reqId, idTrozo (32 B) y datos. */
export function fileData(carga) {
  const l = new Lector(carga);
  const r = { reqId: l.u64(), id: l.bytes(), datos: l.bytes() };
  l.fin();
  return r;
}

/**
 * Los primeros campos de `STATE_RESP` (Dog `protocolo-cable.md` §3.3): lo que le sirve a un cliente para mostrar el
 * estado de la instancia. Los contadores del final se ignoran.
 */
export function stateResp(carga) {
  const l = new Lector(carga);
  const s = {
    idNodo: l.u8(),
    lenguaje: l.str(),
    algoritmo: l.u8(),
    corrida: l.str(),
    estado: l.u8(),
    rol: l.u8(),
    epoca: l.u64(),
    ronda: l.u32(),
    idLider: l.u8(),
    indiceConfirmado: l.u64(),
    ultimoIndice: l.u64(),
    hashHistorial: aHex(l.bytes()),
  };
  return s;
}

const ALGORITMOS = { 2: 'VR', 3: 'Tendermint', 4: 'Narwhal', 5: 'HotStuff' };

export function nombreAlgoritmo(n) {
  return ALGORITMOS[n] || `algoritmo ${n}`;
}

/** Tipos cuya carga empieza por el reqId de la petición que responden. */
export const RESPUESTAS_CON_REQID = new Set([
  Tipos.CLIENT_WELCOME,
  Tipos.SUBMIT_OK,
  Tipos.HISTORY_RESP,
  Tipos.SUBSCRIBE_OK,
  Tipos.ENROLL_OK,
  Tipos.MODEL_ACTIVATE_OK,
  Tipos.CATALOG,
  Tipos.FILE_PUT_OK,
  Tipos.FILE_DATA,
]);

export { MalFormada };
