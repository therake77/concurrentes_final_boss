#include "capas.hpp"

#include <limits>
#include <string>

namespace aiw {

namespace {

void exigir(bool cond, const std::string& msg) {
  if (!cond) throw std::invalid_argument(msg);
}

std::string forma(const Matriz& m) { return std::to_string(m.filas) + "x" + std::to_string(m.cols); }

void sumarEn(Matriz& acc, const Matriz& d) {
  exigir(acc.size() == d.size(), "acumularGrad: falta un atras() previo");
  for (std::size_t i = 0; i < acc.size(); i++) acc.d[i] += d.d[i];
}

}  // namespace

// ---------- CapaConParametros ----------

CapaConParametros::CapaConParametros(const Ops& ops, int filasW, int colsW, int nSesgos, Activacion act)
    : ops_(&ops),
      act_(act),
      w_(std::make_shared<Matriz>(filasW, colsW)),
      b_(std::make_shared<Matriz>(1, nSesgos)),
      accW_(filasW, colsW),
      accB_(1, nSesgos) {}

CapaConParametros::CapaConParametros(const CapaConParametros& base, const Ops& ops)
    : ops_(&ops),
      act_(base.act_),
      w_(base.w_),
      b_(base.b_),
      accW_(base.w_->filas, base.w_->cols),
      accB_(1, base.b_->cols) {}

void CapaConParametros::iniciar(int32_t semilla) {
  llenarXavier(*w_, semilla);
  b_->ceros();
}

void CapaConParametros::ceroGrad() {
  accW_.ceros();
  accB_.ceros();
}

void CapaConParametros::acumularGrad() {
  sumarEn(accW_, dW_);
  sumarEn(accB_, dB_);
}

// ---------- Lineal ----------

Lineal::Lineal(int entradas, int salidas, Activacion act, const Ops& ops)
    : CapaConParametros(ops, entradas, salidas, salidas, act) {}

Matriz Lineal::adelante(const Matriz& entrada) {
  exigir(entrada.cols == w_->filas, "Lineal: se esperaban " + std::to_string(w_->filas) + " entradas, se recibieron " +
                                        std::to_string(entrada.cols));
  Matriz sal = ops_->matMul(entrada, *w_);
  ops_->sumarSesgoFilas(sal, *b_);
  ops_->aplicarActivacion(sal, act_);
  ultimaEntrada_ = entrada;
  ultimaSalida_ = sal;
  return sal;
}

Matriz Lineal::atras(const Matriz& gradSalida) {
  exigir(ultimaSalida_.size() > 0, "Lineal: atras requiere un adelante previo");
  exigir(gradSalida.filas == ultimaSalida_.filas && gradSalida.cols == ultimaSalida_.cols,
         "Lineal: gradiente " + forma(gradSalida) + " no coincide con la salida " + forma(ultimaSalida_));
  Matriz dZ = ops_->gradActivacion(gradSalida, ultimaSalida_, act_);
  dW_ = ops_->matMulAT(ultimaEntrada_, dZ);
  dB_ = ops_->sumarFilas(dZ);
  return ops_->matMulBT(dZ, *w_);
}

std::unique_ptr<Capa> Lineal::replica(const Ops& ops) const {
  return std::unique_ptr<Capa>(new Lineal(*this, ops));
}

// ---------- Conv ----------

Conv::Conv(int canales, int alto, int ancho, int salidas, int k, int paso, int relleno, Activacion act, const Ops& ops)
    : CapaConParametros(ops, salidas, canales * k * k, salidas, act),
      canales_(canales),
      alto_(alto),
      ancho_(ancho),
      k_(k),
      paso_(paso),
      relleno_(relleno) {
  exigir(canales > 0 && alto > 0 && ancho > 0 && salidas > 0 && k > 0 && paso > 0 && relleno >= 0,
         "Conv: parámetros inválidos");
  exigir(alto + 2 * relleno >= k && ancho + 2 * relleno >= k, "Conv: el kernel es más grande que la entrada");
}

Conv::Conv(const Conv& base, const Ops& ops)
    : CapaConParametros(base, ops),
      canales_(base.canales_),
      alto_(base.alto_),
      ancho_(base.ancho_),
      k_(base.k_),
      paso_(base.paso_),
      relleno_(base.relleno_) {}

Matriz Conv::adelante(const Matriz& entrada) {
  exigir(entrada.filas == canales_ && entrada.cols == alto_ * ancho_,
         "Conv: se esperaba " + std::to_string(canales_) + "x" + std::to_string(alto_ * ancho_) + ", se recibió " +
             forma(entrada));
  Matriz cols = ops_->im2col(entrada, canales_, alto_, ancho_, k_, paso_, relleno_);
  Matriz sal = ops_->matMul(*w_, cols);
  ops_->sumarSesgoCanales(sal, *b_);
  ops_->aplicarActivacion(sal, act_);
  ultimasCols_ = std::move(cols);
  ultimaSalida_ = sal;
  return sal;
}

Matriz Conv::atras(const Matriz& gradSalida) {
  exigir(ultimaSalida_.size() > 0, "Conv: atras requiere un adelante previo");
  exigir(gradSalida.filas == ultimaSalida_.filas && gradSalida.cols == ultimaSalida_.cols,
         "Conv: gradiente " + forma(gradSalida) + " no coincide con la salida " + forma(ultimaSalida_));
  Matriz dZ = ops_->gradActivacion(gradSalida, ultimaSalida_, act_);
  dW_ = ops_->matMulBT(dZ, ultimasCols_);
  dB_ = ops_->sumarColumnas(dZ).reformar(1, dZ.filas);
  Matriz dCols = ops_->matMulAT(*w_, dZ);
  return ops_->col2im(dCols, canales_, alto_, ancho_, k_, paso_, relleno_);
}

std::unique_ptr<Capa> Conv::replica(const Ops& ops) const { return std::unique_ptr<Capa>(new Conv(*this, ops)); }

// ---------- MaxPool ----------

MaxPool::MaxPool(int canales, int alto, int ancho, int k, int paso)
    : canales_(canales), alto_(alto), ancho_(ancho), k_(k), paso_(paso) {
  exigir(canales > 0 && k > 0 && paso > 0 && alto >= k && ancho >= k, "MaxPool: parámetros inválidos");
  salH_ = (alto - k) / paso + 1;
  salW_ = (ancho - k) / paso + 1;
}

Matriz MaxPool::adelante(const Matriz& entrada) {
  exigir(entrada.filas == canales_ && entrada.cols == alto_ * ancho_,
         "MaxPool: se esperaba " + std::to_string(canales_) + "x" + std::to_string(alto_ * ancho_) +
             ", se recibió " + forma(entrada));
  Matriz sal(canales_, salH_ * salW_);
  argmax_.assign(sal.size(), -1);
  for (int c = 0; c < canales_; c++) {
    int baseEnt = c * alto_ * ancho_;
    int baseSal = c * salH_ * salW_;
    for (int oh = 0; oh < salH_; oh++) {
      for (int ow = 0; ow < salW_; ow++) {
        int mejor = -1;
        double mejorVal = -std::numeric_limits<double>::infinity();
        for (int ki = 0; ki < k_; ki++) {
          int ih = oh * paso_ + ki;
          for (int kj = 0; kj < k_; kj++) {
            int idx = baseEnt + ih * ancho_ + ow * paso_ + kj;
            double v = entrada.d[idx];
            if (v > mejorVal) {
              mejorVal = v;
              mejor = idx;
            }
          }
        }
        int o = baseSal + oh * salW_ + ow;
        sal.d[o] = static_cast<real>(mejorVal);
        argmax_[o] = mejor;
      }
    }
  }
  return sal;
}

Matriz MaxPool::atras(const Matriz& gradSalida) {
  exigir(!argmax_.empty(), "MaxPool: atras requiere un adelante previo");
  exigir(gradSalida.filas == canales_ && gradSalida.cols == salH_ * salW_,
         "MaxPool: gradiente " + forma(gradSalida) + " no coincide con la salida");
  Matriz g(canales_, alto_ * ancho_);
  for (std::size_t i = 0; i < gradSalida.size(); i++) {
    if (argmax_[i] >= 0) g.d[argmax_[i]] += gradSalida.d[i];  // -1 solo si la ventana era toda NaN
  }
  return g;
}

std::unique_ptr<Capa> MaxPool::replica(const Ops&) const {
  return std::unique_ptr<Capa>(new MaxPool(canales_, alto_, ancho_, k_, paso_));
}

// ---------- Aplanar ----------

Matriz Aplanar::adelante(const Matriz& entrada) {
  filas_ = entrada.filas;
  cols_ = entrada.cols;
  return entrada.reformar(1, static_cast<int>(entrada.size()));
}

Matriz Aplanar::atras(const Matriz& gradSalida) {
  exigir(filas_ > 0 && cols_ > 0, "Aplanar: atras requiere un adelante previo");
  return gradSalida.reformar(filas_, cols_);
}

std::unique_ptr<Capa> Aplanar::replica(const Ops&) const { return std::unique_ptr<Capa>(new Aplanar()); }

}  // namespace aiw
