#include "trabajador.hpp"

#include <algorithm>
#include <chrono>
#include <cstdio>

namespace aiw {

namespace {

int64_t ahoraUs() {
  using namespace std::chrono;
  return duration_cast<microseconds>(steady_clock::now().time_since_epoch()).count();
}

const char* sistema() {
#ifdef _WIN32
  return "windows";
#elif defined(__APPLE__)
  return "macos";
#else
  return "linux";
#endif
}

// Junta las partes de una transferencia. Las partes llegan en orden (interfaces.md §1).
struct Partes {
  static constexpr uint32_t kMaxPartes = 1200;  // ~1 GB, el mayor CUBW que aceptan los lectores
  uint32_t total = 0;
  uint32_t siguiente = 0;
  std::vector<uint8_t> datos;

  // true cuando llegó la última.
  bool agregar(uint32_t parte, uint32_t t, const uint8_t* p, std::size_t n) {
    if (t == 0 || t > kMaxPartes || parte >= t || n > kMaxParte) throw MalFormada("parte inválida");
    if (parte == 0) {
      total = t;
      siguiente = 0;
      datos.clear();
    }
    if (parte != siguiente || t != total) throw MalFormada("parte fuera de orden");
    datos.insert(datos.end(), p, p + n);
    return ++siguiente == total;
  }
};

}  // namespace

struct Trabajador::Sesion {
  std::size_t indice = 0;
  std::string nombre;
  std::unique_ptr<Enchufe> enchufe;
  std::mutex escritura;
  std::atomic<bool> viva{true};
  std::atomic<int> hilos{1};
  std::atomic<int> enVuelo{0};

  // Solo los toca el hilo de enlace.
  uint64_t reqId = 0;
  std::map<uint64_t, std::pair<Sha, Partes>> pedidos;  // W_MODEL_REQ sin terminar
  struct Entrenamiento {
    uint32_t pasoParcial = 0;
    Partes partes;
    uint32_t paso = 0;
    ModeloPtr pesos;
  };
  std::map<uint64_t, Entrenamiento> trabajos;

  // No lanza: si el socket falla, la sesión termina y el hilo de enlace reconecta.
  void enviar(uint8_t tipo, const std::vector<uint8_t>& carga) {
    std::vector<uint8_t> t = codificar(tipo, carga);
    std::lock_guard<std::mutex> g(escritura);
    if (!viva) return;
    try {
      enchufe->escribirTodo(t.data(), t.size());
    } catch (const ErrorRed&) {
      cerrar();
    }
  }

  void error(uint16_t codigo, uint64_t reqId, const std::string& m) {
    enviar(T_ERROR, Escritor().u16(codigo).u64(reqId).str(m).datos());
  }

  void cerrar() {
    viva = false;
    enchufe->cerrar();
  }
};

struct Trabajador::Tarea {
  std::shared_ptr<Sesion> sesion;
  uint64_t taskId = 0;
  ModeloPtr modelo;
  uint64_t jobId = 0;
  std::vector<uint8_t> carga;  // dueña de los píxeles a los que apuntan recortes y muestras
  std::vector<const uint8_t*> recortes;
  std::vector<Muestra> muestras;
};

Trabajador::Trabajador(OpcionesTrabajador o) : o_(std::move(o)) {
  if (o_.controladores.empty()) throw std::invalid_argument("hace falta al menos un controller");
  if (o_.hilos < 1) o_.hilos = 1;
  if (o_.credito < 1) o_.credito = 1;
}

Trabajador::~Trabajador() { parar(); }

void Trabajador::iniciar() {
  iniciarRed();
  sesiones_.resize(o_.controladores.size());
  hilos_.emplace_back([this] { calcular(); });
  for (std::size_t i = 0; i < o_.controladores.size(); i++) hilos_.emplace_back([this, i] { enlazar(i); });
}

void Trabajador::parar() {
  {
    std::lock_guard<std::mutex> a(mCola_);
    std::lock_guard<std::mutex> b(mEspera_);
    fin_ = true;
  }
  hayTarea_.notify_all();
  despertar_.notify_all();
  {
    std::lock_guard<std::mutex> g(mSesiones_);
    for (auto& s : sesiones_) {
      if (s) s->cerrar();
    }
  }
  esperar();
}

void Trabajador::esperar() {
  for (auto& h : hilos_) {
    if (h.joinable()) h.join();
  }
}

void Trabajador::anotar(const std::string& m) const {
  if (o_.registro) std::fprintf(stderr, "aiworker %s: %s\n", o_.id.c_str(), m.c_str());
}

bool Trabajador::dormir(int ms) {
  std::unique_lock<std::mutex> g(mEspera_);
  return !despertar_.wait_for(g, std::chrono::milliseconds(ms), [this] { return fin_.load(); });
}

// ---------- enlace con un controller ----------

void Trabajador::enlazar(std::size_t indice) {
  const auto& d = o_.controladores[indice];
  const std::string direccion = d.host + ":" + std::to_string(d.puerto);
  int espera = 250;
  bool avisado = false;
  while (!fin_) {
    std::thread latido;
    std::shared_ptr<Sesion> s;
    try {
      auto e = Enchufe::conectar(d.host, d.puerto, o_.conexionMs);
      e->plazos(o_.silencioMs, 20000);
      s = std::make_shared<Sesion>();
      s->indice = indice;
      s->nombre = direccion;
      s->hilos = o_.hilos;
      s->enchufe = std::move(e);
      {
        std::lock_guard<std::mutex> g(mSesiones_);
        sesiones_[indice] = s;
        if (fin_) s->cerrar();
      }
      Escritor w;
      w.str(o_.id).str("cpp").str(sistema());
      w.u16(static_cast<uint16_t>(std::min(65535u, std::max(1u, std::thread::hardware_concurrency()))));
      w.u16(static_cast<uint16_t>(o_.hilos)).u16(static_cast<uint16_t>(o_.credito));
      {
        std::lock_guard<std::mutex> g(mModelos_);
        w.u16(static_cast<uint16_t>(modelos_.size()));
        for (auto& m : modelos_) {
          w.sha(m.first);
          m.second.interesados.insert(indice);
        }
      }
      s->enviar(W_REGISTER, w.datos());
      latido = std::thread([this, s] { latir(s); });
      while (!fin_ && s->viva) {
        Trama t = s->enchufe->leerTrama();
        if (t.tipo == W_WELCOME) {
          espera = 250;
          avisado = false;
        }
        recibir(s, t);
      }
    } catch (const std::exception& e) {
      if (!fin_ && (s || !avisado)) anotar(direccion + ": " + e.what() + "; se reintenta");
      avisado = true;
    }
    if (s) s->cerrar();
    if (latido.joinable()) latido.join();
    {
      std::lock_guard<std::mutex> g(mSesiones_);
      sesiones_[indice].reset();
    }
    if (!dormir(espera)) return;
    espera = std::min(espera * 2, 3000);
  }
}

void Trabajador::latir(const std::shared_ptr<Sesion>& s) {
  auto ocupado = [this](int64_t t) {
    int64_t inicio = inicioTareaUs_;
    return ocupadoUs_ + (inicio > 0 ? std::max<int64_t>(0, t - inicio) : 0);
  };
  int64_t t0 = ahoraUs(), antes = ocupado(t0);
  while (s->viva && dormir(1000)) {
    int64_t t = ahoraUs(), total = ocupado(t);
    double carga = static_cast<double>(total - antes) / static_cast<double>(std::max<int64_t>(1, t - t0));
    carga = std::min(1.0, std::max(0.0, carga));
    t0 = t;
    antes = total;
    uint16_t n = static_cast<uint16_t>(std::max(0, std::min(65535, s->enVuelo.load())));
    s->enviar(W_HEARTBEAT, Escritor().u16(n).f32(static_cast<float>(carga)).datos());
  }
}

Trabajador::ModeloPtr Trabajador::buscar(const Sha& sha, std::size_t indice) {
  std::lock_guard<std::mutex> g(mModelos_);
  auto it = modelos_.find(sha);
  if (it == modelos_.end()) return nullptr;
  it->second.interesados.insert(indice);
  return it->second.modelo;
}

void Trabajador::modeloListo(const std::shared_ptr<Sesion>& s, const Sha& sha, const std::vector<uint8_t>& datos) {
  bool ok = false;
  try {
    if (sha256(datos.data(), datos.size()) != sha) throw std::invalid_argument("el SHA-256 no coincide");
    auto m = std::make_shared<const ModeloCargado>(datos.data(), datos.size());
    {
      std::lock_guard<std::mutex> g(mModelos_);
      Cargado& c = modelos_[sha];
      c.modelo = m;
      c.interesados.insert(s->indice);
    }
    ok = true;
    anotar("modelo " + hex(sha).substr(0, 12) + " cargado (" + std::to_string(m->numParametros()) + " parámetros)");
  } catch (const std::exception& e) {
    anotar("no se pudo cargar el modelo " + hex(sha).substr(0, 12) + ": " + e.what());
  }
  s->enviar(W_LOADED, Escritor().sha(sha).u8(ok ? 1 : 0).datos());
}

void Trabajador::recibir(const std::shared_ptr<Sesion>& s, Trama& t) {
  uint64_t reqId = 0;  // taskId: con él se responde ERROR
  try {
    Lector in(t.carga);
    switch (t.tipo) {
      case T_PING:
        s->enviar(T_PONG, t.carga);
        break;
      case W_WELCOME:
      case W_ROLE: {
        std::string id = t.tipo == W_WELCOME ? in.str() : "";
        int rol = in.u8(), hilos = in.u16();
        in.fin();
        s->hilos = hilos == 0 ? o_.hilos : std::min(hilos, o_.hilos);
        if (t.tipo == W_WELCOME) anotar("registrado en el controller " + id + " (" + s->nombre + ")");
        anotar("rol " + std::to_string(rol) + ", " + std::to_string(s->hilos.load()) + " hilos");
        break;
      }
      case W_LOAD: {
        Sha sha = in.sha();
        in.fin();
        if (buscar(sha, s->indice)) {
          s->enviar(W_LOADED, Escritor().sha(sha).u8(1).datos());
          break;
        }
        bool pedido = false;
        for (auto& p : s->pedidos) pedido = pedido || p.second.first == sha;
        if (pedido) break;
        uint64_t id = ++s->reqId;
        s->pedidos[id].first = sha;
        s->enviar(W_MODEL_REQ, Escritor().u64(id).sha(sha).datos());
        break;
      }
      case W_MODEL_PART: {
        uint64_t id = in.u64();
        Sha sha = in.sha();
        uint32_t parte = in.u32(), total = in.u32();
        auto b = in.bytes();
        in.fin();
        auto it = s->pedidos.find(id);
        if (it == s->pedidos.end() || it->second.first != sha) break;
        bool completo;
        try {
          completo = it->second.second.agregar(parte, total, b.first, b.second);
        } catch (const MalFormada&) {
          s->pedidos.erase(it);
          s->enviar(W_LOADED, Escritor().sha(sha).u8(0).datos());
          throw;
        }
        if (completo) {
          std::vector<uint8_t> datos = std::move(it->second.second.datos);
          s->pedidos.erase(it);
          modeloListo(s, sha, datos);
        }
        break;
      }
      case T_ERROR: {
        in.u16();
        uint64_t id = in.u64();
        auto it = s->pedidos.find(id);  // el controller no tiene el modelo pedido
        if (it == s->pedidos.end()) break;
        Sha sha = it->second.first;
        s->pedidos.erase(it);
        s->enviar(W_LOADED, Escritor().sha(sha).u8(0).datos());
        break;
      }
      case W_UNLOAD: {
        Sha sha = in.sha();
        in.fin();
        std::lock_guard<std::mutex> g(mModelos_);
        auto it = modelos_.find(sha);
        if (it == modelos_.end()) break;
        it->second.interesados.erase(s->indice);
        if (it->second.interesados.empty()) {
          modelos_.erase(it);
          anotar("modelo " + hex(sha).substr(0, 12) + " descargado");
        }
        break;
      }
      case W_TASK_EMBED: {
        Tarea k;
        k.sesion = s;
        reqId = k.taskId = in.u64();
        Sha sha = in.sha();
        int n = in.u16();
        if (n < 1) throw MalFormada("EMBED sin recortes");
        k.carga = std::move(t.carga);  // el puntero de los datos no cambia al mover el vector
        for (int i = 0; i < n; i++) {
          auto b = in.bytes();
          if (b.second != kBytesRecorte) throw MalFormada("recorte de " + std::to_string(b.second) + " bytes");
          k.recortes.push_back(b.first);
        }
        in.fin();
        k.modelo = buscar(sha, s->indice);
        if (!k.modelo) {
          s->error(10, reqId, "el modelo no está cargado");
          break;
        }
        if (k.modelo->cabecera().tipoModelo != 2 || k.modelo->bytesEntrada() != kBytesRecorte) {
          s->error(1, reqId, "el modelo no es de embeddings de 64x64");
          break;
        }
        encolar(std::move(k), true);
        break;
      }
      case W_WEIGHTS: {
        uint64_t job = in.u64();
        uint32_t paso = in.u32(), parte = in.u32(), total = in.u32();
        auto b = in.bytes();
        in.fin();
        auto& e = s->trabajos[job];
        if (parte > 0 && paso != e.pasoParcial) throw MalFormada("pesos de otro paso");
        e.pasoParcial = paso;
        if (e.partes.agregar(parte, total, b.first, b.second)) {
          e.pesos.reset();  // si el archivo no es válido, las tareas de este paso responden ERROR
          e.pesos = std::make_shared<const ModeloCargado>(e.partes.datos.data(), e.partes.datos.size(), false);
          e.paso = paso;
        }
        break;
      }
      case W_TASK_GRAD: {
        Tarea k;
        k.sesion = s;
        reqId = k.taskId = in.u64();
        k.jobId = in.u64();
        uint32_t paso = in.u32();
        int n = in.u16();
        if (n < 1) throw MalFormada("tarea sin muestras");
        auto it = s->trabajos.find(k.jobId);
        if (it == s->trabajos.end() || !it->second.pesos || it->second.paso != paso) {
          s->error(10, reqId, "faltan los pesos del paso " + std::to_string(paso));
          break;
        }
        k.modelo = it->second.pesos;
        k.carga = std::move(t.carga);
        for (int i = 0; i < n; i++) {
          uint32_t etiqueta = in.u32();
          auto b = in.bytes();
          if (b.second != k.modelo->bytesEntrada()) throw MalFormada("muestra de " + std::to_string(b.second) + " bytes");
          k.muestras.push_back({etiqueta, b.first});
        }
        in.fin();
        encolar(std::move(k), false);
        break;
      }
      case W_CANCEL: {
        uint64_t job = in.u64();
        in.fin();
        s->trabajos.erase(job);
        std::lock_guard<std::mutex> g(mCola_);
        for (auto i = grad_.begin(); i != grad_.end();) {
          if (i->sesion == s && i->jobId == job) {
            s->enVuelo--;
            i = grad_.erase(i);
          } else {
            ++i;
          }
        }
        break;
      }
      default:  // W_HEARTBEAT: basta con haberlo leído. Los tipos desconocidos se ignoran (§1)
        break;
    }
  } catch (const MalFormada& e) {
    anotar("trama " + std::to_string(t.tipo) + " mal formada: " + e.what());
    if (reqId != 0) s->error(1, reqId, e.what());
  } catch (const std::invalid_argument& e) {
    anotar("trama " + std::to_string(t.tipo) + " rechazada: " + e.what());
    if (reqId != 0) s->error(1, reqId, e.what());
  }
}

// ---------- cálculo ----------

void Trabajador::encolar(Tarea t, bool urgente) {
  t.sesion->enVuelo++;
  {
    std::lock_guard<std::mutex> g(mCola_);
    (urgente ? embed_ : grad_).push_back(std::move(t));
  }
  hayTarea_.notify_one();
}

void Trabajador::calcular() {
  while (true) {
    Tarea t;
    {
      std::unique_lock<std::mutex> g(mCola_);
      hayTarea_.wait(g, [this] { return fin_ || !embed_.empty() || !grad_.empty(); });
      if (fin_) return;
      std::deque<Tarea>& cola = embed_.empty() ? grad_ : embed_;
      t = std::move(cola.front());
      cola.pop_front();
    }
    if (t.sesion->viva) {
      int64_t t0 = ahoraUs();
      inicioTareaUs_ = t0;
      ejecutar(t);
      inicioTareaUs_ = 0;
      ocupadoUs_ += ahoraUs() - t0;
    }
    t.sesion->enVuelo--;
  }
}

void Trabajador::ejecutar(Tarea& t) {
  Sesion& s = *t.sesion;
  int64_t t0 = ahoraUs();
  auto ms = [t0] { return static_cast<uint32_t>((ahoraUs() - t0 + 500) / 1000); };
  try {
    if (!t.recortes.empty()) {
      auto v = embeddings(*t.modelo, t.recortes, s.hilos);
      Escritor w;
      w.u64(t.taskId).u32(ms()).u16(static_cast<uint16_t>(v.size()));
      for (auto& x : v) w.vec(x);
      s.enviar(W_RESULT_EMBED, w.datos());
      return;
    }
    Gradiente g = gradiente(*t.modelo, t.muestras, s.hilos);
    uint32_t tiempo = ms();
    uint32_t total = static_cast<uint32_t>(std::max<std::size_t>(1, (g.datos.size() + kMaxParte - 1) / kMaxParte));
    for (uint32_t parte = 0; parte < total && s.viva; parte++) {
      std::size_t ini = parte * kMaxParte, n = std::min(kMaxParte, g.datos.size() - ini);
      Escritor w;
      w.u64(t.taskId).u32(tiempo).u16(static_cast<uint16_t>(t.muestras.size())).f32(static_cast<float>(g.sumaPerdida));
      w.u32(g.aciertos).u32(parte).u32(total).bytes(g.datos.data() + ini, n);
      s.enviar(W_RESULT_GRAD, w.datos());
    }
  } catch (const std::exception& e) {
    anotar(std::string("tarea fallida: ") + e.what());
    s.error(99, t.taskId, e.what());
  }
}

}  // namespace aiw
