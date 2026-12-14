// Modo "tensor" del benchmark de inferencia (D-8, D-20): reparte los filtros de cada convolución entre nodos y espera a
// todos antes de pasar a la capa siguiente, como en open-ai-cubes. Es solo una comparación: el sistema usa paralelismo
// de datos. Su protocolo es privado (los dos extremos son este programa), por eso no aparece en interfaces.md.
//
//   tensor nodo  --puerto 7650 [--hilos n]                          en cada PC
//   tensor medir --nodo host:puerto [--nodo ...] --modelo emb.cubw [--segundos 20] [--red lan] [--salida inferencia.csv]
//
// Mensajes (tramas de nodo/trama.hpp): MODELO (bytes cubw, por partes: u32 parte, u32 total), LISTO (vacía),
// CAPA (u16 capa, u32 ini, u32 fin, activaciones de entrada f32) y SALIDA (las activaciones de esos filtros).
//
// Hilos: el nodo atiende una conexión por vez y calcula con los hilos de Ops; medir usa uno solo (envía la capa a todos
// los nodos y luego lee sus respuestas, que es la barrera). Sin candados.

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <fstream>
#include <iterator>
#include <string>
#include <thread>
#include <vector>

#include "../nodo/computo.hpp"
#include "../nodo/enchufe.hpp"
#include "../nodo/trama.hpp"

using namespace aiw;

namespace {

enum : uint8_t { MODELO = 0x10, LISTO = 0x11, CAPA = 0x12, SALIDA = 0x13 };

void enviar(Enchufe& e, uint8_t tipo, const Escritor& w) {
  auto t = codificar(tipo, w.datos());
  e.escribirTodo(t.data(), t.size());
}

void floats(Escritor& w, const real* p, std::size_t n) {
  for (std::size_t i = 0; i < n; i++) w.f32(static_cast<float>(p[i]));
}

// Los filtros [ini, fin) de una convolución.
Matriz convParcial(const Conv& c, const Matriz& x, int ini, int fin, const Ops& ops) {
  Conv& k = const_cast<Conv&>(c);  // pesos() no es const; aquí solo se leen
  const Matriz &w = *k.pesos(), &b = *k.sesgos();
  Matriz wp(std::vector<real>(w.d.begin() + static_cast<long>(ini) * w.cols, w.d.begin() + static_cast<long>(fin) * w.cols), fin - ini, w.cols);
  Matriz bp(std::vector<real>(b.d.begin() + ini, b.d.begin() + fin), 1, fin - ini);
  Matriz y = ops.matMul(wp, ops.im2col(x, c.canales(), c.alto(), c.ancho(), c.k(), c.paso(), c.relleno()));
  ops.sumarSesgoCanales(y, bp);
  ops.aplicarActivacion(y, c.activacion());
  return y;
}

void nodo(uint16_t puerto, int hilos) {
  Escucha escucha("0.0.0.0", puerto);
  Ops ops(hilos);
  std::printf("tensor: nodo en el puerto %d con %d hilos\n", escucha.puerto(), hilos);
  std::fflush(stdout);
  while (true) {
    auto e = escucha.aceptar();
    std::vector<uint8_t> archivo;
    std::unique_ptr<ModeloCargado> m;
    try {
      while (true) {
        Trama t = e->leerTrama();
        Lector l(t.carga);
        if (t.tipo == MODELO) {
          uint32_t parte = l.u32(), total = l.u32();
          auto b = l.bytes();
          if (parte == 0) archivo.clear();
          archivo.insert(archivo.end(), b.first, b.first + b.second);
          if (parte + 1 == total) {
            m.reset(new ModeloCargado(archivo.data(), archivo.size()));
            enviar(*e, LISTO, Escritor());
          }
        } else if (t.tipo == CAPA && m) {
          std::size_t capa = l.u16();
          int ini = static_cast<int>(l.u32()), fin = static_cast<int>(l.u32());
          const Conv* c = capa < m->modelo().capas().size() ? dynamic_cast<const Conv*>(m->modelo().capas()[capa].get()) : nullptr;
          if (!c || ini < 0 || fin <= ini || fin > c->salidas()) throw MalFormada("capa o filtros fuera de rango");
          Matriz x(c->canales(), c->alto() * c->ancho());
          for (auto& v : x.d) v = l.f32();
          l.fin();
          Matriz y = convParcial(*c, x, ini, fin, ops);
          Escritor w;
          floats(w, y.d.data(), y.size());
          enviar(*e, SALIDA, w);
        }
      }
    } catch (const std::exception& ex) {
      std::printf("tensor: %s\n", ex.what());
      std::fflush(stdout);
    }
  }
}

std::vector<float> inferir(const ModeloCargado& m, const uint8_t* px, std::vector<std::unique_ptr<Enchufe>>& nodos, const Ops& ops) {
  const CabeceraCubw2& c = m.cabecera();
  Modelo r = m.modelo().replica(ops);
  Matriz x(c.canales, c.alto * c.ancho);
  for (std::size_t i = 0; i < x.size(); i++) x.d[i] = static_cast<real>(px[i] / 255.0);
  for (int k = 0; k <= c.capaSalida; k++) {
    Capa* capa = r.capas()[static_cast<std::size_t>(k)].get();
    const Conv* conv = dynamic_cast<const Conv*>(capa);
    if (!conv) {
      x = capa->adelante(x);
      continue;
    }
    const int n = static_cast<int>(nodos.size()), s = conv->salidas();
    for (int i = 0; i < n; i++) {
      int ini = i * s / n, fin = (i + 1) * s / n;
      if (fin == ini) continue;
      Escritor w;
      w.u16(static_cast<uint16_t>(k)).u32(static_cast<uint32_t>(ini)).u32(static_cast<uint32_t>(fin));
      floats(w, x.d.data(), x.size());
      enviar(*nodos[static_cast<std::size_t>(i)], CAPA, w);
    }
    const int lado = (conv->alto() + 2 * conv->relleno() - conv->k()) / conv->paso() + 1;
    const int ancho = (conv->ancho() + 2 * conv->relleno() - conv->k()) / conv->paso() + 1;
    Matriz y(s, lado * ancho);
    for (int i = 0; i < n; i++) {  // la barrera: no se sigue hasta tener todas las partes
      int ini = i * s / n, fin = (i + 1) * s / n;
      if (fin == ini) continue;
      Trama t = nodos[static_cast<std::size_t>(i)]->leerTrama();
      if (t.tipo != SALIDA) throw MalFormada("respuesta inesperada");
      Lector l(t.carga);
      for (std::size_t j = static_cast<std::size_t>(ini) * y.cols; j < static_cast<std::size_t>(fin) * y.cols; j++) y.d[j] = l.f32();
      l.fin();
    }
    x = std::move(y);
  }
  double suma = 0;
  for (real v : x.d) suma += static_cast<double>(v) * v;
  double norma = c.salidaNormalizada == 1 ? std::sqrt(suma) : 1.0;
  std::vector<float> v;
  for (real a : x.d) v.push_back(static_cast<float>(a / norma));
  return v;
}

int medir(const std::vector<std::string>& dirs, const std::string& archivo, double segundos, const std::string& red, const std::string& salida) {
  std::ifstream f(archivo, std::ios::binary);
  if (!f) throw std::invalid_argument("no se puede leer " + archivo);
  std::vector<uint8_t> cubw((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
  ModeloCargado m(cubw.data(), cubw.size());
  if (m.bytesEntrada() != kBytesRecorte) throw std::invalid_argument("el modelo no es de 64x64");
  std::vector<std::unique_ptr<Enchufe>> nodos;
  for (const auto& d : dirs) {
    std::size_t p = d.rfind(':');
    if (p == std::string::npos) throw std::invalid_argument("--nodo debe ser host:puerto: " + d);
    nodos.push_back(Enchufe::conectar(d.substr(0, p), static_cast<uint16_t>(std::atoi(d.c_str() + p + 1)), 3000));
    nodos.back()->plazos(20000, 20000);
    uint32_t total = static_cast<uint32_t>((cubw.size() + kMaxParte - 1) / kMaxParte);
    for (uint32_t i = 0; i < total; i++) {
      std::size_t ini = i * kMaxParte, n = std::min(kMaxParte, cubw.size() - ini);
      enviar(*nodos.back(), MODELO, Escritor().u32(i).u32(total).bytes(cubw.data() + ini, n));
    }
    if (nodos.back()->leerTrama().tipo != LISTO) throw MalFormada("el nodo no cargó el modelo");
  }
  std::vector<uint8_t> px(kBytesRecorte);
  for (std::size_t i = 0; i < px.size(); i++) px[i] = static_cast<uint8_t>((i * 2654435761u) >> 24);
  Ops ops(1);
  auto local = embeddings(m, {px.data()}, 1)[0], repartido = inferir(m, px.data(), nodos, ops);
  for (std::size_t i = 0; i < local.size(); i++) {
    if (std::fabs(local[i] - repartido[i]) > 1e-5) throw std::runtime_error("el resultado repartido no coincide con el local");
  }
  for (int i = 0; i < 20; i++) inferir(m, px.data(), nodos, ops);
  std::vector<double> ms;
  using reloj = std::chrono::steady_clock;
  auto t0 = reloj::now();
  auto desde = [](reloj::time_point t) { return std::chrono::duration<double>(reloj::now() - t).count(); };
  while (desde(t0) < segundos) {
    auto t = reloj::now();
    inferir(m, px.data(), nodos, ops);
    ms.push_back(desde(t) * 1000);
  }
  double seg = desde(t0);
  std::sort(ms.begin(), ms.end());
  double p50 = ms[ms.size() / 2], p99 = ms[std::min(ms.size() - 1, ms.size() * 99 / 100)];
  std::printf("tensor       %2zu nodos: %8.1f recortes/s, p50 %6.1f ms, p99 %6.1f ms (igual al cálculo local)\n", nodos.size(),
              static_cast<double>(ms.size()) / seg, p50, p99);
  if (!salida.empty()) {  // mismas columnas que bench/ia
    bool nuevo = !std::ifstream(salida);
    std::ofstream o(salida, std::ios::app);
    if (nuevo) o << "fecha,red,modo,workers,concurrencia,lote,segundos,recortes_por_s,p50_ms,p99_ms,busy,fallidas\n";
    std::time_t ahora = std::time(nullptr);
    char fecha[32];
    std::strftime(fecha, sizeof fecha, "%Y-%m-%dT%H:%M:%S", std::localtime(&ahora));
    char linea[200];
    std::snprintf(linea, sizeof linea, "%s,%s,tensor,%zu,1,1,%.2f,%.2f,%.2f,%.2f,0,0\n", fecha, red.c_str(), nodos.size(), seg,
                  static_cast<double>(ms.size()) / seg, p50, p99);
    o << linea;
    if (!o) throw std::runtime_error("no se pudo escribir " + salida);
  }
  return 0;
}

}  // namespace

int main(int argc, char** argv) {
  std::string orden = argc > 1 ? argv[1] : "", modelo, red = "loopback", salida;
  std::vector<std::string> dirs;
  int puerto = 7650, hilos = static_cast<int>(std::max(1u, std::thread::hardware_concurrency()));
  double segundos = 20;
  bool bien = orden == "nodo" || orden == "medir";
  for (int i = 2; bien && i < argc; i += 2) {
    std::string k = argv[i];
    if (i + 1 >= argc) bien = false;
    else if (k == "--nodo") dirs.push_back(argv[i + 1]);
    else if (k == "--modelo") modelo = argv[i + 1];
    else if (k == "--red") red = argv[i + 1];
    else if (k == "--salida") salida = argv[i + 1];
    else if (k == "--segundos") segundos = std::atof(argv[i + 1]);
    else if (k == "--puerto") puerto = std::atoi(argv[i + 1]);
    else if (k == "--hilos") hilos = std::max(1, std::atoi(argv[i + 1]));
    else bien = false;
  }
  if (!bien || (orden == "medir" && (dirs.empty() || modelo.empty()))) {
    std::fprintf(stderr, "uso: tensor nodo [--puerto 7650] [--hilos n]\n"
                         "     tensor medir --nodo host:puerto [--nodo ...] --modelo x.cubw [--segundos 20] [--red lan] [--salida inferencia.csv]\n");
    return 2;
  }
  try {
    iniciarRed();
    if (orden == "nodo") nodo(static_cast<uint16_t>(puerto), hilos);
    return medir(dirs, modelo, segundos, red, salida);
  } catch (const std::exception& e) {
    std::fprintf(stderr, "tensor: %s\n", e.what());
    return 1;
  }
}
