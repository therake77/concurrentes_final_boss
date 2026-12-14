#include "enchufe.hpp"

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#else
#include <arpa/inet.h>
#include <cerrno>
#include <cstring>
#include <fcntl.h>
#include <netdb.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>
#endif

#include <algorithm>

namespace aiw {

namespace {

#ifdef _WIN32
using Fd = SOCKET;
using Largo = int;
constexpr int kSinSenal = 0;
int ultimoError() { return WSAGetLastError(); }
bool interrumpido(int) { return false; }
std::string texto(int e) { return "error de Winsock " + std::to_string(e); }
void cerrarFd(Fd fd) { closesocket(fd); }
void cortar(Fd fd) { shutdown(fd, SD_BOTH); }
bool valido(Fd fd) { return fd != INVALID_SOCKET; }
void bloqueante(Fd fd, bool si) {
  u_long modo = si ? 0 : 1;
  ioctlsocket(fd, FIONBIO, &modo);
}
bool conexionEnCurso(int e) { return e == WSAEWOULDBLOCK; }
void plazo(Fd fd, int opcion, int ms) {
  DWORD v = static_cast<DWORD>(ms);
  setsockopt(fd, SOL_SOCKET, opcion, reinterpret_cast<const char*>(&v), sizeof v);
}
int esperarConexion(Fd fd, int ms) {
  WSAPOLLFD p{};
  p.fd = fd;
  p.events = POLLOUT;
  return WSAPoll(&p, 1, ms);
}
#else
using Fd = int;
using Largo = socklen_t;
#ifdef MSG_NOSIGNAL
constexpr int kSinSenal = MSG_NOSIGNAL;
#else
constexpr int kSinSenal = 0;
#endif
int ultimoError() { return errno; }
bool interrumpido(int e) { return e == EINTR; }
std::string texto(int e) { return std::strerror(e); }
void cerrarFd(Fd fd) { ::close(fd); }
void cortar(Fd fd) { ::shutdown(fd, SHUT_RDWR); }
bool valido(Fd fd) { return fd >= 0; }
void bloqueante(Fd fd, bool si) {
  int f = fcntl(fd, F_GETFL, 0);
  fcntl(fd, F_SETFL, si ? (f & ~O_NONBLOCK) : (f | O_NONBLOCK));
}
bool conexionEnCurso(int e) { return e == EINPROGRESS; }
void plazo(Fd fd, int opcion, int ms) {
  timeval v{};
  v.tv_sec = ms / 1000;
  v.tv_usec = (ms % 1000) * 1000;
  setsockopt(fd, SOL_SOCKET, opcion, &v, sizeof v);
}
int esperarConexion(Fd fd, int ms) {
  pollfd p{};
  p.fd = fd;
  p.events = POLLOUT;
  return ::poll(&p, 1, ms);
}
#endif

void opcion(Fd fd, int nivel, int cual, int v) {
  setsockopt(fd, nivel, cual, reinterpret_cast<const char*>(&v), sizeof v);
}

struct Direcciones {
  addrinfo* lista = nullptr;
  ~Direcciones() {
    if (lista) freeaddrinfo(lista);
  }
};

void resolver(const std::string& host, uint16_t puerto, bool escuchar, Direcciones& d) {
  addrinfo pista{};
  pista.ai_family = AF_INET;
  pista.ai_socktype = SOCK_STREAM;
  if (escuchar) pista.ai_flags = AI_PASSIVE;
  std::string p = std::to_string(puerto);
  if (getaddrinfo(host.empty() ? nullptr : host.c_str(), p.c_str(), &pista, &d.lista) != 0 || !d.lista) {
    throw ErrorRed("no se puede resolver " + host);
  }
}

}  // namespace

void iniciarRed() {
#ifdef _WIN32
  static const int r = [] {
    WSADATA w;
    return WSAStartup(MAKEWORD(2, 2), &w);
  }();
  if (r != 0) throw ErrorRed("WSAStartup falló: " + std::to_string(r));
#endif
}

Enchufe::~Enchufe() { cerrarFd(static_cast<Fd>(fd_)); }

void Enchufe::cerrar() {
  if (!cerrado_.exchange(true)) cortar(static_cast<Fd>(fd_));
}

std::unique_ptr<Enchufe> Enchufe::conectar(const std::string& host, uint16_t puerto, int plazoMs) {
  iniciarRed();
  Direcciones d;
  resolver(host, puerto, false, d);
  std::string motivo = "sin direcciones";
  for (addrinfo* a = d.lista; a; a = a->ai_next) {
    Fd fd = ::socket(a->ai_family, a->ai_socktype, a->ai_protocol);
    if (!valido(fd)) continue;
    std::unique_ptr<Enchufe> s(new Enchufe(static_cast<intptr_t>(fd)));
    bloqueante(fd, false);
    if (::connect(fd, a->ai_addr, static_cast<Largo>(a->ai_addrlen)) != 0) {
      int e = ultimoError();
      if (!conexionEnCurso(e)) {
        motivo = texto(e);
        continue;
      }
      if (esperarConexion(fd, plazoMs) <= 0) {
        motivo = "plazo vencido";
        continue;
      }
      int err = 0;
      Largo n = sizeof err;
      getsockopt(fd, SOL_SOCKET, SO_ERROR, reinterpret_cast<char*>(&err), &n);
      if (err != 0) {
        motivo = texto(err);
        continue;
      }
    }
    bloqueante(fd, true);
    opcion(fd, IPPROTO_TCP, TCP_NODELAY, 1);
    return s;
  }
  throw ErrorRed("no se puede conectar con " + host + ":" + std::to_string(puerto) + ": " + motivo);
}

void Enchufe::plazos(int lecturaMs, int escrituraMs) {
  plazo(static_cast<Fd>(fd_), SO_RCVTIMEO, lecturaMs);
  plazo(static_cast<Fd>(fd_), SO_SNDTIMEO, escrituraMs);
}

void Enchufe::leerTodo(uint8_t* p, std::size_t n) {
  while (n > 0) {
    auto r = ::recv(static_cast<Fd>(fd_), reinterpret_cast<char*>(p), static_cast<int>(std::min<std::size_t>(n, 1 << 20)), 0);
    if (r > 0) {
      p += r;
      n -= static_cast<std::size_t>(r);
      continue;
    }
    if (r == 0) throw ErrorRed("el otro extremo cerró la conexión");
    int e = ultimoError();
    if (interrumpido(e)) continue;
    throw ErrorRed("lectura: " + texto(e));
  }
}

void Enchufe::escribirTodo(const uint8_t* p, std::size_t n) {
  while (n > 0) {
    auto r = ::send(static_cast<Fd>(fd_), reinterpret_cast<const char*>(p),
                    static_cast<int>(std::min<std::size_t>(n, 1 << 20)), kSinSenal);
    if (r > 0) {
      p += r;
      n -= static_cast<std::size_t>(r);
      continue;
    }
    int e = ultimoError();
    if (r < 0 && interrumpido(e)) continue;
    throw ErrorRed("escritura: " + texto(e));
  }
}

Trama Enchufe::leerTrama() {
  uint8_t c[5];
  leerTodo(c, 5);
  uint32_t n = static_cast<uint32_t>(c[0]) << 24 | static_cast<uint32_t>(c[1]) << 16 |
               static_cast<uint32_t>(c[2]) << 8 | c[3];
  if (n == 0 || n > kMaxCarga + 1) throw ErrorRed("largo de trama inválido " + std::to_string(n));
  Trama t;
  t.tipo = c[4];
  t.carga.resize(n - 1);
  if (n > 1) leerTodo(t.carga.data(), n - 1);
  return t;
}

Escucha::Escucha(const std::string& host, uint16_t puerto) {
  iniciarRed();
  Direcciones d;
  resolver(host, puerto, true, d);
  Fd fd = ::socket(d.lista->ai_family, d.lista->ai_socktype, d.lista->ai_protocol);
  if (!valido(fd)) throw ErrorRed("socket: " + texto(ultimoError()));
#ifndef _WIN32
  opcion(fd, SOL_SOCKET, SO_REUSEADDR, 1);  // en Windows permitiría robar un puerto en uso
#endif
  sockaddr_in propia{};
  Largo n = sizeof propia;
  if (::bind(fd, d.lista->ai_addr, static_cast<Largo>(d.lista->ai_addrlen)) != 0 || ::listen(fd, 16) != 0 ||
      ::getsockname(fd, reinterpret_cast<sockaddr*>(&propia), &n) != 0) {
    std::string m = texto(ultimoError());
    cerrarFd(fd);
    throw ErrorRed("no se puede escuchar en " + host + ":" + std::to_string(puerto) + ": " + m);
  }
  fd_ = static_cast<intptr_t>(fd);
  puerto_ = ntohs(propia.sin_port);
}

Escucha::~Escucha() { cerrarFd(static_cast<Fd>(fd_)); }

std::unique_ptr<Enchufe> Escucha::aceptar() {
  while (true) {
    Fd fd = ::accept(static_cast<Fd>(fd_), nullptr, nullptr);
    if (valido(fd)) {
      opcion(fd, IPPROTO_TCP, TCP_NODELAY, 1);
      return std::unique_ptr<Enchufe>(new Enchufe(static_cast<intptr_t>(fd)));
    }
    int e = ultimoError();
    if (!interrumpido(e)) throw ErrorRed("accept: " + texto(e));
  }
}

}  // namespace aiw
