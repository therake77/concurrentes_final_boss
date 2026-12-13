// Paralelismo con hilos dentro de un AIWorker (D-8: "dentro de un worker, paralelismo con hilos").
//
// Hilos que se crean: paraleloRango() crea (hilos - 1) std::thread por llamada; el hilo que llama ejecuta el
// último rango. Todos se unen (join) antes de volver, así que ningún hilo sobrevive a la llamada.
// Candados: ninguno. Cada rango escribe solo en su propia porción de la salida; las entradas son de solo
// lectura durante la llamada. Las excepciones de cualquier hilo se propagan al que llama.
// Es el mismo patrón forEachRange de open-ai-cubes/nodo-cpp/nodo.cpp y de MatOps.parallel en Java.
#pragma once

#include <exception>
#include <thread>
#include <vector>

namespace aiw {

template <class F>
void paraleloRango(int n, int hilos, F&& f) {
  if (n <= 0) return;
  if (hilos > n) hilos = n;
  if (hilos <= 1) {
    f(0, n);
    return;
  }
  std::vector<std::thread> trabajadores;
  trabajadores.reserve(static_cast<std::size_t>(hilos - 1));
  std::vector<std::exception_ptr> errores(static_cast<std::size_t>(hilos));
  for (int t = 0; t < hilos; t++) {
    int ini = static_cast<int>(static_cast<long long>(t) * n / hilos);
    int fin = static_cast<int>(static_cast<long long>(t + 1) * n / hilos);
    auto tarea = [&f, &errores, t, ini, fin]() {
      try {
        f(ini, fin);
      } catch (...) {
        errores[static_cast<std::size_t>(t)] = std::current_exception();
      }
    };
    if (t == hilos - 1) {
      tarea();
    } else {
      try {
        trabajadores.emplace_back(tarea);
      } catch (...) {
        tarea();  // no se pudo crear el hilo: se ejecuta en el que llama
      }
    }
  }
  for (auto& th : trabajadores) th.join();
  for (auto& e : errores) {
    if (e) std::rethrow_exception(e);
  }
}

}  // namespace aiw
