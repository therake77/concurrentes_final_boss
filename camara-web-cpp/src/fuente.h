// Fuentes de frames JPEG para camara-web (D-28).
//
// Una Fuente entrega JPEG completos, uno por llamada a siguiente(). Las implementaciones no son seguras entre
// hilos: solo las usa el hilo de captura de main.cpp.
#pragma once

#include <memory>
#include <string>
#include <vector>

struct OpcionesCamara {
  std::string dispositivo;  // Linux: /dev/videoN; Windows: índice 0, 1, … (en el orden de --listar)
  int ancho = 640;
  int alto = 480;
  int fps = 15;
  int calidad = 80;  // Windows (WIC) y, en Linux, cámaras sin MJPEG (YUYV comprimido aquí); el MJPEG no se recomprime
};

class Fuente {
 public:
  virtual ~Fuente() = default;
  // Deja en jpeg el siguiente frame. false si falló (error explica por qué); el llamador reabre la fuente.
  virtual bool siguiente(std::vector<unsigned char>& jpeg, std::string& error) = 0;
  virtual std::string descripcion() const = 0;
};

// Cámara del sistema: V4L2 en Linux (fuente_v4l2.cpp), Media Foundation + WIC en Windows (fuente_mf.cpp).
std::unique_ptr<Fuente> abrirCamara(const OpcionesCamara& op, std::string& error);
// Imprime las cámaras que ve el sistema.
void listarCamaras();
// Los *.jpg / *.jpeg de una carpeta, en orden de nombre y en bucle, a fps por segundo (pruebas sin cámara).
std::unique_ptr<Fuente> abrirCarpeta(const std::string& carpeta, int fps, std::string& error);
