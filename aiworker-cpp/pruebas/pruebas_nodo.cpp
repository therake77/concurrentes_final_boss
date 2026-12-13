// Pruebas del proceso AIWorker: tramas (ejemplos de interfaces.md §3 y §4), SHA-256, cálculo y un Trabajador real
// contra un controller de mentira por un socket de 127.0.0.1. Código de salida distinto de cero si algo falla.

#include <cmath>
#include <cstdio>
#include <cstring>
#include <functional>
#include <stdexcept>
#include <string>
#include <vector>

#include "../nodo/computo.hpp"
#include "../nodo/enchufe.hpp"
#include "../nodo/sha256.hpp"
#include "../nodo/trabajador.hpp"
#include "../nodo/trama.hpp"

using namespace aiw;

namespace {

int fallas = 0, aprobadas = 0;

void exigir(bool c, const std::string& m) {
  if (!c) throw std::runtime_error(m);
}

void correr(const char* nombre, const std::function<void()>& f) {
  try {
    f();
    std::printf("PASS     %s\n", nombre);
    aprobadas++;
  } catch (const std::exception& e) {
    std::printf("FAIL     %s: %s\n", nombre, e.what());
    fallas++;
  }
}

std::string aHex(const std::vector<uint8_t>& v) {
  std::string r;
  char b[3];
  for (uint8_t x : v) {
    std::snprintf(b, sizeof b, "%02x", x);
    r += b;
  }
  return r;
}

Sha shaDe(const std::string& s) { return sha256(reinterpret_cast<const uint8_t*>(s.data()), s.size()); }

float f32(const std::vector<uint8_t>& v, std::size_t i) {
  uint32_t u = 0;
  for (std::size_t k = 0; k < 4; k++) u = (u << 8) | v[4 * i + k];
  float f;
  std::memcpy(&f, &u, 4);
  return f;
}

void pruebaSha() {
  exigir(hex(shaDe("")) == "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "vacío");
  exigir(hex(shaDe("abc")) == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "abc");
  exigir(hex(shaDe("emb2")) == "ea7edf4550c7a22d9e2b0835aa7d51b36b328c043aee649fcd01b6720d0e0ca5", "emb2");
  exigir(hex(shaDe(std::string(1000000, 'a'))) == "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
         "un millón de a");
  exigir(hex(shaDe("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq")) ==
             "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
         "56 bytes (dos bloques de relleno)");
}

// Ejemplos de interfaces.md §4 (copiados).
void pruebaEjemplos() {
  const std::string emb2 = "ea7edf4550c7a22d9e2b0835aa7d51b36b328c043aee649fcd01b6720d0e0ca5";
  Sha s = shaDe("emb2");
  exigir(aHex(codificar(W_REGISTER, Escritor().str("pc2-w1").str("cpp").str("linux").u16(8).u16(8).u16(2).u16(0).datos())) ==
             "0000001da000067063322d77310003637070" "00056c696e75780008000800020000",
         "W_REGISTER");
  exigir(aHex(codificar(W_WELCOME, Escritor().str("A").u8(1).u16(0).datos())) == "00000007a1000141010000", "W_WELCOME");
  exigir(aHex(codificar(W_LOAD, Escritor().sha(s).datos())) == "00000025a500000020" + emb2, "W_LOAD");
  exigir(aHex(codificar(W_LOADED, Escritor().sha(s).u8(1).datos())) == "00000026a600000020" + emb2 + "01", "W_LOADED");
  std::vector<uint8_t> muestra(4096, 0);
  auto t = codificar(W_TASK_GRAD, Escritor().u64(9).u64(14).u32(3).u16(1).u32(5).bytes(muestra.data(), 4096).datos());
  exigir(aHex(t).substr(0, 70) == "0000101faa0000000000000009000000000000000e0000000300010000000500001000", "W_TASK_GRAD");
  exigir(t.size() == 4 + 0x101f, "W_TASK_GRAD: largo");
  auto grad = Escritor().f32(0.5f).f32(-0.25f).datos();
  exigir(aHex(codificar(W_RESULT_GRAD, Escritor().u64(9).u32(120).u16(1).f32(2.0f).u32(0).u32(0).u32(1)
                                           .bytes(grad.data(), grad.size()).datos())) ==
             "0000002bab000000000000000900000078000140000000000000000000000000000001000000083f000000be800000",
         "W_RESULT_GRAD");
  exigir(aHex(codificar(W_HEARTBEAT, Escritor().u16(1).f32(0.5f).datos())) == "00000007ad00013f000000", "W_HEARTBEAT");
  exigir(aHex(codificar(W_CANCEL, Escritor().u64(14).datos())) == "00000009ae000000000000000e", "W_CANCEL");
}

void pruebaLector() {
  auto carga = Escritor().str("ñandú").u64(1ULL << 40).vec({1.5f, -2.0f}).datos();
  Lector l(carga);
  exigir(l.str() == "ñandú" && l.u64() == (1ULL << 40), "str y u64");
  auto v = l.vec();
  exigir(v.size() == 2 && v[0] == 1.5f && v[1] == -2.0f, "vec");
  l.fin();
  auto lanza = [](const std::function<void()>& f) {
    try {
      f();
    } catch (const MalFormada&) {
      return true;
    }
    return false;
  };
  exigir(lanza([&] { Lector(carga).fin(); }), "bytes sobrantes");
  std::vector<uint8_t> corta = {0, 0, 0, 9, 1};
  exigir(lanza([&] { Lector(corta).bytes(); }), "bytes truncado");
  std::vector<uint8_t> enorme = {0xff, 0xff, 0xff, 0xff};
  exigir(lanza([&] { Lector(enorme).vec(); }), "vec con un largo absurdo no reserva memoria");
}

// Red de 64×64 pequeña: conv → pool → aplanar → densa de embedding (sin ReLU) → clasificador.
std::vector<uint8_t> redChica(int dimension = 128, int clases = 6) {
  Ops ops(1);
  Modelo m(5);
  m.agregar(std::unique_ptr<Capa>(new Conv(1, 64, 64, 4, 5, 2, 2, Activacion::RELU, ops)));
  m.agregar(std::unique_ptr<Capa>(new MaxPool(4, 32, 32, 4, 4)));
  m.agregar(std::unique_ptr<Capa>(new Aplanar()));
  m.agregar(std::unique_ptr<Capa>(new Lineal(4 * 8 * 8, dimension, Activacion::LINEAL, ops)));
  m.agregar(std::unique_ptr<Capa>(new Lineal(dimension, clases, Activacion::LINEAL, ops)));
  CabeceraCubw2 c;
  c.capaSalida = 3;
  return escribirCubw2(m, c);
}

std::vector<uint8_t> recorte(int semilla) {
  std::vector<uint8_t> r(kBytesRecorte);
  uint32_t x = static_cast<uint32_t>(semilla) * 2654435761u + 1;
  for (auto& b : r) {
    x = x * 1664525u + 1013904223u;
    b = static_cast<uint8_t>(x >> 24);
  }
  return r;
}

void pruebaEmbeddings() {
  auto cubw = redChica();
  ModeloCargado m(cubw.data(), cubw.size());
  std::vector<std::vector<uint8_t>> rs;
  std::vector<const uint8_t*> ps;
  for (int i = 0; i < 7; i++) rs.push_back(recorte(i));
  for (auto& r : rs) ps.push_back(r.data());
  auto uno = embeddings(m, ps, 1), varios = embeddings(m, ps, 4);
  exigir(uno.size() == 7 && uno[0].size() == 128, "7 vectores de 128");
  exigir(uno == varios, "el resultado no depende de los hilos");
  exigir(embeddings(m, {ps[3]}, 8)[0] == uno[3], "un recorte con hilos dentro de la imagen");
  for (auto& v : uno) {
    double s = 0;
    for (float x : v) s += static_cast<double>(x) * x;
    exigir(std::fabs(std::sqrt(s) - 1) < 1e-5, "longitud 1");
  }
  // Contra la red completa: la capa de embedding no pasa por el clasificador.
  Ops ops(1);
  Modelo r = m.modelo().replica(ops);
  Matriz x(1, 64 * 64);
  for (std::size_t i = 0; i < x.size(); i++) x.d[i] = static_cast<real>(rs[2][i] / 255.0);
  Matriz y = x;
  for (int k = 0; k <= 3; k++) y = r.capas()[static_cast<std::size_t>(k)]->adelante(y);
  double norma = 0;
  for (real v : y.d) norma += static_cast<double>(v) * v;
  for (std::size_t i = 0; i < 128; i++) exigir(std::fabs(y.d[i] / std::sqrt(norma) - uno[2][i]) < 1e-6, "valor");
}

void pruebaGradiente() {
  auto cubw = redChica();
  ModeloCargado m(cubw.data(), cubw.size());
  std::vector<std::vector<uint8_t>> rs;
  std::vector<Muestra> ms;
  for (int i = 0; i < 9; i++) rs.push_back(recorte(i));
  for (std::size_t i = 0; i < 9; i++) ms.push_back({static_cast<uint32_t>(i % 6), rs[i].data()});
  Gradiente a = gradiente(m, ms, 1), b = gradiente(m, ms, 4);
  exigir(a.datos.size() == m.numParametros() * 4, "un f32 por parámetro");
  exigir(a.aciertos == b.aciertos && std::fabs(a.sumaPerdida - b.sumaPerdida) < 1e-9, "pérdida y aciertos");
  // Es la SUMA: partir el sublote en dos y sumar da lo mismo.
  Gradiente p = gradiente(m, {ms.begin(), ms.begin() + 4}, 2), q = gradiente(m, {ms.begin() + 4, ms.end()}, 2);
  double mayor = 0;
  for (std::size_t i = 0; i < m.numParametros(); i++) {
    float x = f32(a.datos, i);
    mayor = std::max(mayor, static_cast<double>(std::fabs(x)));
    exigir(std::fabs(x - f32(b.datos, i)) < 1e-4, "1 y 4 hilos");
    exigir(std::fabs(x - (f32(p.datos, i) + f32(q.datos, i))) < 1e-4, "suma de sublotes");
  }
  exigir(mayor > 1e-3, "el gradiente no es cero");
  bool rechazada = false;
  try {
    gradiente(m, {{6, rs[0].data()}}, 1);
  } catch (const std::invalid_argument&) {
    rechazada = true;
  }
  exigir(rechazada, "etiqueta fuera de rango");
}

// Extremo del controller: lee hasta la trama del tipo pedido (los latidos se saltan).
struct Controller {
  Escucha escucha{"127.0.0.1", 0};
  std::unique_ptr<Enchufe> e;
  void aceptar() {
    e = escucha.aceptar();
    e->plazos(8000, 8000);
  }
  void enviar(uint8_t tipo, const std::vector<uint8_t>& c) {
    auto t = codificar(tipo, c);
    e->escribirTodo(t.data(), t.size());
  }
  Trama leer(uint8_t tipo) {
    while (true) {
      Trama t = e->leerTrama();
      if (t.tipo == tipo) return t;
      if (t.tipo != W_HEARTBEAT) throw std::runtime_error("llegó el tipo " + std::to_string(t.tipo) + " y se esperaba " + std::to_string(tipo));
    }
  }
};

void cargar(Controller& c, const std::vector<uint8_t>& cubw, const Sha& sha, std::size_t trozo) {
  c.enviar(W_LOAD, Escritor().sha(sha).datos());
  Trama p = c.leer(W_MODEL_REQ);
  Lector l(p.carga);
  uint64_t req = l.u64();
  exigir(l.sha() == sha, "pide el modelo indicado");
  uint32_t total = static_cast<uint32_t>((cubw.size() + trozo - 1) / trozo);
  for (uint32_t i = 0; i < total; i++) {
    std::size_t ini = i * trozo, n = std::min(trozo, cubw.size() - ini);
    c.enviar(W_MODEL_PART, Escritor().u64(req).sha(sha).u32(i).u32(total).bytes(cubw.data() + ini, n).datos());
    if (i == 0 && total > 1) {  // se pueden intercalar otras tramas
      c.enviar(T_PING, Escritor().u64(7).datos());
      c.leer(T_PONG);
    }
  }
}

uint16_t codigoError(const Trama& t, uint64_t& reqId) {
  Lector l(t.carga);
  uint16_t c = l.u16();
  reqId = l.u64();
  return c;
}

void pruebaTrabajador() {
  Controller a, b;
  OpcionesTrabajador o;
  o.controladores = {{"127.0.0.1", a.escucha.puerto()}, {"127.0.0.1", b.escucha.puerto()}};
  o.id = "prueba-w1";
  o.hilos = 2;
  o.registro = false;
  Trabajador t(o);
  t.iniciar();
  a.aceptar();
  b.aceptar();
  for (Controller* c : {&a, &b}) {
    Trama r = c->leer(W_REGISTER);
    Lector l(r.carga);
    exigir(l.str() == "prueba-w1" && l.str() == "cpp", "id y lenguaje");
    l.str();
    l.u16();
    exigir(l.u16() == 2 && l.u16() == 2 && l.u16() == 0, "hilos, crédito, sin modelos");
    l.fin();
    c->enviar(W_WELCOME, Escritor().str(c == &a ? "A" : "B").u8(1).u16(0).datos());
  }

  auto cubw = redChica();
  Sha sha = sha256(cubw.data(), cubw.size());
  auto r0 = recorte(1), r1 = recorte(2);
  auto pedir = [&](Controller& c, uint64_t id) {
    c.enviar(W_TASK_EMBED, Escritor().u64(id).sha(sha).u16(2).bytes(r0.data(), r0.size()).bytes(r1.data(), r1.size()).datos());
  };
  uint64_t id = 0;
  pedir(a, 1);
  exigir(codigoError(a.leer(T_ERROR), id) == 10 && id == 1, "EMBED sin el modelo cargado: ERROR 10 con el taskId");

  cargar(a, cubw, sha, 50000);
  Trama cargado = a.leer(W_LOADED);
  exigir(cargado.carga.back() == 1, "W_LOADED ok");
  b.enviar(W_LOAD, Escritor().sha(sha).datos());
  exigir(b.leer(W_LOADED).carga.back() == 1, "el segundo controller lo encuentra cargado sin volver a pedirlo");

  ModeloCargado directo(cubw.data(), cubw.size());
  auto esperado = embeddings(directo, {r0.data(), r1.data()}, 1);
  pedir(a, 2);
  Trama re = a.leer(W_RESULT_EMBED);
  Lector l(re.carga);
  exigir(l.u64() == 2, "taskId");
  l.u32();
  exigir(l.u16() == 2 && l.vec() == esperado[0] && l.vec() == esperado[1], "embeddings");
  l.fin();

  // Un archivo que no corresponde a su SHA-256 se rechaza.
  auto malo = cubw;
  malo[malo.size() - 1] ^= 1;
  Sha otro = shaDe("otro");
  cargar(a, malo, otro, 900000);
  exigir(a.leer(W_LOADED).carga.back() == 0, "W_LOADED con ok = 0");

  // Descarga: A lo suelta pero B lo sigue usando.
  a.enviar(W_UNLOAD, Escritor().sha(sha).datos());
  pedir(b, 3);
  b.leer(W_RESULT_EMBED);
  b.enviar(W_UNLOAD, Escritor().sha(sha).datos());
  pedir(b, 4);
  exigir(codigoError(b.leer(T_ERROR), id) == 10 && id == 4, "tras soltarlo los dos, ya no está");

  // Entrenamiento: pesos en dos partes, tarea y gradiente igual al calculado aquí.
  auto tarea = [&](uint64_t task, uint32_t paso, uint32_t etiqueta) {
    a.enviar(W_TASK_GRAD, Escritor().u64(task).u64(14).u32(paso).u16(1).u32(etiqueta).bytes(r0.data(), r0.size()).datos());
  };
  tarea(10, 1, 3);
  exigir(codigoError(a.leer(T_ERROR), id) == 10 && id == 10, "tarea sin pesos");
  a.enviar(W_ROLE, Escritor().u8(2).u16(1).datos());
  std::size_t mitad = cubw.size() / 2;
  a.enviar(W_WEIGHTS, Escritor().u64(14).u32(1).u32(0).u32(2).bytes(cubw.data(), mitad).datos());
  a.enviar(W_WEIGHTS, Escritor().u64(14).u32(1).u32(1).u32(2).bytes(cubw.data() + mitad, cubw.size() - mitad).datos());
  tarea(11, 1, 3);
  Gradiente g = gradiente(directo, {{3, r0.data()}}, 1);
  Trama rg = a.leer(W_RESULT_GRAD);
  Lector lg(rg.carga);
  exigir(lg.u64() == 11, "taskId del gradiente");
  lg.u32();
  exigir(lg.u16() == 1 && lg.f32() == static_cast<float>(g.sumaPerdida) && lg.u32() == g.aciertos, "pérdida y aciertos");
  exigir(lg.u32() == 0 && lg.u32() == 1, "una parte");
  auto datos = lg.bytes();
  exigir(std::vector<uint8_t>(datos.first, datos.first + datos.second) == g.datos, "gradientes");
  tarea(12, 2, 3);
  exigir(codigoError(a.leer(T_ERROR), id) == 10 && id == 12, "paso sin pesos");
  tarea(13, 1, 99);
  exigir(codigoError(a.leer(T_ERROR), id) == 99 && id == 13, "etiqueta fuera de rango");
  a.enviar(W_CANCEL, Escritor().u64(14).datos());
  tarea(14, 1, 3);
  exigir(codigoError(a.leer(T_ERROR), id) == 10 && id == 14, "tras W_CANCEL no quedan pesos");

  // Corte: reconecta y se registra otra vez.
  a.e->cerrar();
  a.aceptar();
  a.leer(W_REGISTER);
  t.parar();
}

}  // namespace

int main() {
  correr("SHA-256", pruebaSha);
  correr("ejemplos de interfaces.md §4", pruebaEjemplos);
  correr("lector de cargas", pruebaLector);
  correr("embeddings: normalizados e iguales con 1 y 4 hilos", pruebaEmbeddings);
  correr("gradiente: suma por sublotes e hilos", pruebaGradiente);
  correr("trabajador contra dos controllers", pruebaTrabajador);
  std::printf("\n%d aprobadas, %d fallidas\n", aprobadas, fallas);
  return fallas == 0 ? 0 : 1;
}
