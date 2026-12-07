// Matriz densa por filas (row-major), igual que cc4p1.nn.Matriz de open-ai-cubes.
//
// Convención de formas (la misma de Java):
//   - vector:  1 × n
//   - imagen:  canales × (alto·ancho)
//   - Lineal:  pesos [entradas][salidas], sesgo 1 × salidas
//   - Conv:    kernel [salidas][entradas·k·k], sesgo 1 × salidas
//
// El tipo numérico se fija al compilar: float por defecto (el formato de pesos es float32) o double con
// -DAIW_DOBLE (para comparar exacto contra Java y para diferencias finitas finas). Las sumas internas
// de los productos de matrices se acumulan siempre en double.
#pragma once

#include <cstddef>
#include <cstdint>
#include <stdexcept>
#include <string>
#include <vector>

namespace aiw {

#ifdef AIW_DOBLE
using real = double;
#else
using real = float;
#endif

struct Matriz {
  int filas = 0;
  int cols = 0;
  std::vector<real> d;

  Matriz() = default;

  Matriz(int f, int c) : filas(f), cols(c), d(tamano(f, c), real(0)) {}

  Matriz(std::vector<real> datos, int f, int c) : filas(f), cols(c), d(std::move(datos)) {
    if (d.size() != tamano(f, c)) {
      throw std::invalid_argument("Matriz: se esperaban " + std::to_string(tamano(f, c)) +
                                  " elementos, se recibieron " + std::to_string(d.size()));
    }
  }

  std::size_t size() const { return d.size(); }
  real& operator[](std::size_t i) { return d[i]; }
  real operator[](std::size_t i) const { return d[i]; }

  // Copia con otra forma (mismo número de elementos).
  Matriz reformar(int f, int c) const { return Matriz(d, f, c); }

  void ceros() {
    for (auto& v : d) v = real(0);
  }

  static std::size_t tamano(int f, int c) {
    if (f < 0 || c < 0) throw std::invalid_argument("Matriz: dimensiones negativas");
    return static_cast<std::size_t>(f) * static_cast<std::size_t>(c);
  }
};

// Generador idéntico a java.util.Random (LCG de 48 bits), para que la inicialización de pesos sea la misma
// que en Java con la misma semilla.
class RandomJava {
 public:
  explicit RandomJava(int64_t semilla) : s_((static_cast<uint64_t>(semilla) ^ kMult) & kMask) {}

  double nextDouble() {
    int64_t alto = static_cast<int64_t>(next(26)) << 27;
    int64_t bajo = static_cast<int64_t>(next(27));
    return static_cast<double>(alto + bajo) * (1.0 / static_cast<double>(int64_t(1) << 53));
  }

 private:
  static constexpr uint64_t kMult = 0x5DEECE66DULL;
  static constexpr uint64_t kMask = (uint64_t(1) << 48) - 1;
  uint64_t s_;

  int32_t next(int bits) {
    s_ = (s_ * kMult + 0xBULL) & kMask;
    return static_cast<int32_t>(static_cast<int64_t>(s_ >> (48 - bits)));
  }
};

// Xavier uniforme, igual que Matriz.fill(seed) de Java: límite sqrt(6/(filas+cols)).
void llenarXavier(Matriz& m, int32_t semilla);

}  // namespace aiw
