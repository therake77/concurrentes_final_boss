// camara-web: sirve la cámara web de una laptop como cámara IP para MainServer (D-28).
//
//   camara-web [--dispositivo /dev/video0 | 0] [--ancho 640] [--alto 480] [--fps 15] [--calidad 80]
//              [--puerto 8081] [--host 0.0.0.0] [--carpeta DIR] [--listar]
//
// URL para el CAMERA_ADD: http://<ip de la laptop>:8081/video (MJPEG) o /shot.jpg (instantánea). Al arrancar se
// imprime una línea «url: http://<ip>:<puerto>/video» por cada dirección IPv4 de la PC (no la 0.0.0.0 en que escucha,
// que no sirve para conectarse desde otra máquina).
//
// Hilos: el principal acepta conexiones (servidor.cpp); "captura" lee la cámara y publica cada frame en Ultimo
// (servidor.h); uno por cliente conectado. Si la cámara falla, captura la reabre cada 2 s sin cortar el servidor:
// los clientes de /video siguen conectados y reciben frames cuando la cámara vuelve.
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <thread>

#include "fuente.h"
#include "servidor.h"

namespace {

void uso() {
  std::printf(
      "uso: camara-web [--dispositivo /dev/videoN | índice] [--ancho 640] [--alto 480] [--fps 15]\n"
      "                [--calidad 80] [--puerto 8081] [--host 0.0.0.0] [--carpeta DIR] [--listar]\n"
      "  --dispositivo  Linux: /dev/video0 por omisión; Windows: índice de la cámara (0 por omisión)\n"
      "  --carpeta      sirve en bucle los JPEG de una carpeta en lugar de la cámara (pruebas)\n"
      "  --listar       muestra las cámaras del sistema y termina\n"
      "  --calidad      calidad JPEG en Windows y en Linux con cámaras sin MJPEG (el MJPEG sale tal cual)\n");
}

int entero(const char* nombre, const char* v, int min, int max) {
  char* fin = nullptr;
  long x = std::strtol(v, &fin, 10);
  if (*fin != '\0' || x < min || x > max) {
    std::fprintf(stderr, "%s debe ser un entero de %d a %d: «%s»\n", nombre, min, max, v);
    std::exit(2);
  }
  return static_cast<int>(x);
}

void capturar(OpcionesCamara op, std::string carpeta, Ultimo* ultimo) {
  std::string anterior;
  while (true) {
    std::string error;
    std::unique_ptr<Fuente> f = carpeta.empty() ? abrirCamara(op, error) : abrirCarpeta(carpeta, op.fps, error);
    if (!f) {
      if (error != anterior) std::fprintf(stderr, "camara-web: %s; reintento cada 2 s\n", error.c_str());
      anterior = error;
      ultimo->estado("sin cámara: " + error);
      std::this_thread::sleep_for(std::chrono::seconds(2));
      continue;
    }
    anterior.clear();
    std::printf("camara-web: capturando de %s\n", f->descripcion().c_str());
    std::fflush(stdout);
    ultimo->estado("capturando de " + f->descripcion());
    std::vector<unsigned char> jpeg;
    while (f->siguiente(jpeg, error)) {
      ultimo->publicar(std::make_shared<const std::vector<unsigned char>>(jpeg));
    }
    std::fprintf(stderr, "camara-web: %s; se reabre la cámara\n", error.c_str());
    ultimo->estado("reabriendo: " + error);
    std::this_thread::sleep_for(std::chrono::seconds(2));
  }
}

}  // namespace

int main(int argc, char** argv) {
  OpcionesCamara cam;
  OpcionesServidor srv;
  std::string carpeta;
  for (int i = 1; i < argc; ++i) {
    std::string a = argv[i];
    if (a == "--listar") {
      listarCamaras();
      return 0;
    }
    if (a == "--ayuda" || a == "-h" || a == "--help") {
      uso();
      return 0;
    }
    if (i + 1 >= argc) {
      std::fprintf(stderr, "falta el valor de %s\n", a.c_str());
      uso();
      return 2;
    }
    const char* v = argv[++i];
    if (a == "--dispositivo") cam.dispositivo = v;
    else if (a == "--ancho") cam.ancho = entero("--ancho", v, 16, 1920);
    else if (a == "--alto") cam.alto = entero("--alto", v, 16, 1080);
    else if (a == "--fps") cam.fps = entero("--fps", v, 1, 60);
    else if (a == "--calidad") cam.calidad = entero("--calidad", v, 10, 100);
    else if (a == "--puerto") srv.puerto = entero("--puerto", v, 0, 65535);
    else if (a == "--host") srv.host = v;
    else if (a == "--carpeta") carpeta = v;
    else {
      std::fprintf(stderr, "argumento desconocido: %s\n", a.c_str());
      uso();
      return 2;
    }
  }
  std::string error;
  if (!escuchar(srv, error)) {
    std::fprintf(stderr, "camara-web: %s\n", error.c_str());
    return 1;
  }
  std::printf("camara-web: escuchando en %s:%d  (/video MJPEG, /shot.jpg)\n", srv.host.c_str(), puertoEscuchado());
  // Una línea «url: …» por dirección de esta PC: la que se registra en el panel de administración (CAMERA_ADD).
  for (const auto& u : urlsCamara(srv.host, puertoEscuchado(), "/video")) std::printf("url: %s\n", u.c_str());
  std::fflush(stdout);
  Ultimo ultimo;
  std::thread(capturar, cam, carpeta, &ultimo).detach();
  servir(ultimo, srv);
  return 0;
}
