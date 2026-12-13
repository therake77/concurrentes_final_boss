#include "modelo.hpp"

#include <algorithm>
#include <cmath>
#include <stdexcept>

namespace aiw {

void Modelo::agregar(std::unique_ptr<Capa> capa) {
  capa->iniciar(subSemilla(static_cast<int>(capas_.size())));
  capas_.push_back(std::move(capa));
}

void Modelo::agregarSinIniciar(std::unique_ptr<Capa> capa) { capas_.push_back(std::move(capa)); }

int32_t Modelo::subSemilla(int indice) const {
  // Aritmética de int de Java (con desborde) y >>> sin signo.
  uint32_t h = static_cast<uint32_t>(semilla_) + static_cast<uint32_t>(indice) * 0x9E3779B9u;
  h = (h ^ (h >> 16)) * 0x85EBCA6Bu;
  h = (h ^ (h >> 13)) * 0xC2B2AE35u;
  return static_cast<int32_t>(h ^ (h >> 16));
}

Matriz Modelo::adelante(const Matriz& entrada) {
  Matriz x = entrada;
  for (auto& c : capas_) x = c->adelante(x);
  return x;
}

Matriz Modelo::adelanteHasta(const Matriz& entrada, int ultima) {
  if (ultima < 0 || static_cast<std::size_t>(ultima) >= capas_.size()) {
    throw std::invalid_argument("adelanteHasta: capa fuera de rango");
  }
  Matriz x = entrada;
  for (int i = 0; i <= ultima; i++) x = capas_[static_cast<std::size_t>(i)]->adelante(x);
  return x;
}

Matriz Modelo::atras(const Matriz& gradSalida) {
  Matriz g = gradSalida;
  for (auto it = capas_.rbegin(); it != capas_.rend(); ++it) g = (*it)->atras(g);
  return g;
}

void Modelo::ceroGrad() {
  for (auto& c : capas_) c->ceroGrad();
}

void Modelo::acumularGrad() {
  for (auto& c : capas_) c->acumularGrad();
}

Modelo Modelo::replica(const Ops& ops) const {
  Modelo m(semilla_);
  for (const auto& c : capas_) m.capas_.push_back(c->replica(ops));
  return m;
}

namespace perdida {

std::vector<double> softmax(const Matriz& logits) {
  if (logits.size() == 0) throw std::invalid_argument("softmax: logits vacíos");
  double max = logits.d[0];
  for (std::size_t i = 1; i < logits.size(); i++) max = std::max(max, static_cast<double>(logits.d[i]));
  std::vector<double> p(logits.size());
  double suma = 0.0;
  for (std::size_t i = 0; i < p.size(); i++) {
    p[i] = std::exp(static_cast<double>(logits.d[i]) - max);
    suma += p[i];
  }
  for (auto& v : p) v /= suma;
  return p;
}

static void exigirObjetivo(const Matriz& logits, int objetivo) {
  if (objetivo < 0 || static_cast<std::size_t>(objetivo) >= logits.size()) {
    throw std::invalid_argument("pérdida: clase objetivo fuera de rango");
  }
}

double entropiaCruzada(const Matriz& logits, int objetivo) {
  exigirObjetivo(logits, objetivo);
  auto p = softmax(logits);
  return -std::log(std::max(p[static_cast<std::size_t>(objetivo)], 1e-12));
}

Matriz grad(const Matriz& logits, int objetivo) {
  exigirObjetivo(logits, objetivo);
  auto p = softmax(logits);
  p[static_cast<std::size_t>(objetivo)] -= 1.0;
  Matriz g(logits.filas, logits.cols);
  for (std::size_t i = 0; i < p.size(); i++) g.d[i] = static_cast<real>(p[i]);
  return g;
}

int argmax(const Matriz& logits) {
  int mejor = 0;
  for (std::size_t i = 1; i < logits.size(); i++) {
    if (logits.d[i] > logits.d[static_cast<std::size_t>(mejor)]) mejor = static_cast<int>(i);
  }
  return mejor;
}

}  // namespace perdida

void Sgd::paso(Matriz& param, const Matriz& grad, double lr) {
  if (param.size() != grad.size()) throw std::invalid_argument("Sgd: parámetro y gradiente de distinto tamaño");
  auto& v = velocidad_[&param];
  if (v.empty()) v.assign(param.size(), 0.0);
  for (std::size_t i = 0; i < param.size(); i++) {
    double g = static_cast<double>(grad.d[i]) + decaimiento_ * param.d[i];
    v[i] = momento_ * v[i] - lr * g;
    param.d[i] = static_cast<real>(param.d[i] + v[i]);
  }
}

void escalar(Matriz& m, double s) {
  for (auto& v : m.d) v = static_cast<real>(v * s);
}

}  // namespace aiw
