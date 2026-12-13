// Operaciones de matrices, port de cc4p1.nn.MatOps (open-ai-cubes). Mismo orden de suma que Java; con
// -DAIW_DOBLE los resultados coinciden con Java bit a bit.
#pragma once

#include "matriz.hpp"

namespace aiw {

// Ordinales iguales a MatOps.Activation de Java y al campo "act" del formato CUBW.
enum class Activacion : int32_t { RELU = 0, SIGMOID = 1, TANH = 2, LINEAL = 3 };

Activacion activacionDesde(int32_t ordinal);
double aplicar(Activacion a, double x);
// Derivada evaluada sobre la SALIDA de la activación (como en Java).
double derivada(Activacion a, double salida);

class Ops {
 public:
  explicit Ops(int hilos = 1);
  int hilos() const { return hilos_; }

  Matriz matMul(const Matriz& a, const Matriz& b) const;    // a · b
  Matriz matMulAT(const Matriz& a, const Matriz& b) const;  // aᵀ · b
  Matriz matMulBT(const Matriz& a, const Matriz& b) const;  // a · bᵀ
  void sumarSesgoFilas(Matriz& m, const Matriz& sesgo) const;  // m[i][j] += sesgo[j]
  void sumarSesgoCanales(Matriz& m, const Matriz& sesgo) const;  // m[c][j] += sesgo[c]
  void aplicarActivacion(Matriz& m, Activacion a) const;
  Matriz gradActivacion(const Matriz& grad, const Matriz& salida, Activacion a) const;
  Matriz sumarFilas(const Matriz& a) const;    // 1 × cols
  Matriz sumarColumnas(const Matriz& a) const;  // filas × 1
  Matriz im2col(const Matriz& img, int canales, int alto, int ancho, int k, int paso, int relleno) const;
  Matriz col2im(const Matriz& cols, int canales, int alto, int ancho, int k, int paso, int relleno) const;

 private:
  int hilos_;
  // Para trabajos chicos no compensa crear hilos.
  int hilosPara(long long trabajo) const;
};

}  // namespace aiw
