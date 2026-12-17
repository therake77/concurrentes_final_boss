#include "jpeg.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace {

// Segmento DHT con las 4 tablas estándar (ITU T.81, anexo K.3): DC y AC de luminancia y de crominancia.
const unsigned char kDht[] = {
    0xFF, 0xC4, 0x01, 0xA2,
    // DC luminancia (clase 0, id 0)
    0x00, 0x00, 0x01, 0x05, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x0B,
    // AC luminancia (clase 1, id 0)
    0x10, 0x00, 0x02, 0x01, 0x03, 0x03, 0x02, 0x04, 0x03, 0x05, 0x05, 0x04, 0x04, 0x00, 0x00, 0x01, 0x7D,
    0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07,
    0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xA1, 0x08, 0x23, 0x42, 0xB1, 0xC1, 0x15, 0x52, 0xD1, 0xF0,
    0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0A, 0x16, 0x17, 0x18, 0x19, 0x1A, 0x25, 0x26, 0x27, 0x28,
    0x29, 0x2A, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49,
    0x4A, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5A, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
    0x6A, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7A, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89,
    0x8A, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9A, 0xA2, 0xA3, 0xA4, 0xA5, 0xA6, 0xA7,
    0xA8, 0xA9, 0xAA, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xC2, 0xC3, 0xC4, 0xC5,
    0xC6, 0xC7, 0xC8, 0xC9, 0xCA, 0xD2, 0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8, 0xD9, 0xDA, 0xE1, 0xE2,
    0xE3, 0xE4, 0xE5, 0xE6, 0xE7, 0xE8, 0xE9, 0xEA, 0xF1, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6, 0xF7, 0xF8,
    0xF9, 0xFA,
    // DC crominancia (clase 0, id 1)
    0x01, 0x00, 0x03, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00,
    0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x0B,
    // AC crominancia (clase 1, id 1)
    0x11, 0x00, 0x02, 0x01, 0x02, 0x04, 0x04, 0x03, 0x04, 0x07, 0x05, 0x04, 0x04, 0x00, 0x01, 0x02, 0x77,
    0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71,
    0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91, 0xA1, 0xB1, 0xC1, 0x09, 0x23, 0x33, 0x52, 0xF0,
    0x15, 0x62, 0x72, 0xD1, 0x0A, 0x16, 0x24, 0x34, 0xE1, 0x25, 0xF1, 0x17, 0x18, 0x19, 0x1A, 0x26,
    0x27, 0x28, 0x29, 0x2A, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48,
    0x49, 0x4A, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5A, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68,
    0x69, 0x6A, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7A, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87,
    0x88, 0x89, 0x8A, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9A, 0xA2, 0xA3, 0xA4, 0xA5,
    0xA6, 0xA7, 0xA8, 0xA9, 0xAA, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xC2, 0xC3,
    0xC4, 0xC5, 0xC6, 0xC7, 0xC8, 0xC9, 0xCA, 0xD2, 0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8, 0xD9, 0xDA,
    0xE2, 0xE3, 0xE4, 0xE5, 0xE6, 0xE7, 0xE8, 0xE9, 0xEA, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6, 0xF7, 0xF8,
    0xF9, 0xFA,
};

static_assert(sizeof(kDht) == 2 + 0x01A2, "el segmento DHT estándar mide 420 bytes");

// Marcadores sin longitud: TEM y RSTn (y SOI/EOI, que no aparecen dentro de la cabecera).
bool sinLongitud(unsigned char m) { return m == 0x01 || (m >= 0xD0 && m <= 0xD9); }

// ------------------------------------------------------------------ codificador baseline

// Tablas de cuantización del anexo K.1 (calidad 50), en orden natural (fila por fila).
const int kQLum[64] = {16, 11, 10, 16, 24,  40,  51,  61,  12, 12, 14, 19, 26,  58,  60,  55,
                       14, 13, 16, 24, 40,  57,  69,  56,  14, 17, 22, 29, 51,  87,  80,  62,
                       18, 22, 37, 56, 68,  109, 103, 77,  24, 35, 55, 64, 81,  104, 113, 92,
                       49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99};
const int kQCrom[64] = {17, 18, 24, 47, 99, 99, 99, 99, 18, 21, 26, 66, 99, 99, 99, 99, 24, 26, 56, 99, 99, 99,
                        99, 99, 47, 66, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
                        99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99};

// Posición natural de cada coeficiente en orden zigzag.
const int kZigzag[64] = {0,  1,  8,  16, 9,  2,  3,  10, 17, 24, 32, 25, 18, 11, 4,  5,  12, 19, 26, 33, 40, 48,
                         41, 34, 27, 20, 13, 6,  7,  14, 21, 28, 35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23,
                         30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63};

struct Huffman {
  uint16_t codigo[256] = {};
  uint8_t largo[256] = {};
};

// Construye los códigos canónicos (anexo C) de las 4 tablas a partir del mismo segmento kDht que se escribe en el
// archivo, así no pueden diferir. Orden en kDht: DC lum, AC lum, DC crom, AC crom.
struct TablasHuffman {
  Huffman t[4];
  TablasHuffman() {
    std::size_t i = 4;
    for (int k = 0; k < 4; ++k) {
      ++i;  // clase e id
      const unsigned char* bits = &kDht[i];
      i += 16;
      unsigned codigo = 0;
      for (int l = 1; l <= 16; ++l) {
        for (int n = 0; n < bits[l - 1]; ++n) {
          unsigned char v = kDht[i++];
          t[k].codigo[v] = static_cast<uint16_t>(codigo++);
          t[k].largo[v] = static_cast<uint8_t>(l);
        }
        codigo <<= 1;
      }
    }
  }
};

const TablasHuffman& tablas() {
  static const TablasHuffman t;  // inicialización segura entre hilos (C++11)
  return t;
}

// Coseno de la DCT 8×8: kCos[u][x] = C(u)/2 · cos((2x+1)uπ/16).
struct TablaCos {
  float c[8][8];
  TablaCos() {
    const double pi = 3.14159265358979323846;
    for (int u = 0; u < 8; ++u)
      for (int x = 0; x < 8; ++x)
        c[u][x] = static_cast<float>((u == 0 ? std::sqrt(0.5) : 1.0) / 2.0 * std::cos((2 * x + 1) * u * pi / 16));
  }
};

const TablaCos& cosenos() {
  static const TablaCos t;
  return t;
}

class Bits {
 public:
  explicit Bits(std::vector<unsigned char>& out) : out_(out) {}
  void poner(unsigned valor, int n) {
    acum_ = (acum_ << n) | (valor & ((1u << n) - 1));
    cuantos_ += n;
    while (cuantos_ >= 8) {
      unsigned char b = static_cast<unsigned char>(acum_ >> (cuantos_ - 8));
      out_.push_back(b);
      if (b == 0xFF) out_.push_back(0x00);  // relleno de bytes (F.1.2.3)
      cuantos_ -= 8;
    }
    acum_ &= (1u << cuantos_) - 1;
  }
  void cerrar() {
    if (cuantos_ > 0) poner(0x7F, 8 - cuantos_);  // completa con unos
  }

 private:
  std::vector<unsigned char>& out_;
  uint32_t acum_ = 0;
  int cuantos_ = 0;
};

int categoria(int v) {
  int a = v < 0 ? -v : v, n = 0;
  while (a) {
    ++n;
    a >>= 1;
  }
  return n;
}

// DCT, cuantización y codificación de un bloque 8×8 (muestras ya desplazadas a -128..127).
void bloque(const float muestras[64], const float divisores[64], int& dcPrevio, const Huffman& dc, const Huffman& ac,
            Bits& bits) {
  const auto& c = cosenos().c;
  float filas[64];
  for (int y = 0; y < 8; ++y)
    for (int u = 0; u < 8; ++u) {
      float s = 0;
      for (int x = 0; x < 8; ++x) s += c[u][x] * muestras[y * 8 + x];
      filas[y * 8 + u] = s;
    }
  int q[64];
  for (int v = 0; v < 8; ++v)
    for (int u = 0; u < 8; ++u) {
      float s = 0;
      for (int y = 0; y < 8; ++y) s += c[v][y] * filas[y * 8 + u];
      q[v * 8 + u] = static_cast<int>(std::lround(s / divisores[v * 8 + u]));
    }
  int diff = q[0] - dcPrevio;
  dcPrevio = q[0];
  int cat = categoria(diff);
  bits.poner(dc.codigo[cat], dc.largo[cat]);
  if (cat) bits.poner(static_cast<unsigned>(diff < 0 ? diff - 1 : diff), cat);
  int ceros = 0;
  for (int k = 1; k < 64; ++k) {
    int v = q[kZigzag[k]];
    if (v == 0) {
      ++ceros;
      continue;
    }
    while (ceros >= 16) {
      bits.poner(ac.codigo[0xF0], ac.largo[0xF0]);  // ZRL
      ceros -= 16;
    }
    int cv = categoria(v);
    int simbolo = (ceros << 4) | cv;
    bits.poner(ac.codigo[simbolo], ac.largo[simbolo]);
    bits.poner(static_cast<unsigned>(v < 0 ? v - 1 : v), cv);
    ceros = 0;
  }
  if (ceros > 0) bits.poner(ac.codigo[0x00], ac.largo[0x00]);  // EOB
}

void u16(std::vector<unsigned char>& o, int v) {
  o.push_back(static_cast<unsigned char>(v >> 8));
  o.push_back(static_cast<unsigned char>(v & 0xFF));
}

}  // namespace

std::vector<unsigned char> codificarYuyv(const unsigned char* yuyv, int ancho, int alto, int stride, int calidad) {
  std::vector<unsigned char> o;
  if (yuyv == nullptr || ancho < 2 || alto < 1 || ancho % 2 != 0 || ancho > 65535 || alto > 65535 ||
      stride < 2 * ancho) {
    return o;
  }
  calidad = std::clamp(calidad, 1, 100);
  const int escala = calidad < 50 ? 5000 / calidad : 200 - 2 * calidad;  // fórmula de libjpeg
  int qLum[64], qCrom[64];
  float dLum[64], dCrom[64];
  for (int i = 0; i < 64; ++i) {
    qLum[i] = std::clamp((kQLum[i] * escala + 50) / 100, 1, 255);
    qCrom[i] = std::clamp((kQCrom[i] * escala + 50) / 100, 1, 255);
    dLum[i] = static_cast<float>(qLum[i]);
    dCrom[i] = static_cast<float>(qCrom[i]);
  }

  o.reserve(static_cast<std::size_t>(ancho) * alto / 4 + 1024);
  o.insert(o.end(), {0xFF, 0xD8});  // SOI
  o.insert(o.end(), {0xFF, 0xE0, 0x00, 0x10, 'J', 'F', 'I', 'F', 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01,
                     0x00, 0x00});  // APP0 JFIF 1.1, sin miniatura
  o.insert(o.end(), {0xFF, 0xDB});  // DQT: las dos tablas, 8 bits, en zigzag
  u16(o, 2 + 2 * 65);
  o.push_back(0x00);
  for (int k = 0; k < 64; ++k) o.push_back(static_cast<unsigned char>(qLum[kZigzag[k]]));
  o.push_back(0x01);
  for (int k = 0; k < 64; ++k) o.push_back(static_cast<unsigned char>(qCrom[kZigzag[k]]));
  o.insert(o.end(), {0xFF, 0xC0});  // SOF0: 8 bits, 3 componentes; Y 2×1 (4:2:2), Cb y Cr 1×1
  u16(o, 17);
  o.push_back(8);
  u16(o, alto);
  u16(o, ancho);
  o.insert(o.end(), {3, 1, 0x21, 0, 2, 0x11, 1, 3, 0x11, 1});
  o.insert(o.end(), kDht, kDht + sizeof(kDht));
  o.insert(o.end(), {0xFF, 0xDA, 0x00, 0x0C, 3, 1, 0x00, 2, 0x11, 3, 0x11, 0, 63, 0});  // SOS

  const auto& h = tablas().t;
  Bits bits(o);
  int dcY = 0, dcCb = 0, dcCr = 0;
  const int anchoCrom = ancho / 2;
  float y0[64], y1[64], cb[64], cr[64];
  for (int my = 0; my < (alto + 7) / 8; ++my) {
    for (int mx = 0; mx < (ancho + 15) / 16; ++mx) {
      // Fuera del borde se repite la última fila o columna (así el relleno no mete bordes falsos).
      for (int fy = 0; fy < 8; ++fy) {
        const unsigned char* fila = yuyv + static_cast<std::size_t>(std::min(my * 8 + fy, alto - 1)) * stride;
        for (int fx = 0; fx < 8; ++fx) {
          int xa = std::min(mx * 16 + fx, ancho - 1), xb = std::min(mx * 16 + 8 + fx, ancho - 1);
          int xc = std::min(mx * 8 + fx, anchoCrom - 1);
          y0[fy * 8 + fx] = fila[2 * xa] - 128.0f;
          y1[fy * 8 + fx] = fila[2 * xb] - 128.0f;
          cb[fy * 8 + fx] = fila[4 * xc + 1] - 128.0f;
          cr[fy * 8 + fx] = fila[4 * xc + 3] - 128.0f;
        }
      }
      bloque(y0, dLum, dcY, h[0], h[1], bits);
      bloque(y1, dLum, dcY, h[0], h[1], bits);
      bloque(cb, dCrom, dcCb, h[2], h[3], bits);
      bloque(cr, dCrom, dcCr, h[2], h[3], bits);
    }
  }
  bits.cerrar();
  o.insert(o.end(), {0xFF, 0xD9});  // EOI
  return o;
}

bool completarTablasHuffman(std::vector<unsigned char>& jpeg) {
  if (jpeg.size() < 4 || jpeg[0] != 0xFF || jpeg[1] != 0xD8) return false;
  std::size_t i = 2;
  while (i + 1 < jpeg.size()) {
    if (jpeg[i] != 0xFF) return false;
    unsigned char m = jpeg[i + 1];
    if (m == 0xFF) {  // relleno entre segmentos
      ++i;
      continue;
    }
    if (m == 0xC4) return true;  // ya trae tablas
    if (m == 0xDA) {             // SOS sin DHT antes: se insertan las estándar
      jpeg.insert(jpeg.begin() + static_cast<std::ptrdiff_t>(i), kDht, kDht + sizeof(kDht));
      return true;
    }
    if (sinLongitud(m)) {
      i += 2;
      continue;
    }
    if (i + 3 >= jpeg.size()) return false;
    std::size_t largo = (static_cast<std::size_t>(jpeg[i + 2]) << 8) | jpeg[i + 3];
    if (largo < 2) return false;
    i += 2 + largo;
  }
  return false;  // no llegó a ningún SOS
}

void recortarTrasEoi(std::vector<unsigned char>& jpeg) {
  for (std::size_t i = jpeg.size(); i >= 2; --i) {
    if (jpeg[i - 2] == 0xFF && jpeg[i - 1] == 0xD9) {
      jpeg.resize(i);
      return;
    }
  }
}
