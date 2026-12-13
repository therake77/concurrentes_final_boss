#include "ops.hpp"

#include <algorithm>
#include <cmath>
#include <string>
#include <vector>

#include "hilos.hpp"

namespace aiw {

namespace {

std::string forma(const Matriz& m) { return std::to_string(m.filas) + "x" + std::to_string(m.cols); }

void exigir(bool cond, const std::string& msg) {
  if (!cond) throw std::invalid_argument(msg);
}

}  // namespace

void llenarXavier(Matriz& m, int32_t semilla) {
  RandomJava r(semilla);
  double limite = std::sqrt(6.0 / (m.filas + m.cols));
  for (std::size_t i = 0; i < m.d.size(); i++) {
    m.d[i] = static_cast<real>((r.nextDouble() * 2.0 - 1.0) * limite);
  }
}

Activacion activacionDesde(int32_t ordinal) {
  if (ordinal < 0 || ordinal > 3) throw std::invalid_argument("activación desconocida " + std::to_string(ordinal));
  return static_cast<Activacion>(ordinal);
}

double aplicar(Activacion a, double x) {
  switch (a) {
    case Activacion::RELU: return x > 0.0 ? x : 0.0;
    case Activacion::SIGMOID: return 1.0 / (1.0 + std::exp(-x));
    case Activacion::TANH: return std::tanh(x);
    case Activacion::LINEAL: return x;
  }
  return x;
}

double derivada(Activacion a, double salida) {
  switch (a) {
    case Activacion::RELU: return salida > 0.0 ? 1.0 : 0.0;
    case Activacion::SIGMOID: return salida * (1.0 - salida);
    case Activacion::TANH: return 1.0 - salida * salida;
    case Activacion::LINEAL: return 1.0;
  }
  return 1.0;
}

Ops::Ops(int hilos) : hilos_(hilos) {
  exigir(hilos >= 1, "Ops: se requiere al menos un hilo");
}

int Ops::hilosPara(long long trabajo) const { return trabajo < 32768 ? 1 : hilos_; }

Matriz Ops::matMul(const Matriz& a, const Matriz& b) const {
  exigir(a.cols == b.filas, "matMul: dimensiones incompatibles " + forma(a) + " * " + forma(b));
  Matriz c(a.filas, b.cols);
  const int n = a.cols, p = b.cols;
  paraleloRango(a.filas, hilosPara(static_cast<long long>(a.filas) * n * p), [&](int ini, int fin) {
    std::vector<double> acc(static_cast<std::size_t>(p));
    for (int i = ini; i < fin; i++) {
      std::fill(acc.begin(), acc.end(), 0.0);
      const real* fa = &a.d[static_cast<std::size_t>(i) * n];
      for (int k = 0; k < n; k++) {
        double aik = fa[k];
        const real* fb = &b.d[static_cast<std::size_t>(k) * p];
        for (int j = 0; j < p; j++) acc[j] += aik * fb[j];
      }
      real* fc = &c.d[static_cast<std::size_t>(i) * p];
      for (int j = 0; j < p; j++) fc[j] = static_cast<real>(acc[j]);
    }
  });
  return c;
}

Matriz Ops::matMulAT(const Matriz& a, const Matriz& b) const {
  exigir(a.filas == b.filas, "matMulAT: dimensiones incompatibles " + forma(a) + " * " + forma(b));
  Matriz c(a.cols, b.cols);
  const int m = a.filas, n = a.cols, p = b.cols;
  paraleloRango(n, hilosPara(static_cast<long long>(m) * n * p), [&](int ini, int fin) {
    std::vector<double> acc(static_cast<std::size_t>(p));
    for (int i = ini; i < fin; i++) {
      std::fill(acc.begin(), acc.end(), 0.0);
      for (int k = 0; k < m; k++) {
        double aki = a.d[static_cast<std::size_t>(k) * n + i];
        const real* fb = &b.d[static_cast<std::size_t>(k) * p];
        for (int j = 0; j < p; j++) acc[j] += aki * fb[j];
      }
      real* fc = &c.d[static_cast<std::size_t>(i) * p];
      for (int j = 0; j < p; j++) fc[j] = static_cast<real>(acc[j]);
    }
  });
  return c;
}

Matriz Ops::matMulBT(const Matriz& a, const Matriz& b) const {
  exigir(a.cols == b.cols, "matMulBT: dimensiones incompatibles " + forma(a) + " * " + forma(b));
  Matriz c(a.filas, b.filas);
  const int n = a.cols, p = b.filas;
  paraleloRango(a.filas, hilosPara(static_cast<long long>(a.filas) * n * p), [&](int ini, int fin) {
    for (int i = ini; i < fin; i++) {
      const real* fa = &a.d[static_cast<std::size_t>(i) * n];
      for (int j = 0; j < p; j++) {
        const real* fb = &b.d[static_cast<std::size_t>(j) * n];
        double suma = 0.0;
        for (int k = 0; k < n; k++) suma += static_cast<double>(fa[k]) * fb[k];
        c.d[static_cast<std::size_t>(i) * p + j] = static_cast<real>(suma);
      }
    }
  });
  return c;
}

void Ops::sumarSesgoFilas(Matriz& m, const Matriz& sesgo) const {
  exigir(static_cast<int>(sesgo.size()) == m.cols, "sumarSesgoFilas: se esperaban " + std::to_string(m.cols) +
                                                       " sesgos, se recibieron " + std::to_string(sesgo.size()));
  for (int i = 0; i < m.filas; i++) {
    for (int j = 0; j < m.cols; j++) m.d[static_cast<std::size_t>(i) * m.cols + j] += sesgo.d[j];
  }
}

void Ops::sumarSesgoCanales(Matriz& m, const Matriz& sesgo) const {
  exigir(static_cast<int>(sesgo.size()) == m.filas, "sumarSesgoCanales: se esperaban " + std::to_string(m.filas) +
                                                        " sesgos, se recibieron " + std::to_string(sesgo.size()));
  for (int c = 0; c < m.filas; c++) {
    real b = sesgo.d[c];
    for (int j = 0; j < m.cols; j++) m.d[static_cast<std::size_t>(c) * m.cols + j] += b;
  }
}

void Ops::aplicarActivacion(Matriz& m, Activacion a) const {
  if (a == Activacion::LINEAL) return;
  const int n = static_cast<int>(m.size());
  paraleloRango(n, hilosPara(static_cast<long long>(n) * 8), [&](int ini, int fin) {
    for (int i = ini; i < fin; i++) m.d[i] = static_cast<real>(aplicar(a, m.d[i]));
  });
}

Matriz Ops::gradActivacion(const Matriz& grad, const Matriz& salida, Activacion a) const {
  exigir(grad.filas == salida.filas && grad.cols == salida.cols,
         "gradActivacion: dimensiones incompatibles " + forma(grad) + " y " + forma(salida));
  Matriz c(grad.filas, grad.cols);
  for (std::size_t i = 0; i < c.size(); i++) {
    c.d[i] = static_cast<real>(static_cast<double>(grad.d[i]) * derivada(a, salida.d[i]));
  }
  return c;
}

Matriz Ops::sumarFilas(const Matriz& a) const {
  Matriz c(1, a.cols);
  for (int j = 0; j < a.cols; j++) {
    double suma = 0.0;
    for (int i = 0; i < a.filas; i++) suma += a.d[static_cast<std::size_t>(i) * a.cols + j];
    c.d[j] = static_cast<real>(suma);
  }
  return c;
}

Matriz Ops::sumarColumnas(const Matriz& a) const {
  Matriz c(a.filas, 1);
  for (int i = 0; i < a.filas; i++) {
    double suma = 0.0;
    for (int j = 0; j < a.cols; j++) suma += a.d[static_cast<std::size_t>(i) * a.cols + j];
    c.d[i] = static_cast<real>(suma);
  }
  return c;
}

Matriz Ops::im2col(const Matriz& img, int canales, int alto, int ancho, int k, int paso, int relleno) const {
  exigir(img.filas == canales && img.cols == alto * ancho,
         "im2col: se esperaba " + std::to_string(canales) + "x" + std::to_string(alto * ancho) + ", se recibió " +
             forma(img));
  const int salH = (alto + 2 * relleno - k) / paso + 1;
  const int salW = (ancho + 2 * relleno - k) / paso + 1;
  Matriz cols(canales * k * k, salH * salW);
  const int parches = salH * salW;
  paraleloRango(parches, hilosPara(static_cast<long long>(parches) * canales * k * k), [&](int ini, int fin) {
    for (int parche = ini; parche < fin; parche++) {
      int oh = parche / salW, ow = parche % salW;
      for (int c = 0; c < canales; c++) {
        std::size_t base = static_cast<std::size_t>(c) * alto * ancho;
        for (int ki = 0; ki < k; ki++) {
          int ih = oh * paso + ki - relleno;
          for (int kj = 0; kj < k; kj++) {
            int iw = ow * paso + kj - relleno;
            int fila = (c * k + ki) * k + kj;
            real v = 0;
            if (ih >= 0 && ih < alto && iw >= 0 && iw < ancho) v = img.d[base + static_cast<std::size_t>(ih) * ancho + iw];
            cols.d[static_cast<std::size_t>(fila) * parches + parche] = v;
          }
        }
      }
    }
  });
  return cols;
}

Matriz Ops::col2im(const Matriz& cols, int canales, int alto, int ancho, int k, int paso, int relleno) const {
  const int salH = (alto + 2 * relleno - k) / paso + 1;
  const int salW = (ancho + 2 * relleno - k) / paso + 1;
  exigir(cols.filas == canales * k * k && cols.cols == salH * salW,
         "col2im: se esperaba " + std::to_string(canales * k * k) + "x" + std::to_string(salH * salW) +
             ", se recibió " + forma(cols));
  Matriz img(canales, alto * ancho);
  const int parches = salH * salW;
  // Cada hilo toma canales completos: escribe solo en su porción de la imagen.
  paraleloRango(canales, hilosPara(static_cast<long long>(canales) * parches * k * k), [&](int ini, int fin) {
    std::vector<double> acc(static_cast<std::size_t>(alto) * ancho);
    for (int c = ini; c < fin; c++) {
      std::fill(acc.begin(), acc.end(), 0.0);
      for (int oh = 0; oh < salH; oh++) {
        for (int ow = 0; ow < salW; ow++) {
          int parche = oh * salW + ow;
          for (int ki = 0; ki < k; ki++) {
            int ih = oh * paso + ki - relleno;
            if (ih < 0 || ih >= alto) continue;
            for (int kj = 0; kj < k; kj++) {
              int iw = ow * paso + kj - relleno;
              if (iw < 0 || iw >= ancho) continue;
              int fila = (c * k + ki) * k + kj;
              acc[static_cast<std::size_t>(ih) * ancho + iw] += cols.d[static_cast<std::size_t>(fila) * parches + parche];
            }
          }
        }
      }
      std::size_t base = static_cast<std::size_t>(c) * alto * ancho;
      for (std::size_t i = 0; i < acc.size(); i++) img.d[base + i] = static_cast<real>(acc[i]);
    }
  });
  return img;
}

}  // namespace aiw
