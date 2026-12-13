#include "trama.hpp"

#include <cstring>

namespace aiw {

Escritor& Escritor::u8(uint8_t v) {
  d_.push_back(v);
  return *this;
}

Escritor& Escritor::u16(uint16_t v) { return u8(static_cast<uint8_t>(v >> 8)).u8(static_cast<uint8_t>(v)); }

Escritor& Escritor::u32(uint32_t v) {
  return u16(static_cast<uint16_t>(v >> 16)).u16(static_cast<uint16_t>(v));
}

Escritor& Escritor::u64(uint64_t v) {
  return u32(static_cast<uint32_t>(v >> 32)).u32(static_cast<uint32_t>(v));
}

Escritor& Escritor::f32(float v) {
  uint32_t u;
  std::memcpy(&u, &v, 4);
  return u32(u);
}

Escritor& Escritor::str(const std::string& s) {
  if (s.size() > 0xFFFF) throw std::invalid_argument("str de más de 65535 bytes");
  u16(static_cast<uint16_t>(s.size()));
  d_.insert(d_.end(), s.begin(), s.end());
  return *this;
}

Escritor& Escritor::bytes(const uint8_t* p, std::size_t n) {
  u32(static_cast<uint32_t>(n));
  d_.insert(d_.end(), p, p + n);
  return *this;
}

Escritor& Escritor::vec(const std::vector<float>& v) {
  u32(static_cast<uint32_t>(v.size()));
  for (float x : v) f32(x);
  return *this;
}

const uint8_t* Lector::tomar(std::size_t n) {
  if (n_ - i_ < n) throw MalFormada("carga truncada");
  const uint8_t* p = p_ + i_;
  i_ += n;
  return p;
}

uint64_t Lector::entero(int bytes) {
  const uint8_t* p = tomar(static_cast<std::size_t>(bytes));
  uint64_t v = 0;
  for (int k = 0; k < bytes; k++) v = (v << 8) | p[k];
  return v;
}

float Lector::f32() {
  uint32_t u = u32();
  float f;
  std::memcpy(&f, &u, 4);
  return f;
}

std::string Lector::str() {
  std::size_t n = u16();
  const uint8_t* p = tomar(n);
  return std::string(reinterpret_cast<const char*>(p), n);
}

std::pair<const uint8_t*, std::size_t> Lector::bytes() {
  std::size_t n = u32();
  return {tomar(n), n};
}

Sha Lector::sha() {
  auto b = bytes();
  if (b.second != 32) throw MalFormada("sha de " + std::to_string(b.second) + " bytes");
  Sha s;
  std::memcpy(s.data(), b.first, 32);
  return s;
}

std::vector<float> Lector::vec() {
  std::size_t n = u32();
  if (n > (n_ - i_) / 4) throw MalFormada("vec truncado");
  std::vector<float> v(n);
  for (auto& x : v) x = f32();
  return v;
}

void Lector::fin() const {
  if (i_ != n_) throw MalFormada("bytes sobrantes");
}

std::vector<uint8_t> codificar(uint8_t tipo, const std::vector<uint8_t>& carga) {
  if (carga.size() > kMaxCarga) throw std::invalid_argument("carga de más de 1 MiB");
  uint32_t n = static_cast<uint32_t>(carga.size() + 1);
  std::vector<uint8_t> t;
  t.reserve(carga.size() + 5);
  for (int s = 24; s >= 0; s -= 8) t.push_back(static_cast<uint8_t>(n >> s));
  t.push_back(tipo);
  t.insert(t.end(), carga.begin(), carga.end());
  return t;
}

}  // namespace aiw
