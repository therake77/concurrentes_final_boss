#include "computo.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <stdexcept>

#include "../red/hilos.hpp"

namespace aiw {

namespace {

// Normalización 0: x = píxel / 255 (interfaces.md §7.1).
Matriz entradaDe(const uint8_t* pixeles, const CabeceraCubw2& c) {
  Matriz x(c.canales, c.alto * c.ancho);
  for (std::size_t i = 0; i < x.size(); i++) x.d[i] = static_cast<real>(pixeles[i] / 255.0);
  return x;
}

// Hilos para repartir muestras y, con los que sobran, hilos dentro de cada imagen.
void repartir(std::size_t n, int hilos, int& fuera, int& dentro) {
  hilos = std::max(1, hilos);
  fuera = static_cast<int>(std::min<std::size_t>(n, static_cast<std::size_t>(hilos)));
  dentro = fuera > 0 ? std::max(1, hilos / fuera) : 1;
}

}  // namespace

ModeloCargado::ModeloCargado(const uint8_t* datos, std::size_t n, bool comprobar) {
  modelo_.reset(new Modelo(LectorCubw2().leer(datos, n, ops_, cab_)));
  if (comprobar) {
    // Una pasada con una entrada en cero: las capas lanzan si sus formas no encajan.
    Modelo r = modelo_->replica(ops_);
    r.adelante(Matriz(cab_.canales, cab_.alto * cab_.ancho));
  }
}

std::size_t ModeloCargado::bytesEntrada() const {
  return static_cast<std::size_t>(cab_.canales) * static_cast<std::size_t>(cab_.alto) * static_cast<std::size_t>(cab_.ancho);
}

std::size_t ModeloCargado::numParametros() const {
  std::size_t n = 0;
  for (const auto& c : modelo_->capas()) {
    if (c->tieneParametros()) n += c->pesos()->size() + c->sesgos()->size();
  }
  return n;
}

std::vector<std::vector<float>> embeddings(const ModeloCargado& m, const std::vector<const uint8_t*>& recortes, int hilos) {
  std::vector<std::vector<float>> sal(recortes.size());
  const CabeceraCubw2& c = m.cabecera();
  int fuera, dentro;
  repartir(recortes.size(), hilos, fuera, dentro);
  Ops ops(dentro);
  paraleloRango(static_cast<int>(recortes.size()), fuera, [&](int ini, int fin) {
    Modelo r = m.modelo().replica(ops);
    for (int i = ini; i < fin; i++) {
      Matriz y = r.adelanteHasta(entradaDe(recortes[static_cast<std::size_t>(i)], c), c.capaSalida);
      double norma = 1.0;
      if (c.salidaNormalizada == 1) {
        double suma = 0;
        for (real v : y.d) suma += static_cast<double>(v) * v;
        norma = std::sqrt(suma);
        if (!(norma > 1e-12) || !std::isfinite(norma)) throw std::runtime_error("embedding nulo o no finito");
      }
      std::vector<float>& v = sal[static_cast<std::size_t>(i)];
      v.resize(y.size());
      for (std::size_t j = 0; j < v.size(); j++) v[j] = static_cast<float>(y.d[j] / norma);
    }
  });
  return sal;
}

Gradiente gradiente(const ModeloCargado& m, const std::vector<Muestra>& muestras, int hilos) {
  Gradiente g;
  const CabeceraCubw2& c = m.cabecera();
  int fuera, dentro;
  repartir(muestras.size(), hilos, fuera, dentro);
  Ops ops(dentro);

  // Una réplica por hilo, creada antes de repartir: la suma final recorre siempre el mismo orden.
  std::vector<std::unique_ptr<Modelo>> replicas;
  std::vector<double> perdidas(muestras.size(), 0.0);
  std::vector<uint8_t> acierto(muestras.size(), 0);
  for (int h = 0; h < fuera; h++) replicas.emplace_back(new Modelo(m.modelo().replica(ops)));
  const long long n = static_cast<long long>(muestras.size());
  paraleloRango(fuera, fuera, [&](int hIni, int hFin) {
    for (int h = hIni; h < hFin; h++) {
      Modelo& r = *replicas[static_cast<std::size_t>(h)];
      for (long long i = h * n / fuera; i < (h + 1) * n / fuera; i++) {
        const Muestra& s = muestras[static_cast<std::size_t>(i)];
        Matriz logits = r.adelante(entradaDe(s.pixeles, c));
        if (s.etiqueta >= logits.size()) throw std::invalid_argument("etiqueta fuera de rango " + std::to_string(s.etiqueta));
        int objetivo = static_cast<int>(s.etiqueta);
        perdidas[static_cast<std::size_t>(i)] = perdida::entropiaCruzada(logits, objetivo);
        acierto[static_cast<std::size_t>(i)] = perdida::argmax(logits) == objetivo ? 1 : 0;
        r.atras(perdida::grad(logits, objetivo));
        r.acumularGrad();
      }
    }
  });
  for (double p : perdidas) g.sumaPerdida += p;
  for (uint8_t a : acierto) g.aciertos += a;

  g.datos.reserve(m.numParametros() * 4);
  for (std::size_t k = 0; k < m.modelo().capas().size(); k++) {
    if (!m.modelo().capas()[k]->tieneParametros()) continue;
    for (bool pesos : {true, false}) {
      std::vector<const Matriz*> partes;
      for (auto& r : replicas) {
        Capa* capa = r->capas()[k].get();
        partes.push_back(pesos ? capa->gradPesos() : capa->gradSesgos());
      }
      Capa* base = m.modelo().capas()[k].get();
      std::size_t total = pesos ? base->pesos()->size() : base->sesgos()->size();
      for (std::size_t j = 0; j < total; j++) {
        double suma = 0;
        for (const Matriz* p : partes) suma += p->d[j];
        float f = static_cast<float>(suma);
        uint32_t u;
        std::memcpy(&u, &f, 4);
        for (int s = 24; s >= 0; s -= 8) g.datos.push_back(static_cast<uint8_t>(u >> s));
      }
    }
  }
  return g;
}

}  // namespace aiw
