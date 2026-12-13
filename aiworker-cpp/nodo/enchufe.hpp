// Socket TCP bloqueante sobre la API del sistema: POSIX en Linux y Winsock en Windows.
//
// Concurrencia: un hilo puede leer mientras otro escribe. Las escrituras de varios hilos las serializa quien lo
// usa (Sesion en trabajador.cpp). cerrar() se puede llamar desde cualquier hilo: hace shutdown, que despierta a
// los que esperan; el descriptor se libera en el destructor, cuando ya nadie lo usa.
#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <stdexcept>
#include <string>

#include "trama.hpp"

namespace aiw {

struct ErrorRed : std::runtime_error {
  using std::runtime_error::runtime_error;
};

void iniciarRed();  // WSAStartup en Windows; en Linux no hace nada

class Enchufe {
 public:
  ~Enchufe();
  Enchufe(const Enchufe&) = delete;
  Enchufe& operator=(const Enchufe&) = delete;

  static std::unique_ptr<Enchufe> conectar(const std::string& host, uint16_t puerto, int plazoMs);

  // Sin un solo byte durante lecturaMs, leer lanza ErrorRed.
  void plazos(int lecturaMs, int escrituraMs);
  void leerTodo(uint8_t* p, std::size_t n);
  void escribirTodo(const uint8_t* p, std::size_t n);
  Trama leerTrama();
  void cerrar();

 private:
  friend class Escucha;
  explicit Enchufe(intptr_t fd) : fd_(fd) {}
  intptr_t fd_;
  std::atomic<bool> cerrado_{false};
};

// Socket de escucha. El AIWorker no escucha: lo usan las pruebas y herramientas/tensor.
class Escucha {
 public:
  Escucha(const std::string& host, uint16_t puerto);  // puerto 0: uno libre
  ~Escucha();
  Escucha(const Escucha&) = delete;
  Escucha& operator=(const Escucha&) = delete;
  std::unique_ptr<Enchufe> aceptar();
  uint16_t puerto() const { return puerto_; }

 private:
  intptr_t fd_;
  uint16_t puerto_ = 0;
};

}  // namespace aiw
