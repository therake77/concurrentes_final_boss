// Pruebas de la red del AIWorker (sin bibliotecas de pruebas).
//
// Uso: pruebas_red [carpetaModelo] [archivoGradGolden]
//   carpetaModelo     contiene pesos.bin y golden.bin de open-ai-cubes (por defecto ../open-ai-cubes/modelo)
//   archivoGradGolden el que escribe herramientas/GenGradGolden.java (por defecto build/grad-golden.bin)
// Si un archivo de referencia no existe, esa prueba se informa como OMITIDA (no como aprobada).
// Código de salida distinto de cero si alguna prueba falla.

#include <cmath>
#include <cstdio>
#include <fstream>
#include <functional>
#include <iterator>
#include <stdexcept>
#include <string>
#include <vector>

#include "../red/modelo.hpp"
#include "../red/pesos.hpp"

using namespace aiw;

namespace {

int fallas = 0;
int aprobadas = 0;
int omitidas = 0;

struct Fallo : std::runtime_error {
  using std::runtime_error::runtime_error;
};

void exigir(bool cond, const std::string& msg) {
  if (!cond) throw Fallo(msg);
}

// |a − b| ≤ tolAbs + tolRel·max(|a|,|b|)
void cerca(double a, double b, double tolAbs, double tolRel, const std::string& msg) {
  double dif = std::fabs(a - b);
  double lim = tolAbs + tolRel * std::fmax(std::fabs(a), std::fabs(b));
  if (!(dif <= lim)) {
    throw Fallo(msg + ": " + std::to_string(a) + " vs " + std::to_string(b) + " (diferencia " + std::to_string(dif) +
                ")");
  }
}

void correr(const char* nombre, const std::function<void()>& f) {
  try {
    f();
    std::printf("PASS     %s\n", nombre);
    aprobadas++;
  } catch (const Fallo& e) {
    std::printf("FAIL     %s: %s\n", nombre, e.what());
    fallas++;
  } catch (const std::exception& e) {
    std::printf("FAIL     %s: excepción: %s\n", nombre, e.what());
    fallas++;
  }
}

void omitir(const char* nombre, const std::string& motivo) {
  std::printf("OMITIDA  %s: %s\n", nombre, motivo.c_str());
  omitidas++;
}

bool leerArchivo(const std::string& ruta, std::vector<uint8_t>& out) {
  std::ifstream f(ruta, std::ios::binary);
  if (!f) return false;
  out.assign(std::istreambuf_iterator<char>(f), std::istreambuf_iterator<char>());
  return true;
}

#ifdef AIW_DOBLE
constexpr double kEps = 1e-5, kTolAbs = 1e-6, kTolRel = 1e-5;
#else
constexpr double kEps = 1e-2, kTolAbs = 2e-3, kTolRel = 2e-2;
#endif

// L = Σ coef[i]·salida[i]
double objetivo(Capa& capa, const Matriz& x, const std::vector<double>& coef) {
  Matriz s = capa.adelante(x);
  double suma = 0.0;
  for (std::size_t i = 0; i < coef.size(); i++) suma += coef[i] * s.d[i];
  return suma;
}

void dfParametros(Capa& capa, Matriz& param, const std::vector<double>& analitico, const Matriz& x,
                  const std::vector<double>& coef, const std::string& nombre) {
  for (std::size_t i = 0; i < param.size(); i++) {
    real orig = param.d[i];
    param.d[i] = static_cast<real>(orig + kEps);
    double mas = objetivo(capa, x, coef);
    param.d[i] = static_cast<real>(orig - kEps);
    double menos = objetivo(capa, x, coef);
    param.d[i] = orig;
    double numerico = (mas - menos) / (2.0 * kEps);
    cerca(analitico[i], numerico, kTolAbs, kTolRel, nombre + "[" + std::to_string(i) + "]");
  }
}

void dfEntrada(Capa& capa, Matriz x, const std::vector<double>& analitico, const std::vector<double>& coef,
               const std::string& nombre) {
  for (std::size_t i = 0; i < x.size(); i++) {
    real orig = x.d[i];
    x.d[i] = static_cast<real>(orig + kEps);
    double mas = objetivo(capa, x, coef);
    x.d[i] = static_cast<real>(orig - kEps);
    double menos = objetivo(capa, x, coef);
    x.d[i] = orig;
    double numerico = (mas - menos) / (2.0 * kEps);
    cerca(analitico[i], numerico, kTolAbs, kTolRel, nombre + "[" + std::to_string(i) + "]");
  }
}

std::vector<double> aDouble(const Matriz& m) { return std::vector<double>(m.d.begin(), m.d.end()); }

Matriz desdeDoubles(const std::vector<double>& v, int f, int c) {
  std::vector<real> r(v.begin(), v.end());
  return Matriz(std::move(r), f, c);
}

// ---------- Pruebas ----------

void pruebaRandomJava() {
  // Valores de java.util.Random(42).nextDouble() (primeros dos), y Model.subSeed(0) con semilla 1234
  // reproducidos con la misma aritmética que Java.
  RandomJava r(42);
  cerca(r.nextDouble(), 0.7275636800328681, 0, 1e-15, "Random(42) primer nextDouble");
  cerca(r.nextDouble(), 0.6832234717598454, 0, 1e-15, "Random(42) segundo nextDouble");
}

void pruebaAcumulacion() {
  Ops ops(1);
  Lineal capa(3, 2, Activacion::TANH, ops);
  capa.iniciar(7);
  std::vector<std::vector<double>> entradas = {{1.0, 2.0, 3.0}, {-1.0, 0.5, 2.0}, {0.3, -0.7, 1.1}};
  std::vector<std::vector<double>> grads = {{1.0, -1.0}, {0.5, 0.25}, {2.0, -3.0}};
  capa.ceroGrad();
  std::vector<double> sumaW(6, 0.0), sumaB(2, 0.0);
  for (std::size_t s = 0; s < entradas.size(); s++) {
    capa.adelante(desdeDoubles(entradas[s], 1, 3));
    capa.atras(desdeDoubles(grads[s], 1, 2));
    for (std::size_t i = 0; i < 6; i++) sumaW[i] += capa.ultimoGradPesos()->d[i];
    for (std::size_t i = 0; i < 2; i++) sumaB[i] += capa.ultimoGradSesgos()->d[i];
    capa.acumularGrad();
  }
  for (std::size_t i = 0; i < 6; i++) cerca(capa.gradPesos()->d[i], sumaW[i], 1e-6, 1e-6, "acumulador de pesos");
  for (std::size_t i = 0; i < 2; i++) cerca(capa.gradSesgos()->d[i], sumaB[i], 1e-6, 1e-6, "acumulador de sesgos");
  capa.ceroGrad();
  for (real v : capa.gradPesos()->d) exigir(v == 0, "ceroGrad deja los pesos en cero");
  for (real v : capa.gradSesgos()->d) exigir(v == 0, "ceroGrad deja los sesgos en cero");
}

void pruebaDfLineal() {
  Ops ops(1);
  Lineal capa(4, 3, Activacion::SIGMOID, ops);
  capa.iniciar(99);
  std::vector<double> coef = {0.5, -1.2, 2.0};
  Matriz x = desdeDoubles({0.3, -0.4, 0.8, 1.1}, 1, 4);
  capa.adelante(x);
  Matriz dx = capa.atras(desdeDoubles(coef, 1, 3));
  auto dW = aDouble(*capa.ultimoGradPesos());
  auto dB = aDouble(*capa.ultimoGradSesgos());
  dfParametros(capa, *capa.pesos(), dW, x, coef, "dW lineal");
  dfParametros(capa, *capa.sesgos(), dB, x, coef, "db lineal");
  dfEntrada(capa, x, aDouble(dx), coef, "dx lineal");
}

void pruebaDfConv() {
  Ops ops(1);
  Conv capa(2, 4, 4, 3, 3, 1, 1, Activacion::TANH, ops);
  capa.iniciar(123);
  std::vector<double> coef(48);
  for (std::size_t i = 0; i < coef.size(); i++) coef[i] = std::sin(i + 1.0) * 1.3;
  std::vector<double> xv(32);
  for (std::size_t i = 0; i < xv.size(); i++) xv[i] = std::cos(i * 0.7) * 0.9;
  Matriz x = desdeDoubles(xv, 2, 16);
  capa.adelante(x);
  Matriz dx = capa.atras(desdeDoubles(coef, 3, 16));
  auto dK = aDouble(*capa.ultimoGradPesos());
  auto dB = aDouble(*capa.ultimoGradSesgos());
  dfParametros(capa, *capa.pesos(), dK, x, coef, "dKernel conv");
  dfParametros(capa, *capa.sesgos(), dB, x, coef, "dSesgo conv");
  dfEntrada(capa, x, aDouble(dx), coef, "dx conv");
}

void pruebaDfConvPaso2() {
  // Paso 2 y sin relleno: cubre la aritmética de índices que el caso anterior no toca.
  Ops ops(1);
  Conv capa(1, 5, 5, 2, 3, 2, 0, Activacion::SIGMOID, ops);
  capa.iniciar(5);
  std::vector<double> coef(8);
  for (std::size_t i = 0; i < coef.size(); i++) coef[i] = std::cos(i * 1.1);
  std::vector<double> xv(25);
  for (std::size_t i = 0; i < xv.size(); i++) xv[i] = std::sin(i * 0.37);
  Matriz x = desdeDoubles(xv, 1, 25);
  capa.adelante(x);
  Matriz dx = capa.atras(desdeDoubles(coef, 2, 4));
  dfParametros(capa, *capa.pesos(), aDouble(*capa.ultimoGradPesos()), x, coef, "dKernel conv paso 2");
  dfEntrada(capa, x, aDouble(dx), coef, "dx conv paso 2");
}

void pruebaMaxPool() {
  MaxPool capa(1, 4, 4, 2, 2);
  Matriz x = desdeDoubles({1, 2, 5, 3,  //
                           4, 0, 1, 1,  //
                           7, 8, 2, 9,  //
                           6, 5, 3, 4},
                          1, 16);
  Matriz s = capa.adelante(x);
  std::vector<double> esperado = {4, 5, 8, 9};
  for (int i = 0; i < 4; i++) cerca(s.d[i], esperado[i], 0, 0, "salida maxpool");
  Matriz g = capa.atras(desdeDoubles({1, 2, 3, 4}, 1, 4));
  std::vector<double> gEsp = {0, 0, 2, 0, 1, 0, 0, 0, 0, 3, 0, 4, 0, 0, 0, 0};
  for (int i = 0; i < 16; i++) cerca(g.d[i], gEsp[i], 0, 0, "gradiente maxpool");
}

std::unique_ptr<Modelo> redChica(const Ops& ops, int32_t semilla) {
  std::unique_ptr<Modelo> m(new Modelo(semilla));
  m->agregar(std::unique_ptr<Capa>(new Conv(1, 8, 8, 4, 3, 1, 1, Activacion::RELU, ops)));
  m->agregar(std::unique_ptr<Capa>(new MaxPool(4, 8, 8, 2, 2)));
  m->agregar(std::unique_ptr<Capa>(new Aplanar()));
  m->agregar(std::unique_ptr<Capa>(new Lineal(64, 5, Activacion::LINEAL, ops)));
  return m;
}

Matriz entradaChica(int semilla) {
  std::vector<double> v(64);
  for (std::size_t i = 0; i < v.size(); i++) v[i] = std::sin(i * 0.31 + semilla) * 0.8;
  return desdeDoubles(v, 1, 64);
}

void pruebaDfModelo() {
  // Gradiente de la pérdida softmax+entropía cruzada respecto de la entrada, extremo a extremo.
  Ops ops(1);
  auto m = redChica(ops, 77);
  Matriz x = entradaChica(1);
  const int objetivo = 3;
  Matriz logits = m->adelante(x);
  Matriz dx = m->atras(perdida::grad(logits, objetivo));
  for (std::size_t i = 0; i < x.size(); i++) {
    Matriz xp = x, xm = x;
    xp.d[i] = static_cast<real>(xp.d[i] + kEps);
    xm.d[i] = static_cast<real>(xm.d[i] - kEps);
    double num = (perdida::entropiaCruzada(m->adelante(xp), objetivo) -
                  perdida::entropiaCruzada(m->adelante(xm), objetivo)) /
                 (2.0 * kEps);
    cerca(dx.d[i], num, kTolAbs, kTolRel, "dPérdida/dx[" + std::to_string(i) + "]");
  }
}

void pruebaHilosIguales() {
  // Con 1 y con 4 hilos el resultado debe ser idéntico bit a bit (cada hilo suma en el mismo orden).
  Ops uno(1), cuatro(4);
  Conv a(3, 32, 32, 16, 3, 1, 1, Activacion::RELU, uno);
  a.iniciar(11);
  auto b = a.replica(cuatro);
  std::vector<double> xv(3 * 32 * 32);
  for (std::size_t i = 0; i < xv.size(); i++) xv[i] = std::sin(i * 0.013);
  Matriz x = desdeDoubles(xv, 3, 1024);
  Matriz sa = a.adelante(x), sb = b->adelante(x);
  exigir(sa.d == sb.d, "adelante con 1 y 4 hilos difiere");
  Matriz g(16, 1024);
  for (std::size_t i = 0; i < g.size(); i++) g.d[i] = static_cast<real>(std::cos(i * 0.007));
  Matriz da = a.atras(g), db = b->atras(g);
  exigir(da.d == db.d, "atras (dx) con 1 y 4 hilos difiere");
  exigir(a.ultimoGradPesos()->d == b->ultimoGradPesos()->d, "atras (dW) con 1 y 4 hilos difiere");
}

void pruebaReplicaComparteParametros() {
  Ops ops(1);
  auto m = redChica(ops, 3);
  Modelo r = m->replica(ops);
  exigir(m->capas()[0]->pesos() == r.capas()[0]->pesos(), "la réplica no comparte los pesos");
  exigir(m->capas()[0]->gradPesos() != r.capas()[0]->gradPesos(), "la réplica comparte el acumulador");
}

void pruebaCubwIdaVuelta() {
  Ops ops(1);
  auto m = redChica(ops, 9);
  auto bytes = escribirCubw1(*m);
  Modelo leido = LectorCubw1().leer(bytes.data(), bytes.size(), ops);
  exigir(leido.capas().size() == m->capas().size(), "número de capas");
  Matriz x = entradaChica(2);
  Matriz a = m->adelante(x), b = leido.adelante(x);
  for (std::size_t i = 0; i < a.size(); i++) cerca(a.d[i], b.d[i], 1e-5, 1e-5, "logits tras ida y vuelta");
  exigir(escribirCubw1(leido) == bytes, "reescribir da los mismos bytes");
  // Archivo truncado: debe rechazarse, no leerse a medias.
  bool rechazado = false;
  try {
    LectorCubw1().leer(bytes.data(), bytes.size() - 3, ops);
  } catch (const std::invalid_argument&) {
    rechazado = true;
  }
  exigir(rechazado, "un CUBW truncado debe rechazarse");
}

// Ejemplo de interfaces.md §7.4: entrada 1×2×2, FLATTEN y LINEAR 4→2 (activación LINEAR), identidad en las dos
// primeras entradas, capaSalida 1.
const char* kCubw2Ejemplo = "4355425700000002000000020000000100000002000000020000000000000001000000010000000200000002000000000000000300000004000000023f80000000000000000000003f800000000000000000000000000000000000000000000000000000";

std::vector<uint8_t> bytesDeHex(const std::string& h) {
  std::vector<uint8_t> v;
  for (std::size_t i = 0; i + 1 < h.size(); i += 2) v.push_back(static_cast<uint8_t>(std::stoi(h.substr(i, 2), nullptr, 16)));
  return v;
}

void pruebaCubw2Ejemplo() {
  Ops ops(1);
  std::vector<uint8_t> bytes = bytesDeHex(kCubw2Ejemplo);
  CabeceraCubw2 c;
  Modelo m = LectorCubw2().leer(bytes.data(), bytes.size(), ops, c);
  exigir(c.tipoModelo == 2 && c.canales == 1 && c.alto == 2 && c.ancho == 2, "cabecera: tipo y forma");
  exigir(c.normalizacion == 0 && c.salidaNormalizada == 1 && c.capaSalida == 1, "cabecera: normalización y salida");
  exigir(m.capas().size() == 2, "dos capas");
  Matriz x(std::vector<real>{real(0.25), real(-0.5), real(3), real(7)}, 1, 4);
  Matriz y = m.adelante(x);
  exigir(y.size() == 2, "dos salidas");
  cerca(y.d[0], 0.25, 1e-6, 1e-6, "salida 0");
  cerca(y.d[1], -0.5, 1e-6, 1e-6, "salida 1");
  exigir(escribirCubw2(m, c) == bytes, "reescribir da los mismos bytes");
  bool rechazado = false;
  try {
    LectorCubw1().leer(bytes.data(), bytes.size(), ops);
  } catch (const std::invalid_argument&) {
    rechazado = true;
  }
  exigir(rechazado, "el lector v1 rechaza un v2");
  CabeceraCubw2 det;
  det.tipoModelo = 1;
  det.alto = det.ancho = 24;
  det.capaSalida = 1;
  std::vector<uint8_t> d = escribirCubw2(m, det);
  CabeceraCubw2 leida;
  LectorCubw2().leer(d.data(), d.size(), ops, leida);
  exigir(leida.tipoModelo == 1 && leida.caraMinPx == 40.0f && leida.factorEscala == 1.25f && leida.nmsIoU == 0.3f,
         "cabecera del detector ida y vuelta");
}

void pruebaGoldenAdelante(const std::string& carpeta) {
  std::vector<uint8_t> pesos, golden;
  if (!leerArchivo(carpeta + "/pesos.bin", pesos) || !leerArchivo(carpeta + "/golden.bin", golden)) {
    omitir("golden adelante (open-ai-cubes)", "no se encontró " + carpeta + "/pesos.bin o golden.bin");
    return;
  }
  correr("golden adelante (open-ai-cubes)", [&]() {
    Ops ops(4);
    Modelo m = LectorCubw1().leer(pesos.data(), pesos.size(), ops);
    LectorBE in(golden.data(), golden.size());
    uint8_t magia[4];
    in.bytes(magia, 4);
    exigir(std::string(reinterpret_cast<char*>(magia), 4) == "CUBG", "golden: magia");
    exigir(in.i32() == 1, "golden: versión");
    int32_t casos = in.i32();
    exigir(casos > 0, "golden sin casos");
    double difMax = 0.0;
    for (int32_t c = 0; c < casos; c++) {
      in.i32();  // índice
      in.i32();  // etiqueta
      Matriz x(3, 1024);
      for (auto& v : x.d) v = static_cast<real>(in.f32());
      std::vector<double> esperado(10);
      for (auto& v : esperado) v = in.f32();
      Matriz logits = m.adelante(x);
      int top = 0;
      for (int i = 1; i < 10; i++) {
        if (esperado[i] > esperado[top]) top = i;
      }
      exigir(perdida::argmax(logits) == top, "top-1 distinto en el caso " + std::to_string(c));
      for (int i = 0; i < 10; i++) difMax = std::fmax(difMax, std::fabs(logits.d[i] - esperado[i]));
    }
    std::printf("         casos=%d  diferencia máxima=%.2e\n", casos, difMax);
    exigir(difMax < 1e-3, "diferencia máxima ≥ 1e-3");
  });
}

// Formato escrito por herramientas/GenGradGolden.java ("CUBD"):
//   "CUBD" | i32 versión=1 | i32 nPesos | bytes CUBW | i32 canales | i32 alto | i32 ancho | i32 nMuestras
//   | por muestra: f32 entrada[canales·alto·ancho], i32 objetivo
//   | f64 pérdidaTotal | i32 nMatrices | por matriz: i32 n, f64[n]   (gradPesos, gradSesgos de cada capa
//     con parámetros, en orden, acumulados sobre las muestras)
//   | i32 n, f64[n]  gradiente respecto de la entrada de la última muestra
void pruebaGoldenGradientes(const std::string& ruta) {
  std::vector<uint8_t> datos;
  if (!leerArchivo(ruta, datos)) {
    omitir("golden gradientes (Java)", "no se encontró " + ruta + " (generarlo con herramientas/GenGradGolden.java)");
    return;
  }
  correr("golden gradientes (Java)", [&]() {
    LectorBE in(datos.data(), datos.size());
    uint8_t magia[4];
    in.bytes(magia, 4);
    exigir(std::string(reinterpret_cast<char*>(magia), 4) == "CUBD", "magia CUBD");
    exigir(in.i32() == 1, "versión CUBD");
    int32_t nPesos = in.i32();
    exigir(nPesos > 0 && static_cast<std::size_t>(nPesos) <= in.restantes(), "tamaño de pesos");
    std::vector<uint8_t> pesos(static_cast<std::size_t>(nPesos));
    in.bytes(pesos.data(), pesos.size());
    Ops ops(2);
    Modelo m = LectorCubw1().leer(pesos.data(), pesos.size(), ops);
    int32_t canales = in.i32(), alto = in.i32(), ancho = in.i32(), muestras = in.i32();
    exigir(canales > 0 && alto > 0 && ancho > 0 && muestras > 0, "forma de entrada");
    m.ceroGrad();
    double perdidaTotal = 0.0;
    Matriz dxUltima;
    for (int32_t s = 0; s < muestras; s++) {
      Matriz x(canales, alto * ancho);
      for (auto& v : x.d) v = static_cast<real>(in.f32());
      int32_t obj = in.i32();
      Matriz logits = m.adelante(x);
      perdidaTotal += perdida::entropiaCruzada(logits, obj);
      dxUltima = m.atras(perdida::grad(logits, obj));
      m.acumularGrad();
    }
#ifdef AIW_DOBLE
    const double tolAbs = 1e-9, tolRel = 1e-7;
#else
    const double tolAbs = 1e-5, tolRel = 1e-3;
#endif
    cerca(perdidaTotal, in.f64(), tolAbs, tolRel, "pérdida total");
    int32_t nMatrices = in.i32();
    std::vector<Matriz*> nuestras;
    for (auto& c : m.capas()) {
      if (c->tieneParametros()) {
        nuestras.push_back(c->gradPesos());
        nuestras.push_back(c->gradSesgos());
      }
    }
    exigir(nMatrices == static_cast<int32_t>(nuestras.size()), "número de matrices de gradiente");
    for (int32_t k = 0; k < nMatrices; k++) {
      int32_t n = in.i32();
      exigir(n == static_cast<int32_t>(nuestras[k]->size()), "tamaño de la matriz de gradiente " + std::to_string(k));
      for (int32_t i = 0; i < n; i++) {
        cerca(nuestras[k]->d[i], in.f64(), tolAbs, tolRel,
              "gradiente " + std::to_string(k) + "[" + std::to_string(i) + "]");
      }
    }
    int32_t nx = in.i32();
    exigir(nx == static_cast<int32_t>(dxUltima.size()), "tamaño del gradiente de entrada");
    for (int32_t i = 0; i < nx; i++) cerca(dxUltima.d[i], in.f64(), tolAbs, tolRel, "dx[" + std::to_string(i) + "]");
  });
}

}  // namespace

int main(int argc, char** argv) {
  std::string carpetaModelo = argc > 1 && argv[1][0] != '\0' ? argv[1] : "../open-ai-cubes/modelo";
  std::string gradGolden = argc > 2 && argv[2][0] != '\0' ? argv[2] : "build/grad-golden.bin";
#ifdef AIW_DOBLE
  std::printf("Red del AIWorker, precisión double\n");
#else
  std::printf("Red del AIWorker, precisión float\n");
#endif
  correr("RandomJava igual a java.util.Random", pruebaRandomJava);
  correr("acumulación de gradientes", pruebaAcumulacion);
  correr("diferencias finitas: Lineal", pruebaDfLineal);
  correr("diferencias finitas: Conv", pruebaDfConv);
  correr("diferencias finitas: Conv paso 2", pruebaDfConvPaso2);
  correr("MaxPool adelante y atrás", pruebaMaxPool);
  correr("diferencias finitas: modelo completo con pérdida", pruebaDfModelo);
  correr("1 hilo y 4 hilos dan lo mismo", pruebaHilosIguales);
  correr("réplica comparte parámetros", pruebaReplicaComparteParametros);
  correr("CUBW ida y vuelta", pruebaCubwIdaVuelta);
  correr("CUBW v2: ejemplo de interfaces.md §7.4", pruebaCubw2Ejemplo);
  pruebaGoldenAdelante(carpetaModelo);
  pruebaGoldenGradientes(gradGolden);
  std::printf("\n%d aprobadas, %d fallidas, %d omitidas\n", aprobadas, fallas, omitidas);
  return fallas == 0 ? 0 : 1;
}
