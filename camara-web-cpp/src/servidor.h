// Servidor HTTP mínimo sobre sockets nativos (POSIX o Winsock), escrito a mano (AGENTS.md: sin bibliotecas).
//
//   GET /video     multipart/x-mixed-replace (MJPEG): cada parte es el último frame capturado
//   GET /shot.jpg  image/jpeg con el último frame (instantánea, como las cámaras del profesor, D-28)
//   GET /          texto con el estado
//
// Hilos: el que llama a servir() acepta conexiones; cada conexión tiene su hilo (a lo más maxClientes). El
// último frame vive en Ultimo, protegido por su mutex; los hilos de conexión esperan frames nuevos con su
// variable de condición. Un cliente lento no frena a los demás: cuando termina de enviar, toma el más reciente y
// se salta los intermedios.
#pragma once

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

using Jpeg = std::shared_ptr<const std::vector<unsigned char>>;

// Último frame capturado. Lo escribe el hilo de captura y lo leen los de conexión.
class Ultimo {
 public:
  void publicar(Jpeg j);
  // Espera un frame con número > visto, hasta plazo. Devuelve nullptr si no llegó; si llegó, actualiza visto.
  Jpeg esperar(uint64_t& visto, std::chrono::milliseconds plazo);
  void estado(const std::string& texto);
  std::string estado();
  uint64_t numero();

 private:
  std::mutex m_;
  std::condition_variable cv_;
  Jpeg jpeg_;
  uint64_t numero_ = 0;
  std::string estado_ = "arrancando";
};

struct OpcionesServidor {
  std::string host = "0.0.0.0";
  int puerto = 8081;
  int maxClientes = 16;
};

// Abre el puerto. Devuelve false con el motivo si no se pudo.
bool escuchar(const OpcionesServidor& op, std::string& error);
// Puerto en que quedó escuchando (útil con puerto 0 en las pruebas).
int puertoEscuchado();
// Atiende conexiones hasta que detener() lo corte. Bloquea.
void servir(Ultimo& ultimo, const OpcionesServidor& op);
void detener();

// Direcciones IPv4 de esta máquina con las que otras PCs pueden alcanzarla (interfaces activas, sin la de
// loopback ni, en Linux, los puentes virtuales docker*, br-*, veth* y virbr*), para imprimir la URL de la cámara.
// Linux: getifaddrs; Windows: GetAdaptersAddresses. Vacía si no hay.
std::vector<std::string> direccionesLocales();

// URLs de la cámara para el CAMERA_ADD: con host 0.0.0.0 (o vacío), una por dirección de direccionesLocales() (o
// 127.0.0.1 si no hay ninguna); con otro host, solo ese. ruta es "/video" o "/shot.jpg".
std::vector<std::string> urlsCamara(const std::string& host, int puerto, const std::string& ruta);

// Partes del pedido HTTP, para las pruebas: método y ruta sin la consulta (?…). false si la línea no es válida.
bool lineaPedido(const std::string& cabecera, std::string& metodo, std::string& ruta);
