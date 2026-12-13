// Fuente de prueba: los JPEG de una carpeta en bucle, a un ritmo fijo. Sirve para probar el servidor y el
// módulo de cámaras de MainServer en una PC sin cámara web.
#include <algorithm>
#include <cctype>
#include <memory>
#include <chrono>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <string>
#include <thread>
#include <vector>

#include "fuente.h"
#include "jpeg.h"

namespace {

namespace fs = std::filesystem;

class FuenteCarpeta : public Fuente {
 public:
  FuenteCarpeta(std::string carpeta, std::vector<std::vector<unsigned char>> frames, int fps)
      : carpeta_(std::move(carpeta)), frames_(std::move(frames)), periodo_(std::chrono::microseconds(1000000 / fps)) {}

  bool siguiente(std::vector<unsigned char>& jpeg, std::string&) override {
    auto ahora = std::chrono::steady_clock::now();
    if (proximo_ > ahora) std::this_thread::sleep_until(proximo_);
    proximo_ = std::max(proximo_, ahora) + periodo_;
    jpeg = frames_[i_];
    i_ = (i_ + 1) % frames_.size();
    return true;
  }

  std::string descripcion() const override {
    return "carpeta " + carpeta_ + " (" + std::to_string(frames_.size()) + " JPEG en bucle)";
  }

 private:
  std::string carpeta_;
  std::vector<std::vector<unsigned char>> frames_;
  std::chrono::steady_clock::duration periodo_;
  std::chrono::steady_clock::time_point proximo_{};
  size_t i_ = 0;
};

}  // namespace

std::unique_ptr<Fuente> abrirCarpeta(const std::string& carpeta, int fps, std::string& error) {
  std::error_code ec;
  std::vector<fs::path> rutas;
  for (const auto& e : fs::directory_iterator(fs::u8path(carpeta), ec)) {
    std::string ext = e.path().extension().string();
    std::transform(ext.begin(), ext.end(), ext.begin(), [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    if (e.is_regular_file() && (ext == ".jpg" || ext == ".jpeg")) rutas.push_back(e.path());
  }
  if (ec) {
    error = carpeta + ": " + ec.message();
    return nullptr;
  }
  std::sort(rutas.begin(), rutas.end());
  std::vector<std::vector<unsigned char>> frames;
  size_t total = 0;
  for (const auto& r : rutas) {
    std::ifstream in(r, std::ios::binary);
    std::vector<unsigned char> datos((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    if (!completarTablasHuffman(datos)) continue;  // no es un JPEG
    total += datos.size();
    if (total > 256u * 1024 * 1024) {
      error = carpeta + ": más de 256 MB de JPEG";
      return nullptr;
    }
    frames.push_back(std::move(datos));
  }
  if (frames.empty()) {
    error = carpeta + ": no hay archivos .jpg válidos";
    return nullptr;
  }
  return std::make_unique<FuenteCarpeta>(carpeta, std::move(frames), fps > 0 ? fps : 15);
}
