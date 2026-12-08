// Capas de la red, port de cc4p1.nn (open-ai-cubes): Lineal, Conv, MaxPool y Aplanar.
//
// Contrato (igual que Layer en Java): cada capa procesa UNA muestra. adelante() guarda en caché lo que
// necesita atras(); atras() calcula el gradiente de la última muestra (ultimoGradPesos/Sesgos) y devuelve
// el gradiente respecto de la entrada. acumularGrad() suma ese gradiente al acumulador del mini-lote y
// ceroGrad() lo reinicia.
//
// Concurrencia: una capa NO es segura para usarla desde varios hilos a la vez, porque las cachés son
// por instancia. Para procesar muestras en paralelo se usa replica(): comparte los parámetros (de solo
// lectura mientras dura el lote) y tiene cachés y acumuladores propios. Los parámetros se modifican solo
// entre lotes (SGD), cuando ninguna réplica está calculando.
#pragma once

#include <memory>

#include "matriz.hpp"
#include "ops.hpp"

namespace aiw {

// Tipos del formato CUBW (Layer.TYPE_* en Java).
enum class TipoCapa : int32_t { LINEAL = 0, CONV = 1, APLANAR = 2, MAXPOOL = 3 };

class Capa {
 public:
  virtual ~Capa() = default;
  virtual TipoCapa tipo() const = 0;
  virtual void iniciar(int32_t semilla) { (void)semilla; }
  virtual Matriz adelante(const Matriz& entrada) = 0;
  virtual Matriz atras(const Matriz& gradSalida) = 0;
  virtual std::unique_ptr<Capa> replica(const Ops& ops) const = 0;

  virtual bool tieneParametros() const { return false; }
  virtual Matriz* pesos() { return nullptr; }
  virtual Matriz* sesgos() { return nullptr; }
  virtual Matriz* gradPesos() { return nullptr; }  // acumulador del mini-lote
  virtual Matriz* gradSesgos() { return nullptr; }
  virtual const Matriz* ultimoGradPesos() const { return nullptr; }  // gradiente de la última muestra
  virtual const Matriz* ultimoGradSesgos() const { return nullptr; }
  virtual void ceroGrad() {}
  virtual void acumularGrad() {}
};

// Base común de las capas con parámetros (pesos y sesgos compartidos entre réplicas).
class CapaConParametros : public Capa {
 public:
  bool tieneParametros() const override { return true; }
  Matriz* pesos() override { return w_.get(); }
  Matriz* sesgos() override { return b_.get(); }
  Matriz* gradPesos() override { return &accW_; }
  Matriz* gradSesgos() override { return &accB_; }
  const Matriz* ultimoGradPesos() const override { return &dW_; }
  const Matriz* ultimoGradSesgos() const override { return &dB_; }
  void ceroGrad() override;
  void acumularGrad() override;
  void iniciar(int32_t semilla) override;  // Xavier en pesos, sesgos en cero

 protected:
  CapaConParametros(const Ops& ops, int filasW, int colsW, int nSesgos, Activacion act);
  CapaConParametros(const CapaConParametros& base, const Ops& ops);  // réplica

  const Ops* ops_;
  Activacion act_;
  std::shared_ptr<Matriz> w_;
  std::shared_ptr<Matriz> b_;
  Matriz accW_, accB_;
  Matriz dW_, dB_;
  Matriz ultimaSalida_;
};

class Lineal : public CapaConParametros {
 public:
  Lineal(int entradas, int salidas, Activacion act, const Ops& ops);
  TipoCapa tipo() const override { return TipoCapa::LINEAL; }
  Matriz adelante(const Matriz& entrada) override;
  Matriz atras(const Matriz& gradSalida) override;
  std::unique_ptr<Capa> replica(const Ops& ops) const override;
  Activacion activacion() const { return act_; }
  int entradas() const { return w_->filas; }
  int salidas() const { return w_->cols; }

 private:
  Lineal(const Lineal& base, const Ops& ops) : CapaConParametros(base, ops) {}
  Matriz ultimaEntrada_;
};

class Conv : public CapaConParametros {
 public:
  Conv(int canales, int alto, int ancho, int salidas, int k, int paso, int relleno, Activacion act, const Ops& ops);
  TipoCapa tipo() const override { return TipoCapa::CONV; }
  Matriz adelante(const Matriz& entrada) override;
  Matriz atras(const Matriz& gradSalida) override;
  std::unique_ptr<Capa> replica(const Ops& ops) const override;
  Activacion activacion() const { return act_; }
  int canales() const { return canales_; }
  int alto() const { return alto_; }
  int ancho() const { return ancho_; }
  int salidas() const { return w_->filas; }
  int k() const { return k_; }
  int paso() const { return paso_; }
  int relleno() const { return relleno_; }

 private:
  Conv(const Conv& base, const Ops& ops);
  int canales_, alto_, ancho_, k_, paso_, relleno_;
  Matriz ultimasCols_;
};

class MaxPool : public Capa {
 public:
  MaxPool(int canales, int alto, int ancho, int k, int paso);
  TipoCapa tipo() const override { return TipoCapa::MAXPOOL; }
  Matriz adelante(const Matriz& entrada) override;
  Matriz atras(const Matriz& gradSalida) override;
  std::unique_ptr<Capa> replica(const Ops& ops) const override;
  int canales() const { return canales_; }
  int alto() const { return alto_; }
  int ancho() const { return ancho_; }
  int k() const { return k_; }
  int paso() const { return paso_; }

 private:
  int canales_, alto_, ancho_, k_, paso_, salH_, salW_;
  std::vector<int> argmax_;
};

class Aplanar : public Capa {
 public:
  TipoCapa tipo() const override { return TipoCapa::APLANAR; }
  Matriz adelante(const Matriz& entrada) override;
  Matriz atras(const Matriz& gradSalida) override;
  std::unique_ptr<Capa> replica(const Ops& ops) const override;

 private:
  int filas_ = 0, cols_ = 0;
};

}  // namespace aiw
