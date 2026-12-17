#include "servidor.h"

#include <cstdio>
#include <cstring>
#include <thread>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#include <iphlpapi.h>  // después de winsock2.h
#ifdef _MSC_VER
#pragma comment(lib, "ws2_32.lib")
#pragma comment(lib, "iphlpapi.lib")
#endif
using Socket = SOCKET;
const Socket kInvalido = INVALID_SOCKET;
static void cerrarSocket(Socket s) { closesocket(s); }
static const int kSinSenal = 0;
#else
#include <arpa/inet.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>
using Socket = int;
const Socket kInvalido = -1;
static void cerrarSocket(Socket s) { close(s); }
static const int kSinSenal = MSG_NOSIGNAL;  // un cliente que corta no debe matar al proceso con SIGPIPE
#endif

void Ultimo::publicar(Jpeg j) {
  {
    std::lock_guard<std::mutex> g(m_);
    jpeg_ = std::move(j);
    ++numero_;
  }
  cv_.notify_all();
}

Jpeg Ultimo::esperar(uint64_t& visto, std::chrono::milliseconds plazo) {
  std::unique_lock<std::mutex> g(m_);
  if (!cv_.wait_for(g, plazo, [&] { return numero_ > visto && jpeg_; })) return nullptr;
  visto = numero_;
  return jpeg_;
}

void Ultimo::estado(const std::string& texto) {
  std::lock_guard<std::mutex> g(m_);
  estado_ = texto;
}

std::string Ultimo::estado() {
  std::lock_guard<std::mutex> g(m_);
  return estado_;
}

uint64_t Ultimo::numero() {
  std::lock_guard<std::mutex> g(m_);
  return numero_;
}

namespace {

Socket escucha = kInvalido;
std::atomic<int> clientes{0};
std::atomic<bool> detenido{false};

bool enviarTodo(Socket s, const char* p, size_t n) {
  while (n > 0) {
    int k = send(s, p, static_cast<int>(n > (1 << 20) ? (1 << 20) : n), kSinSenal);
    if (k <= 0) return false;
    p += k;
    n -= static_cast<size_t>(k);
  }
  return true;
}

bool enviar(Socket s, const std::string& t) { return enviarTodo(s, t.data(), t.size()); }

void plazos(Socket s, int ms) {
#ifdef _WIN32
  DWORD v = static_cast<DWORD>(ms);
  setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, reinterpret_cast<const char*>(&v), sizeof v);
  setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, reinterpret_cast<const char*>(&v), sizeof v);
#else
  timeval tv{ms / 1000, (ms % 1000) * 1000};
  setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);
  setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof tv);
#endif
  int uno = 1;
  setsockopt(s, IPPROTO_TCP, TCP_NODELAY, reinterpret_cast<const char*>(&uno), sizeof uno);
}

void respuestaSimple(Socket s, const char* estado, const std::string& cuerpo) {
  enviar(s, std::string("HTTP/1.0 ") + estado + "\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: " +
                std::to_string(cuerpo.size()) + "\r\nConnection: close\r\n\r\n" + cuerpo);
}

const char* kFrontera = "frame";

void atender(Socket s, Ultimo* ultimo) {
  plazos(s, 5000);
  std::string cab;
  char buf[2048];
  while (cab.find("\r\n\r\n") == std::string::npos && cab.find("\n\n") == std::string::npos) {
    int k = recv(s, buf, sizeof buf, 0);
    if (k <= 0 || cab.size() > 16384) {
      cerrarSocket(s);
      --clientes;
      return;
    }
    cab.append(buf, static_cast<size_t>(k));
  }
  std::string metodo, ruta;
  if (!lineaPedido(cab, metodo, ruta)) {
    respuestaSimple(s, "400 Bad Request", "pedido inválido\n");
  } else if (metodo != "GET") {
    respuestaSimple(s, "405 Method Not Allowed", "solo GET\n");
  } else if (ruta == "/shot.jpg") {
    uint64_t visto = 0;
    Jpeg j = ultimo->esperar(visto, std::chrono::milliseconds(3000));
    if (!j) {
      respuestaSimple(s, "503 Service Unavailable", "sin frames: " + ultimo->estado() + "\n");
    } else {
      enviar(s, "HTTP/1.0 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: " + std::to_string(j->size()) +
                    "\r\nCache-Control: no-cache, no-store\r\nConnection: close\r\n\r\n");
      enviarTodo(s, reinterpret_cast<const char*>(j->data()), j->size());
    }
  } else if (ruta == "/video") {
    bool ok = enviar(s, std::string("HTTP/1.0 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=") +
                            kFrontera + "\r\nCache-Control: no-cache, no-store\r\nConnection: close\r\n\r\n");
    uint64_t visto = 0;
    while (ok && !detenido) {
      Jpeg j = ultimo->esperar(visto, std::chrono::milliseconds(1000));
      if (!j) continue;  // sin frames nuevos: se espera (el lector del otro lado tiene su propio plazo)
      ok = enviar(s, std::string("--") + kFrontera + "\r\nContent-Type: image/jpeg\r\nContent-Length: " +
                         std::to_string(j->size()) + "\r\n\r\n") &&
           enviarTodo(s, reinterpret_cast<const char*>(j->data()), j->size()) && enviar(s, "\r\n");
    }
  } else if (ruta == "/") {
    respuestaSimple(s, "200 OK",
                    "camara-web: " + ultimo->estado() + "\nframes: " + std::to_string(ultimo->numero()) +
                        "\nclientes: " + std::to_string(clientes.load()) + "\nrutas: /video (MJPEG), /shot.jpg\n");
  } else {
    respuestaSimple(s, "404 Not Found", "rutas: /video, /shot.jpg\n");
  }
  cerrarSocket(s);
  --clientes;
}

}  // namespace

bool lineaPedido(const std::string& cabecera, std::string& metodo, std::string& ruta) {
  size_t fin = cabecera.find_first_of("\r\n");
  std::string linea = cabecera.substr(0, fin);
  size_t a = linea.find(' ');
  if (a == std::string::npos || a == 0) return false;
  size_t b = linea.find(' ', a + 1);
  if (b == std::string::npos || b == a + 1) return false;
  if (linea.compare(b + 1, 5, "HTTP/") != 0) return false;
  metodo = linea.substr(0, a);
  ruta = linea.substr(a + 1, b - a - 1);
  size_t q = ruta.find_first_of("?#");
  if (q != std::string::npos) ruta.resize(q);
  return !ruta.empty() && ruta[0] == '/';
}

bool escuchar(const OpcionesServidor& op, std::string& error) {
#ifdef _WIN32
  WSADATA w;
  if (WSAStartup(MAKEWORD(2, 2), &w) != 0) {
    error = "WSAStartup falló";
    return false;
  }
#endif
  sockaddr_in dir{};
  dir.sin_family = AF_INET;
  dir.sin_port = htons(static_cast<unsigned short>(op.puerto));
  if (inet_pton(AF_INET, op.host.c_str(), &dir.sin_addr) != 1) {
    error = "--host debe ser una IPv4 (p. ej. 0.0.0.0): " + op.host;
    return false;
  }
  escucha = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
  if (escucha == kInvalido) {
    error = "no se pudo crear el socket";
    return false;
  }
#ifndef _WIN32
  int uno = 1;
  setsockopt(escucha, SOL_SOCKET, SO_REUSEADDR, &uno, sizeof uno);
#endif
  if (bind(escucha, reinterpret_cast<sockaddr*>(&dir), sizeof dir) != 0 || listen(escucha, 16) != 0) {
    error = "no se pudo escuchar en " + op.host + ":" + std::to_string(op.puerto) + " (¿puerto ocupado?)";
    cerrarSocket(escucha);
    escucha = kInvalido;
    return false;
  }
  return true;
}

int puertoEscuchado() {
  sockaddr_in dir{};
  socklen_t largo = sizeof dir;
  if (escucha == kInvalido || getsockname(escucha, reinterpret_cast<sockaddr*>(&dir), &largo) != 0) return -1;
  return ntohs(dir.sin_port);
}

void servir(Ultimo& ultimo, const OpcionesServidor& op) {
  while (!detenido) {
    sockaddr_in cli{};
    socklen_t largo = sizeof cli;
    Socket s = accept(escucha, reinterpret_cast<sockaddr*>(&cli), &largo);
    if (s == kInvalido) {
      if (detenido) break;
      std::this_thread::sleep_for(std::chrono::milliseconds(50));
      continue;
    }
    if (clientes.load() >= op.maxClientes) {
      plazos(s, 1000);
      respuestaSimple(s, "503 Service Unavailable", "demasiados clientes\n");
      cerrarSocket(s);
      continue;
    }
    ++clientes;
    std::thread(atender, s, &ultimo).detach();
  }
}

void detener() {
  detenido = true;
  if (escucha != kInvalido) {
#ifdef _WIN32
    shutdown(escucha, SD_BOTH);
#else
    shutdown(escucha, SHUT_RDWR);
#endif
    cerrarSocket(escucha);
    escucha = kInvalido;
  }
}

std::vector<std::string> direccionesLocales() {
  std::vector<std::string> salida;
  char texto[INET_ADDRSTRLEN];
#ifdef _WIN32
  ULONG tam = 16 * 1024;
  std::vector<unsigned char> buf(tam);
  const ULONG banderas = GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER;
  ULONG r = GetAdaptersAddresses(AF_INET, banderas, nullptr, reinterpret_cast<IP_ADAPTER_ADDRESSES*>(buf.data()), &tam);
  if (r == ERROR_BUFFER_OVERFLOW) {
    buf.resize(tam);
    r = GetAdaptersAddresses(AF_INET, banderas, nullptr, reinterpret_cast<IP_ADAPTER_ADDRESSES*>(buf.data()), &tam);
  }
  if (r != NO_ERROR) return salida;
  for (auto* a = reinterpret_cast<IP_ADAPTER_ADDRESSES*>(buf.data()); a != nullptr; a = a->Next) {
    if (a->OperStatus != IfOperStatusUp || a->IfType == IF_TYPE_SOFTWARE_LOOPBACK) continue;
    for (auto* u = a->FirstUnicastAddress; u != nullptr; u = u->Next) {
      auto* dir = reinterpret_cast<sockaddr_in*>(u->Address.lpSockaddr);
      if (dir->sin_family != AF_INET) continue;
      if (inet_ntop(AF_INET, &dir->sin_addr, texto, sizeof texto) != nullptr) salida.emplace_back(texto);
    }
  }
#else
  ifaddrs* lista = nullptr;
  if (getifaddrs(&lista) != 0) return salida;
  for (ifaddrs* i = lista; i != nullptr; i = i->ifa_next) {
    if (i->ifa_addr == nullptr || i->ifa_addr->sa_family != AF_INET) continue;
    if ((i->ifa_flags & IFF_UP) == 0 || (i->ifa_flags & IFF_LOOPBACK) != 0) continue;
    // Puentes virtuales de Docker y libvirt: otras PCs no los alcanzan.
    const std::string nombre = i->ifa_name ? i->ifa_name : "";
    bool virtual_ = false;
    for (const char* p : {"docker", "br-", "veth", "virbr"}) virtual_ = virtual_ || nombre.rfind(p, 0) == 0;
    if (virtual_) continue;
    auto* dir = reinterpret_cast<sockaddr_in*>(i->ifa_addr);
    if (inet_ntop(AF_INET, &dir->sin_addr, texto, sizeof texto) != nullptr) salida.emplace_back(texto);
  }
  freeifaddrs(lista);
#endif
  return salida;
}

std::vector<std::string> urlsCamara(const std::string& host, int puerto, const std::string& ruta) {
  std::vector<std::string> hosts;
  if (host.empty() || host == "0.0.0.0") {
    hosts = direccionesLocales();
    if (hosts.empty()) hosts.emplace_back("127.0.0.1");
  } else {
    hosts.push_back(host);
  }
  std::vector<std::string> urls;
  for (const auto& h : hosts) urls.push_back("http://" + h + ":" + std::to_string(puerto) + ruta);
  return urls;
}
