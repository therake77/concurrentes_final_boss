// Modelo secuencial, pérdida softmax + entropía cruzada y SGD con momento.
// Port de cc4p1.nn.Model, cc4p1.train.SoftmaxCrossEntropy y cc4p1.train.SGD (open-ai-cubes).
//
// Concurrencia: igual que las capas, un Modelo lo usa un solo hilo a la vez; para varias muestras en
// paralelo se usa replica() (parámetros compartidos, cachés propias). Sgd guarda la velocidad de cada
// parámetro y no es seguro llamarlo desde varios hilos.
#pragma once

#include <memory>
#include <unordered_map>
#include <vector>

#include "capas.hpp"

namespace aiw {

class Modelo {
 public:
  explicit Modelo(int32_t semillaGlobal = 0) : semilla_(semillaGlobal) {}
  Modelo(Modelo&&) = default;
  Modelo& operator=(Modelo&&) = default;

  // Agrega la capa e inicializa sus parámetros con la sub-semilla de su posición (como Model.add en Java).
  void agregar(std::unique_ptr<Capa> capa);
  // Agrega la capa tal cual (parámetros ya cargados).
  void agregarSinIniciar(std::unique_ptr<Capa> capa);

  Matriz adelante(const Matriz& entrada);
  // Inferencia hasta la capa `ultima` inclusive (capaSalida de CUBW v2): las capas siguientes no se calculan.
  Matriz adelanteHasta(const Matriz& entrada, int ultima);
  Matriz atras(const Matriz& gradSalida);
  void ceroGrad();
  void acumularGrad();
  Modelo replica(const Ops& ops) const;

  std::vector<std::unique_ptr<Capa>>& capas() { return capas_; }
  const std::vector<std::unique_ptr<Capa>>& capas() const { return capas_; }
  int32_t subSemilla(int indice) const;

 private:
  int32_t semilla_;
  std::vector<std::unique_ptr<Capa>> capas_;
};

namespace perdida {
std::vector<double> softmax(const Matriz& logits);
double entropiaCruzada(const Matriz& logits, int objetivo);
Matriz grad(const Matriz& logits, int objetivo);  // softmax − onehot
int argmax(const Matriz& logits);
}  // namespace perdida

class Sgd {
 public:
  Sgd(double momento, double decaimiento) : momento_(momento), decaimiento_(decaimiento) {}
  void paso(Matriz& param, const Matriz& grad, double lr);

 private:
  double momento_;
  double decaimiento_;
  std::unordered_map<const Matriz*, std::vector<double>> velocidad_;
};

void escalar(Matriz& m, double s);

}  // namespace aiw
