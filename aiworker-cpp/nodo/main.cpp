// AIWorker (interfaces.md §4): calcula embeddings y gradientes para los AIController.
//
//   aiworker --controlador host:puerto [--controlador host:puerto] [--id pc2-w1] [--hilos n] [--credito 2]

#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <thread>

#include "trabajador.hpp"

#ifdef _WIN32
#include <winsock2.h>
#else
#include <unistd.h>
#endif

namespace {

const char* kUso =
    "uso: aiworker --controlador host:puerto [--controlador host:puerto] [--id <pc>-w<n>] [--hilos n] [--credito n]\n"
    "  --controlador  puerto para workers de un AIController (7602); repetir para el segundo\n"
    "  --id           nombre del worker; por omisión <nombre de la PC>-w1. Debe ser único\n"
    "  --hilos        hilos de cálculo; por omisión, todos los núcleos. 1 = secuencial\n"
    "  --credito      tareas en vuelo que acepta de cada controller (2)\n";

[[noreturn]] void fallar(const std::string& m) {
  std::fprintf(stderr, "aiworker: %s\n%s", m.c_str(), kUso);
  std::exit(2);
}

int entero(const std::string& clave, const std::string& v, int min, int max) {
  char* fin = nullptr;
  long n = std::strtol(v.c_str(), &fin, 10);
  if (v.empty() || *fin != '\0' || n < min || n > max) {
    fallar(clave + " debe ser un entero de " + std::to_string(min) + " a " + std::to_string(max) + ": " + v);
  }
  return static_cast<int>(n);
}

}  // namespace

int main(int argc, char** argv) {
  aiw::OpcionesTrabajador o;
  o.hilos = static_cast<int>(std::max(1u, std::thread::hardware_concurrency()));
  for (int i = 1; i < argc; i++) {
    std::string k = argv[i];
    if (k == "--ayuda" || k == "-h" || k == "--help") {
      std::fputs(kUso, stdout);
      return 0;
    }
    if (i + 1 >= argc) fallar("falta el valor de " + k);
    std::string v = argv[++i];
    if (k == "--controlador") {
      std::size_t p = v.rfind(':');
      if (p == std::string::npos || p == 0) fallar("--controlador debe ser host:puerto: " + v);
      o.controladores.push_back({v.substr(0, p), static_cast<uint16_t>(entero(k, v.substr(p + 1), 1, 65535))});
    } else if (k == "--id") {
      if (v.empty() || v.size() > 64) fallar("--id debe medir de 1 a 64 bytes");
      o.id = v;
    } else if (k == "--hilos") {
      o.hilos = entero(k, v, 1, 1024);
    } else if (k == "--credito") {
      o.credito = entero(k, v, 1, 64);
    } else {
      fallar("opción desconocida: " + k);
    }
  }
  if (o.controladores.empty()) fallar("falta --controlador");
  try {
    aiw::iniciarRed();
    if (o.id.empty()) {
      char nombre[256] = {0};
      if (gethostname(nombre, sizeof nombre - 1) != 0 || nombre[0] == '\0') fallar("no se pudo leer el nombre de la PC: usar --id");
      o.id = std::string(nombre) + "-w1";
    }
    aiw::Trabajador t(o);
    t.iniciar();
    t.esperar();
  } catch (const std::exception& e) {
    std::fprintf(stderr, "aiworker: %s\n", e.what());
    return 1;
  }
  return 0;
}
