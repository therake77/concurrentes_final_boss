#include "pesos.hpp"

#include <cstring>
#include <stdexcept>
#include <string>

namespace aiw {

namespace {

// Límites de cordura para no reservar memoria absurda con un archivo corrupto.
constexpr int32_t kMaxDim = 1 << 16;
constexpr int32_t kMaxCapas = 1024;
constexpr long long kMaxElementos = 1LL << 28;

int32_t dim(LectorBE& in, const char* campo) {
  int32_t v = in.i32();
  if (v <= 0 || v > kMaxDim) throw std::invalid_argument(std::string("CUBW: campo fuera de rango: ") + campo);
  return v;
}

void leerFloats(LectorBE& in, Matriz& m) {
  if (static_cast<long long>(m.size()) > kMaxElementos) throw std::invalid_argument("CUBW: capa demasiado grande");
  if (in.restantes() < m.size() * 4) throw std::invalid_argument("CUBW: archivo truncado");
  for (auto& v : m.d) v = static_cast<real>(in.f32());
}

void pushI32(std::vector<uint8_t>& out, int32_t v) {
  uint32_t u = static_cast<uint32_t>(v);
  for (int s = 24; s >= 0; s -= 8) out.push_back(static_cast<uint8_t>(u >> s));
}

void pushF32(std::vector<uint8_t>& out, real v) {
  float f = static_cast<float>(v);
  uint32_t u;
  std::memcpy(&u, &f, 4);
  pushI32(out, static_cast<int32_t>(u));
}

void pushMatriz(std::vector<uint8_t>& out, const Matriz& m) {
  for (real v : m.d) pushF32(out, v);
}

}  // namespace

uint64_t LectorBE::entero(int bytes) {
  if (n_ - i_ < static_cast<std::size_t>(bytes)) throw std::invalid_argument("datos truncados");
  uint64_t v = 0;
  for (int k = 0; k < bytes; k++) v = (v << 8) | p_[i_++];
  return v;
}

int32_t LectorBE::i32() { return static_cast<int32_t>(static_cast<uint32_t>(entero(4))); }

float LectorBE::f32() {
  uint32_t u = static_cast<uint32_t>(entero(4));
  float f;
  std::memcpy(&f, &u, 4);
  return f;
}

double LectorBE::f64() {
  uint64_t u = entero(8);
  double d;
  std::memcpy(&d, &u, 8);
  return d;
}

void LectorBE::bytes(uint8_t* destino, std::size_t n) {
  if (n_ - i_ < n) throw std::invalid_argument("datos truncados");
  std::memcpy(destino, p_ + i_, n);
  i_ += n;
}

namespace {

int32_t leerVersion(LectorBE& in) {
  uint8_t magia[4];
  in.bytes(magia, 4);
  if (std::memcmp(magia, "CUBW", 4) != 0) throw std::invalid_argument("CUBW: magia incorrecta");
  return in.i32();
}

Modelo leerCapas(LectorBE& in, const Ops& ops) {
  int32_t nCapas = in.i32();
  if (nCapas < 0 || nCapas > kMaxCapas) throw std::invalid_argument("CUBW: número de capas fuera de rango");

  Modelo modelo;
  for (int32_t i = 0; i < nCapas; i++) {
    int32_t tipo = in.i32();
    if (tipo == static_cast<int32_t>(TipoCapa::CONV)) {
      Activacion act = activacionDesde(in.i32());
      int32_t canales = dim(in, "canales"), alto = dim(in, "alto"), ancho = dim(in, "ancho");
      int32_t salidas = dim(in, "salidas"), k = dim(in, "k"), paso = dim(in, "paso");
      int32_t relleno = in.i32();
      if (relleno < 0 || relleno > kMaxDim) throw std::invalid_argument("CUBW: relleno fuera de rango");
      if (static_cast<long long>(salidas) * canales * k * k > kMaxElementos) {
        throw std::invalid_argument("CUBW: capa demasiado grande");
      }
      std::unique_ptr<Conv> c(new Conv(canales, alto, ancho, salidas, k, paso, relleno, act, ops));
      leerFloats(in, *c->pesos());
      leerFloats(in, *c->sesgos());
      modelo.agregarSinIniciar(std::move(c));
    } else if (tipo == static_cast<int32_t>(TipoCapa::LINEAL)) {
      Activacion act = activacionDesde(in.i32());
      int32_t entradas = dim(in, "entradas"), salidas = dim(in, "salidas");
      if (static_cast<long long>(entradas) * salidas > kMaxElementos) {
        throw std::invalid_argument("CUBW: capa demasiado grande");
      }
      std::unique_ptr<Lineal> l(new Lineal(entradas, salidas, act, ops));
      leerFloats(in, *l->pesos());
      leerFloats(in, *l->sesgos());
      modelo.agregarSinIniciar(std::move(l));
    } else if (tipo == static_cast<int32_t>(TipoCapa::MAXPOOL)) {
      int32_t canales = dim(in, "canales"), alto = dim(in, "alto"), ancho = dim(in, "ancho");
      int32_t k = dim(in, "k"), paso = dim(in, "paso");
      modelo.agregarSinIniciar(std::unique_ptr<Capa>(new MaxPool(canales, alto, ancho, k, paso)));
    } else if (tipo == static_cast<int32_t>(TipoCapa::APLANAR)) {
      modelo.agregarSinIniciar(std::unique_ptr<Capa>(new Aplanar()));
    } else {
      throw std::invalid_argument("CUBW: tipo de capa desconocido " + std::to_string(tipo));
    }
  }
  if (in.restantes() != 0) throw std::invalid_argument("CUBW: bytes sobrantes al final");
  return modelo;
}

}  // namespace

Modelo LectorCubw1::leer(const uint8_t* datos, std::size_t n, const Ops& ops) const {
  LectorBE in(datos, n);
  int32_t version = leerVersion(in);
  if (version != 1) throw std::invalid_argument("CUBW: versión incompatible " + std::to_string(version));
  return leerCapas(in, ops);
}

Modelo LectorCubw2::leer(const uint8_t* datos, std::size_t n, const Ops& ops) const {
  CabeceraCubw2 c;
  return leer(datos, n, ops, c);
}

Modelo LectorCubw2::leer(const uint8_t* datos, std::size_t n, const Ops& ops, CabeceraCubw2& c) const {
  LectorBE in(datos, n);
  int32_t version = leerVersion(in);
  if (version != 2) throw std::invalid_argument("CUBW: se esperaba la versión 2 y es " + std::to_string(version));
  c.tipoModelo = in.i32();
  if (c.tipoModelo != 1 && c.tipoModelo != 2) throw std::invalid_argument("CUBW: tipo de modelo desconocido");
  c.canales = dim(in, "canales");
  c.alto = dim(in, "alto");
  c.ancho = dim(in, "ancho");
  c.normalizacion = in.i32();
  c.salidaNormalizada = in.i32();
  c.capaSalida = in.i32();
  if (c.normalizacion != 0 || (c.salidaNormalizada != 0 && c.salidaNormalizada != 1)) {
    throw std::invalid_argument("CUBW: cabecera inválida");
  }
  if (c.tipoModelo == 1) {
    c.caraMinPx = in.f32();
    c.factorEscala = in.f32();
    c.nmsIoU = in.f32();
  }
  Modelo m = leerCapas(in, ops);
  if (c.capaSalida < 0 || static_cast<std::size_t>(c.capaSalida) >= m.capas().size()) {
    throw std::invalid_argument("CUBW: capaSalida fuera de rango");
  }
  return m;
}

namespace {

void escribirCapas(std::vector<uint8_t>& out, const Modelo& modelo) {
  pushI32(out, static_cast<int32_t>(modelo.capas().size()));
  for (const auto& capa : modelo.capas()) {
    Capa* c = capa.get();
    pushI32(out, static_cast<int32_t>(c->tipo()));
    if (auto* conv = dynamic_cast<Conv*>(c)) {
      pushI32(out, static_cast<int32_t>(conv->activacion()));
      pushI32(out, conv->canales());
      pushI32(out, conv->alto());
      pushI32(out, conv->ancho());
      pushI32(out, conv->salidas());
      pushI32(out, conv->k());
      pushI32(out, conv->paso());
      pushI32(out, conv->relleno());
      pushMatriz(out, *conv->pesos());
      pushMatriz(out, *conv->sesgos());
    } else if (auto* lin = dynamic_cast<Lineal*>(c)) {
      pushI32(out, static_cast<int32_t>(lin->activacion()));
      pushI32(out, lin->entradas());
      pushI32(out, lin->salidas());
      pushMatriz(out, *lin->pesos());
      pushMatriz(out, *lin->sesgos());
    } else if (auto* mp = dynamic_cast<MaxPool*>(c)) {
      pushI32(out, mp->canales());
      pushI32(out, mp->alto());
      pushI32(out, mp->ancho());
      pushI32(out, mp->k());
      pushI32(out, mp->paso());
    }
  }
}

}  // namespace

std::vector<uint8_t> escribirCubw1(const Modelo& modelo) {
  std::vector<uint8_t> out = {'C', 'U', 'B', 'W'};
  pushI32(out, 1);
  escribirCapas(out, modelo);
  return out;
}

std::vector<uint8_t> escribirCubw2(const Modelo& modelo, const CabeceraCubw2& c) {
  std::vector<uint8_t> out = {'C', 'U', 'B', 'W'};
  pushI32(out, 2);
  pushI32(out, c.tipoModelo);
  pushI32(out, c.canales);
  pushI32(out, c.alto);
  pushI32(out, c.ancho);
  pushI32(out, c.normalizacion);
  pushI32(out, c.salidaNormalizada);
  pushI32(out, c.capaSalida);
  if (c.tipoModelo == 1) {
    pushF32(out, c.caraMinPx);
    pushF32(out, c.factorEscala);
    pushF32(out, c.nmsIoU);
  }
  escribirCapas(out, modelo);
  return out;
}

}  // namespace aiw
