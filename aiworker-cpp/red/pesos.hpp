// Lectura y escritura de pesos.
//
// El formato definitivo del sistema (interfaces.md §6) está PENDIENTE: debe agregar activación NONE para
// la capa de embedding, la marca de normalizar a longitud 1, el tipo de modelo, la versión y la forma de
// entrada. Por eso el resto del worker depende solo de la interfaz LectorPesos. Por ahora la única
// implementación es CUBW v1 de open-ai-cubes (docs/protocolo.md §3 de ese repo), en big-endian:
//
//   "CUBW" | i32 versión=1 | i32 nCapas | por capa: i32 tipo + campos
//     CONV(1):    act, canales, alto, ancho, salidas, k, paso, relleno | f32 kernel[salidas·canales·k·k] | f32 sesgo[salidas]
//     LINEAL(0):  act, entradas, salidas | f32 pesos[entradas·salidas] | f32 sesgo[salidas]
//     MAXPOOL(3): canales, alto, ancho, k, paso
//     APLANAR(2): (sin campos)
#pragma once

#include <cstdint>
#include <vector>

#include "modelo.hpp"

namespace aiw {

class LectorPesos {
 public:
  virtual ~LectorPesos() = default;
  // Construye el modelo. Las capas guardan un puntero a ops: ops debe vivir más que el modelo.
  virtual Modelo leer(const uint8_t* datos, std::size_t n, const Ops& ops) const = 0;
};

class LectorCubw1 : public LectorPesos {
 public:
  Modelo leer(const uint8_t* datos, std::size_t n, const Ops& ops) const override;
};

// Serializa en CUBW v1 (pesos en float32).
std::vector<uint8_t> escribirCubw1(const Modelo& modelo);

// Utilidades big-endian compartidas con las pruebas.
class LectorBE {
 public:
  LectorBE(const uint8_t* p, std::size_t n) : p_(p), n_(n) {}
  int32_t i32();
  float f32();
  double f64();
  void bytes(uint8_t* destino, std::size_t n);
  std::size_t restantes() const { return n_ - i_; }

 private:
  const uint8_t* p_;
  std::size_t n_;
  std::size_t i_ = 0;
  uint64_t entero(int bytes);
};

}  // namespace aiw
