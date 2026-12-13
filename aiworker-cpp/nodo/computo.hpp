// Cálculo de una tarea del AIWorker: embeddings (inferencia) y gradientes (entrenamiento) sobre un CUBW v2.
//
// Hilos: se reparten las muestras (paraleloRango, red/hilos.hpp). Cada hilo usa su propia réplica del modelo, con
// los parámetros compartidos de solo lectura. Si hay menos muestras que hilos, los que sobran se usan dentro de
// cada imagen (Ops con más de un hilo). Candados: ninguno; un ModeloCargado no cambia después de construirse.
#pragma once

#include <cstdint>
#include <memory>
#include <vector>

#include "../red/modelo.hpp"
#include "../red/pesos.hpp"

namespace aiw {

class ModeloCargado {
 public:
  // Lanza std::invalid_argument si el archivo no es un CUBW v2 válido o las capas no encajan entre sí.
  ModeloCargado(const uint8_t* datos, std::size_t n, bool comprobar = true);
  ModeloCargado(const ModeloCargado&) = delete;
  ModeloCargado& operator=(const ModeloCargado&) = delete;

  const CabeceraCubw2& cabecera() const { return cab_; }
  const Modelo& modelo() const { return *modelo_; }
  std::size_t bytesEntrada() const;
  std::size_t numParametros() const;

 private:
  Ops ops_{1};
  CabeceraCubw2 cab_;
  std::unique_ptr<Modelo> modelo_;
};

// Un vector por recorte, en orden, normalizado a longitud 1 si la cabecera lo pide.
std::vector<std::vector<float>> embeddings(const ModeloCargado& m, const std::vector<const uint8_t*>& recortes, int hilos);

struct Muestra {
  uint32_t etiqueta;
  const uint8_t* pixeles;
};

struct Gradiente {
  std::vector<uint8_t> datos;  // f32 big-endian, en el orden de interfaces.md §7.3; suma, no promedio
  double sumaPerdida = 0;
  uint32_t aciertos = 0;
};

Gradiente gradiente(const ModeloCargado& m, const std::vector<Muestra>& muestras, int hilos);

}  // namespace aiw
