// Pruebas de camara-web sin cámara: tablas de Huffman, pedido HTTP, último frame y el servidor completo con la
// fuente de carpeta (en un puerto libre de 127.0.0.1).
//
// Hilos: el de prueba, el servidor (servir) y el de captura; se cortan al final con detener().
#include <atomic>
#include <chrono>
#include <ctime>
#include <memory>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <string>
#include <thread>
#include <vector>

#include "../src/fuente.h"
#include "../src/jpeg.h"
#include "../src/servidor.h"

#ifdef _WIN32
#include <winsock2.h>
#include <ws2tcpip.h>
using Sock = SOCKET;
#else
#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>
#define closesocket close
using Sock = int;
#endif

namespace {

int pasaron = 0, fallaron = 0;

#define CHECK(c)                                                       \
  do {                                                                 \
    if (!(c)) {                                                        \
      std::printf("  FALLA %s:%d: %s\n", __FILE__, __LINE__, #c);      \
      ok = false;                                                      \
    }                                                                  \
  } while (0)

void prueba(const char* nombre, bool (*f)()) {
  bool r = f();
  std::printf("  %s %s\n", r ? "ok  " : "FALLA", nombre);
  (r ? pasaron : fallaron)++;
}

using Bytes = std::vector<unsigned char>;

// JPEG sintético (no decodificable, pero con la estructura de segmentos): SOI, APP0, DQT corto, SOF0, SOS, datos, EOI.
Bytes jpegSinDht() {
  return {0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x04, 'A', 'V', 0xFF, 0xDB, 0x00, 0x03, 0x00, 0xFF, 0xC0, 0x00, 0x02,
          0xFF, 0xDA, 0x00, 0x02, 0x12, 0x34, 0xFF, 0x00, 0x56, 0xFF, 0xD9};
}

bool huffmanSeInserta() {
  bool ok = true;
  Bytes j = jpegSinDht();
  size_t antes = j.size();
  CHECK(completarTablasHuffman(j));
  CHECK(j.size() == antes + 420);
  // DHT justo antes del SOS (posición 17 del original)
  CHECK(j[17] == 0xFF && j[18] == 0xC4 && j[19] == 0x01 && j[20] == 0xA2);
  CHECK(j[17 + 420] == 0xFF && j[18 + 420] == 0xDA);
  // Primeras tablas: DC luminancia (00, 0 1 5 1 1 1 1 1 1 0 …) y su último valor 0x0B
  CHECK(j[21] == 0x00 && j[23] == 0x01 && j[24] == 0x05);
  CHECK(j[21 + 17 + 11] == 0x0B);
  // Con tablas, no se toca
  Bytes k = j;
  CHECK(completarTablasHuffman(k));
  CHECK(k == j);
  return ok;
}

bool noJpegSeRechaza() {
  bool ok = true;
  Bytes a = {0x89, 'P', 'N', 'G'};
  CHECK(!completarTablasHuffman(a));
  Bytes b = {0xFF, 0xD8, 0xFF, 0xE0, 0x00};  // segmento cortado
  CHECK(!completarTablasHuffman(b));
  Bytes c = {0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x02, 0xFF, 0xD9};  // sin SOS
  CHECK(!completarTablasHuffman(c));
  return ok;
}

bool rellenoTrasEoi() {
  bool ok = true;
  Bytes j = jpegSinDht();
  size_t largo = j.size();
  j.resize(largo + 100, 0);
  recortarTrasEoi(j);
  CHECK(j.size() == largo);
  return ok;
}

// YUYV sintético de ancho×alto con relleno al final de cada fila (stride > 2·ancho, como dan algunas cámaras).
std::vector<unsigned char> yuyvDePrueba(int ancho, int alto, int stride) {
  std::vector<unsigned char> f(static_cast<size_t>(stride) * alto, 0xEE);
  for (int y = 0; y < alto; ++y)
    for (int x = 0; x < ancho; ++x) {
      unsigned char* p = &f[static_cast<size_t>(y) * stride + 2 * x];
      p[0] = static_cast<unsigned char>(((x / 8 + y / 8) % 2) ? 40 + x : 220 - y);  // tablero con degradado
      p[1] = static_cast<unsigned char>(x % 2 == 0 ? 90 + y : 160 - x / 2);            // U en pares, V en impares
    }
  return f;
}

bool codificadorYuyv() {
  bool ok = true;
  const int w = 50, h = 21, stride = 2 * w + 6;  // ni múltiplos de 16 ni de 8: ejercita el relleno de bordes
  auto f = yuyvDePrueba(w, h, stride);
  auto j = codificarYuyv(f.data(), w, h, stride, 80);
  CHECK(j.size() > 600);
  CHECK(j.size() >= 4 && j[0] == 0xFF && j[1] == 0xD8 && j[j.size() - 2] == 0xFF && j[j.size() - 1] == 0xD9);
  // SOF0 con el alto y el ancho, y 3 componentes con Y 2×1 (4:2:2).
  bool sof = false;
  size_t sos = 0;
  for (size_t i = 2; i + 13 < j.size() && sos == 0; ++i) {
    if (j[i] != 0xFF) continue;
    if (j[i + 1] == 0xC0) {
      sof = j[i + 4] == 8 && ((j[i + 5] << 8) | j[i + 6]) == h && ((j[i + 7] << 8) | j[i + 8]) == w && j[i + 9] == 3 &&
            j[i + 11] == 0x21 && j[i + 14] == 0x11 && j[i + 17] == 0x11;
    }
    if (j[i + 1] == 0xDA) sos = i + 2 + ((j[i + 2] << 8) | j[i + 3]);
  }
  CHECK(sof);
  CHECK(sos > 0);
  // En los datos comprimidos, todo FF va seguido de 00 (relleno de bytes); el único marcador es el EOI final.
  bool relleno = true;
  for (size_t i = sos; i + 2 < j.size(); ++i)
    if (j[i] == 0xFF && j[i + 1] != 0x00) relleno = false;
  CHECK(relleno);
  auto conTablas = j;
  CHECK(completarTablasHuffman(conTablas) && conTablas == j);  // ya trae DHT: no se toca
  CHECK(codificarYuyv(f.data(), w, h, stride, 80) == j);       // determinista
  CHECK(codificarYuyv(f.data(), w, h, stride, 20).size() < j.size());
  CHECK(codificarYuyv(f.data(), w, h, stride, 100).size() > j.size());
  CHECK(codificarYuyv(nullptr, w, h, stride, 80).empty());
  CHECK(codificarYuyv(f.data(), w - 1, h, stride, 80).empty());  // ancho impar
  CHECK(codificarYuyv(f.data(), w, h, 2 * w - 2, 80).empty());   // stride corto
  CHECK(codificarYuyv(f.data(), w, 0, stride, 80).empty());
  // Un frame de 640×480 se comprime bien por debajo del período de 15 fps.
  auto grande = yuyvDePrueba(640, 480, 1280);
  auto t0 = std::chrono::steady_clock::now();
  auto jg = codificarYuyv(grande.data(), 640, 480, 1280, 80);
  auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
  std::printf("       640x480 calidad 80: %zu bytes en %lld ms\n", jg.size(), static_cast<long long>(ms));
  CHECK(!jg.empty() && ms < 66);
  return ok;
}

bool lineaDePedido() {
  bool ok = true;
  std::string m, r;
  CHECK(lineaPedido("GET /video HTTP/1.1\r\nHost: x\r\n\r\n", m, r) && m == "GET" && r == "/video");
  CHECK(lineaPedido("GET /shot.jpg?t=123 HTTP/1.0\r\n\r\n", m, r) && r == "/shot.jpg");
  CHECK(!lineaPedido("GET /video\r\n\r\n", m, r));
  CHECK(!lineaPedido("hola\r\n\r\n", m, r));
  CHECK(!lineaPedido("GET video HTTP/1.1\r\n\r\n", m, r));
  return ok;
}

bool urlsDeLaCamara() {
  bool ok = true;
  auto fija = urlsCamara("192.168.50.21", 8081, "/video");
  CHECK(fija.size() == 1 && fija[0] == "http://192.168.50.21:8081/video");
  // Con 0.0.0.0: una URL por dirección de la PC, nunca 0.0.0.0 ni loopback (salvo que no haya otra).
  auto todas = urlsCamara("0.0.0.0", 9000, "/shot.jpg");
  auto locales = direccionesLocales();
  CHECK(todas.size() == (locales.empty() ? 1u : locales.size()));
  for (const auto& u : todas) {
    CHECK(u.rfind("http://", 0) == 0 && u.find(":9000/shot.jpg") != std::string::npos);
    CHECK(u.find("0.0.0.0") == std::string::npos);
  }
  for (const auto& d : locales) CHECK(d.rfind("127.", 0) != 0);
  return ok;
}

bool ultimoFrame() {
  bool ok = true;
  Ultimo u;
  uint64_t visto = 0;
  CHECK(u.esperar(visto, std::chrono::milliseconds(20)) == nullptr);
  u.publicar(std::make_shared<const Bytes>(Bytes{1}));
  u.publicar(std::make_shared<const Bytes>(Bytes{2}));
  Jpeg j = u.esperar(visto, std::chrono::milliseconds(20));
  CHECK(j && (*j)[0] == 2 && visto == 2);  // un cliente lento se salta los intermedios
  CHECK(u.esperar(visto, std::chrono::milliseconds(20)) == nullptr);
  std::thread t([&] {
    std::this_thread::sleep_for(std::chrono::milliseconds(30));
    u.publicar(std::make_shared<const Bytes>(Bytes{3}));
  });
  j = u.esperar(visto, std::chrono::milliseconds(2000));
  t.join();
  CHECK(j && (*j)[0] == 3);
  return ok;
}

// Cliente HTTP mínimo: envía el pedido y lee hasta tener al menos `minimo` bytes o que se cierre la conexión.
std::string pedir(int puerto, const std::string& ruta, size_t minimo) {
  Sock s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
  sockaddr_in d{};
  d.sin_family = AF_INET;
  d.sin_port = htons(static_cast<unsigned short>(puerto));
  inet_pton(AF_INET, "127.0.0.1", &d.sin_addr);
  if (connect(s, reinterpret_cast<sockaddr*>(&d), sizeof d) != 0) return "";
  std::string p = "GET " + ruta + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n";
  send(s, p.data(), static_cast<int>(p.size()), 0);
  std::string r;
  char buf[4096];
  while (r.size() < minimo) {
    int k = recv(s, buf, sizeof buf, 0);
    if (k <= 0) break;
    r.append(buf, static_cast<size_t>(k));
  }
  closesocket(s);
  return r;
}

size_t contar(const std::string& s, const std::string& t) {
  size_t n = 0;
  for (size_t i = s.find(t); i != std::string::npos; i = s.find(t, i + 1)) ++n;
  return n;
}

bool servidorConCarpeta() {
  bool ok = true;
  namespace fs = std::filesystem;
  fs::path dir = fs::temp_directory_path() / ("camara-web-prueba-" + std::to_string(std::time(nullptr)));
  fs::create_directories(dir);
  for (int i = 0; i < 2; ++i) {
    Bytes j = jpegSinDht();
    j[7] = static_cast<unsigned char>('0' + i);  // dos frames distintos: APP0 "A0" y "A1"
    std::ofstream(dir / ("f" + std::to_string(i) + ".jpg"), std::ios::binary)
        .write(reinterpret_cast<const char*>(j.data()), static_cast<std::streamsize>(j.size()));
  }
  std::ofstream(dir / "leeme.txt") << "no es imagen";
  std::string error;
  auto fuente = abrirCarpeta(dir.string(), 50, error);
  CHECK(fuente != nullptr);
  if (!fuente) return false;
  CHECK(fuente->descripcion().find("2 JPEG") != std::string::npos);

  OpcionesServidor op;
  op.host = "127.0.0.1";
  op.puerto = 0;
  CHECK(escuchar(op, error));
  int puerto = puertoEscuchado();
  CHECK(puerto > 0);
  Ultimo u;
  std::thread srv([&] { servir(u, op); });
  std::atomic<bool> fin{false};
  std::thread cap([&] {
    Bytes j;
    std::string e;
    while (!fin && fuente->siguiente(j, e)) u.publicar(std::make_shared<const Bytes>(j));
  });

  std::string shot = pedir(puerto, "/shot.jpg", 1 << 20);
  CHECK(shot.rfind("HTTP/1.0 200 OK\r\n", 0) == 0);
  CHECK(shot.find("Content-Type: image/jpeg") != std::string::npos);
  CHECK(shot.find("Content-Length: 448\r\n") != std::string::npos);  // 28 + 420 de las tablas
  size_t cuerpo = shot.find("\r\n\r\n");
  CHECK(cuerpo != std::string::npos && shot.size() - cuerpo - 4 == 448);
  CHECK(static_cast<unsigned char>(shot[cuerpo + 4]) == 0xFF && static_cast<unsigned char>(shot[cuerpo + 5]) == 0xD8);

  std::string video = pedir(puerto, "/video", 4 * 520);
  CHECK(video.find("Content-Type: multipart/x-mixed-replace; boundary=frame") != std::string::npos);
  CHECK(contar(video, "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: 448\r\n\r\n") >= 3);
  CHECK(video.find("A0") != std::string::npos && video.find("A1") != std::string::npos);  // rota los dos

  CHECK(pedir(puerto, "/otra", 1 << 20).rfind("HTTP/1.0 404", 0) == 0);
  CHECK(pedir(puerto, "/", 1 << 20).find("rutas: /video") != std::string::npos);

  fin = true;
  detener();
  srv.join();
  cap.join();
  fs::remove_all(dir);
  return ok;
}

}  // namespace

int main() {
#ifdef _WIN32
  WSADATA w;
  WSAStartup(MAKEWORD(2, 2), &w);
#endif
  std::printf("pruebas de camara-web\n");
  prueba("se insertan las tablas de Huffman estándar antes del SOS", huffmanSeInserta);
  prueba("lo que no es JPEG se rechaza", noJpegSeRechaza);
  prueba("se recorta el relleno tras EOI", rellenoTrasEoi);
  prueba("codificador JPEG de YUYV: estructura, relleno de bytes, calidad y argumentos", codificadorYuyv);
  prueba("línea de pedido HTTP", lineaDePedido);
  prueba("URL de la cámara: una por dirección de la PC con 0.0.0.0", urlsDeLaCamara);
  prueba("último frame: espera y salto de intermedios", ultimoFrame);
  prueba("servidor con la fuente de carpeta: /shot.jpg, /video, 404", servidorConCarpeta);
  std::printf("camara-web: %d pasaron, %d fallaron\n", pasaron, fallaron);
  return fallaron == 0 ? 0 : 1;
}
