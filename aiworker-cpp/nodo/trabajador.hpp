// AIWorker: se registra en cada AIController y calcula embeddings y gradientes (interfaces.md §4).
//
// Hilos:
//   - enlace (uno por controller): conecta, se registra, lee las tramas y reconecta con espera creciente. También
//     interpreta los modelos y pesos que llegan, así una tarea nunca se encola antes que los pesos que usa.
//   - latido (uno por conexión): W_HEARTBEAT cada segundo, aunque el hilo de cálculo esté ocupado.
//   - cálculo (uno): toma tareas de la cola y las reparte en `hilos` hilos (computo.hpp). Los EMBED pasan delante de
//     los gradientes: entrenar no detiene el reconocimiento (D-11).
// Candados:
//   - Sesion::escritura: una trama entera por vez en el socket (la escriben los tres hilos).
//   - mCola_ (con hayTarea_): las dos colas de tareas.
//   - mModelos_: el mapa de modelos cargados. Los modelos son inmutables y se usan por shared_ptr, así que
//     descargar uno no interrumpe la tarea que lo está usando.
//   - mEspera_ (con despertar_): solo para dormir entre reconexiones y latidos y poder despertar al cerrar.
// Los pesos de entrenamiento los guarda el hilo de enlace en la sesión; cada tarea se lleva su shared_ptr.
// No hay estado duradero: al reiniciar, el controller vuelve a enviar los modelos.
#pragma once

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <vector>

#include "computo.hpp"
#include "enchufe.hpp"
#include "trama.hpp"

namespace aiw {

struct OpcionesTrabajador {
  struct Direccion {
    std::string host;
    uint16_t puerto;
  };
  std::vector<Direccion> controladores;
  std::string id;
  int hilos = 1;    // máximo; un controller puede pedir menos (W_WELCOME, W_ROLE)
  int credito = 2;  // tareas en vuelo por controller (D-35)
  int conexionMs = 3000;
  int silencioMs = 5000;  // sin un byte del controller en este tiempo, la conexión se da por caída
  bool registro = true;   // mensajes en la salida de error
};

class Trabajador {
 public:
  explicit Trabajador(OpcionesTrabajador o);
  ~Trabajador();
  void iniciar();
  void parar();
  void esperar();  // hasta que parar() termine los hilos

 private:
  struct Sesion;
  struct Tarea;
  using ModeloPtr = std::shared_ptr<const ModeloCargado>;

  void enlazar(std::size_t indice);
  void latir(const std::shared_ptr<Sesion>& s);
  void calcular();
  void recibir(const std::shared_ptr<Sesion>& s, Trama& t);
  void encolar(Tarea t, bool urgente);
  void ejecutar(Tarea& t);
  void modeloListo(const std::shared_ptr<Sesion>& s, const Sha& sha, const std::vector<uint8_t>& datos);
  ModeloPtr buscar(const Sha& sha, std::size_t indice);
  bool dormir(int ms);  // false si hay que terminar
  void anotar(const std::string& m) const;

  OpcionesTrabajador o_;
  std::atomic<bool> fin_{false};
  std::vector<std::thread> hilos_;

  std::mutex mCola_;
  std::condition_variable hayTarea_;
  std::deque<Tarea> embed_, grad_;

  struct Cargado {
    ModeloPtr modelo;
    std::set<std::size_t> interesados;  // controllers que lo pidieron: se descarga cuando no queda ninguno
  };
  std::mutex mModelos_;
  std::map<Sha, Cargado> modelos_;

  std::mutex mEspera_;
  std::condition_variable despertar_;
  std::mutex mSesiones_;
  std::vector<std::shared_ptr<Sesion>> sesiones_;

  std::atomic<int64_t> ocupadoUs_{0};      // tiempo de cálculo de las tareas terminadas
  std::atomic<int64_t> inicioTareaUs_{0};  // 0 si no hay ninguna en curso
};

}  // namespace aiw
