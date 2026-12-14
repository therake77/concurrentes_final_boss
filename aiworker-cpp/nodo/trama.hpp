// Tramas del sistema (interfaces.md §1): u32 largo | u8 tipo | carga, todo big-endian. Escritor arma cargas y
// Lector las recorre; Lector lanza MalFormada si faltan bytes o sobran. Sin hilos ni estado compartido.
#pragma once

#include <cstddef>
#include <cstdint>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

#include "sha256.hpp"

namespace aiw {

constexpr std::size_t kMaxCarga = 1 << 20;        // 1 MiB
constexpr std::size_t kMaxParte = 900000;         // datos de una transferencia por partes
constexpr std::size_t kBytesRecorte = 64 * 64;

enum Tipo : uint8_t {
  T_ERROR = 0x01,
  T_PING = 0x02,
  T_PONG = 0x03,
  W_REGISTER = 0xA0,
  W_WELCOME = 0xA1,
  W_ROLE = 0xA2,
  W_MODEL_REQ = 0xA3,
  W_MODEL_PART = 0xA4,
  W_LOAD = 0xA5,
  W_LOADED = 0xA6,
  W_UNLOAD = 0xA7,
  W_TASK_EMBED = 0xA8,
  W_RESULT_EMBED = 0xA9,
  W_TASK_GRAD = 0xAA,
  W_RESULT_GRAD = 0xAB,
  W_WEIGHTS = 0xAC,
  W_HEARTBEAT = 0xAD,
  W_CANCEL = 0xAE,
};

struct MalFormada : std::runtime_error {
  using std::runtime_error::runtime_error;
};

struct Trama {
  uint8_t tipo = 0;
  std::vector<uint8_t> carga;
};

class Escritor {
 public:
  Escritor& u8(uint8_t v);
  Escritor& u16(uint16_t v);
  Escritor& u32(uint32_t v);
  Escritor& u64(uint64_t v);
  Escritor& f32(float v);
  Escritor& str(const std::string& s);
  Escritor& bytes(const uint8_t* p, std::size_t n);
  Escritor& sha(const Sha& s) { return bytes(s.data(), s.size()); }
  Escritor& vec(const std::vector<float>& v);
  const std::vector<uint8_t>& datos() const { return d_; }

 private:
  std::vector<uint8_t> d_;
};

class Lector {
 public:
  explicit Lector(const std::vector<uint8_t>& d) : p_(d.data()), n_(d.size()) {}
  uint8_t u8() { return static_cast<uint8_t>(entero(1)); }
  uint16_t u16() { return static_cast<uint16_t>(entero(2)); }
  uint32_t u32() { return static_cast<uint32_t>(entero(4)); }
  uint64_t u64() { return entero(8); }
  float f32();
  std::string str();
  // Puntero dentro de la carga: vale mientras viva el vector leído.
  std::pair<const uint8_t*, std::size_t> bytes();
  Sha sha();
  std::vector<float> vec();
  void fin() const;

 private:
  const uint8_t* p_;
  std::size_t n_;
  std::size_t i_ = 0;
  uint64_t entero(int bytes);
  const uint8_t* tomar(std::size_t n);
};

// Trama completa lista para enviar.
std::vector<uint8_t> codificar(uint8_t tipo, const std::vector<uint8_t>& carga);

}  // namespace aiw
