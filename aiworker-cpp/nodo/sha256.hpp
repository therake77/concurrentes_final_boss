// SHA-256 (FIPS 180-4) escrito a mano: C++ no lo trae en su biblioteca estándar. Sin estado global ni hilos.
#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>

namespace aiw {

using Sha = std::array<uint8_t, 32>;

Sha sha256(const uint8_t* datos, std::size_t n);
std::string hex(const Sha& s);

}  // namespace aiw
