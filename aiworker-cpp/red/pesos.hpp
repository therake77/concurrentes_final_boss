// Lectura y escritura de pesos.
//
// El formato del sistema es CUBW v2 (interfaces.md §7, congelado): la cabecera de v1 más el tipo de modelo, la
// forma de entrada, la normalización, la capa de salida y, en el detector, sus parámetros. Las capas se
// escriben igual que en CUBW v1 de open-ai-cubes (docs/protocolo.md §3 de ese repo), en big-endian:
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

// Cabecera de CUBW v2 (interfaces.md §7.1). Los tres últimos campos solo existen en el detector (tipoModelo 1).
struct CabeceraCubw2 {
  int32_t tipoModelo = 2;         // 1 detector, 2 embeddings
  int32_t canales = 1;
  int32_t alto = 64;
  int32_t ancho = 64;
  int32_t normalizacion = 0;      // 0: píxel / 255
  int32_t salidaNormalizada = 1;  // 1: la salida de capaSalida se normaliza a longitud 1
  int32_t capaSalida = 0;         // índice de la capa cuya salida es el resultado en inferencia
  float caraMinPx = 40.0f;
  float factorEscala = 1.25f;
  float nmsIoU = 0.3f;
};

class LectorCubw2 : public LectorPesos {
 public:
  Modelo leer(const uint8_t* datos, std::size_t n, const Ops& ops) const override;
  // Igual que leer(), y además devuelve la cabecera.
  Modelo leer(const uint8_t* datos, std::size_t n, const Ops& ops, CabeceraCubw2& cabecera) const;
};

// Serializa en CUBW v1 (pesos en float32).
std::vector<uint8_t> escribirCubw1(const Modelo& modelo);

// Serializa en CUBW v2 con la cabecera dada.
std::vector<uint8_t> escribirCubw2(const Modelo& modelo, const CabeceraCubw2& cabecera);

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
