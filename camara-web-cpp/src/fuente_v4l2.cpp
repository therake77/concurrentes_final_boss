// Cámara por V4L2 (Linux). Se pide primero el formato MJPEG de la cámara: el JPEG se sirve tal cual, sin recomprimir
// (D-28). Si la cámara no lo ofrece (muchas solo dan YUYV crudo), se captura YUYV y cada frame se comprime aquí con
// codificarYuyv (jpeg.h) a la calidad de --calidad. Búferes por mmap, 4 en la cola del controlador.
#ifdef __linux__

#include <errno.h>
#include <fcntl.h>
#include <linux/videodev2.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/select.h>
#include <unistd.h>

#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "fuente.h"
#include "jpeg.h"

namespace {

int xioctl(int fd, unsigned long pedido, void* arg) {
  int r;
  do {
    r = ioctl(fd, pedido, arg);
  } while (r == -1 && errno == EINTR);
  return r;
}

std::string fourcc(unsigned v) {
  std::string s;
  for (int i = 0; i < 4; ++i) s += static_cast<char>((v >> (8 * i)) & 0xFF);
  return s;
}

std::string formatos(int fd) {
  std::string s;
  v4l2_fmtdesc d{};
  d.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
  for (d.index = 0; xioctl(fd, VIDIOC_ENUM_FMT, &d) == 0; ++d.index) {
    if (!s.empty()) s += ", ";
    s += fourcc(d.pixelformat);
  }
  return s.empty() ? "ninguno" : s;
}

class FuenteV4l2 : public Fuente {
 public:
  ~FuenteV4l2() override {
    if (fd_ >= 0) {
      v4l2_buf_type t = V4L2_BUF_TYPE_VIDEO_CAPTURE;
      xioctl(fd_, VIDIOC_STREAMOFF, &t);
    }
    for (auto& b : bufs_) munmap(b.inicio, b.largo);
    if (fd_ >= 0) close(fd_);
  }

  bool abrir(const OpcionesCamara& op, std::string& error) {
    disp_ = op.dispositivo.empty() ? "/dev/video0" : op.dispositivo;
    fd_ = open(disp_.c_str(), O_RDWR | O_NONBLOCK);
    if (fd_ < 0) return falla(error, std::string("no se pudo abrir: ") + std::strerror(errno));
    v4l2_capability cap{};
    if (xioctl(fd_, VIDIOC_QUERYCAP, &cap) == -1) return falla(error, "no es un dispositivo V4L2");
    unsigned caps = (cap.capabilities & V4L2_CAP_DEVICE_CAPS) ? cap.device_caps : cap.capabilities;
    if (!(caps & V4L2_CAP_VIDEO_CAPTURE)) return falla(error, "no captura video");
    if (!(caps & V4L2_CAP_STREAMING)) return falla(error, "no permite captura por streaming (mmap)");
    nombre_ = reinterpret_cast<const char*>(cap.card);

    v4l2_format fmt{};
    if (!pedirFormato(op, V4L2_PIX_FMT_MJPEG, fmt, error)) return false;
    if (fmt.fmt.pix.pixelformat != V4L2_PIX_FMT_MJPEG && fmt.fmt.pix.pixelformat != V4L2_PIX_FMT_JPEG) {
      // Sin MJPEG: YUYV crudo, comprimido aquí.
      if (!pedirFormato(op, V4L2_PIX_FMT_YUYV, fmt, error)) return false;
      if (fmt.fmt.pix.pixelformat != V4L2_PIX_FMT_YUYV) {
        return falla(error, "la cámara no ofrece MJPEG ni YUYV (formatos: " + formatos(fd_) + ")");
      }
      yuyv_ = true;
      calidad_ = op.calidad;
    }
    ancho_ = static_cast<int>(fmt.fmt.pix.width);
    alto_ = static_cast<int>(fmt.fmt.pix.height);
    stride_ = static_cast<int>(fmt.fmt.pix.bytesperline);
    if (stride_ < 2 * ancho_) stride_ = 2 * ancho_;

    v4l2_streamparm parm{};  // fps: lo que la cámara acepte
    parm.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
    parm.parm.capture.timeperframe.numerator = 1;
    parm.parm.capture.timeperframe.denominator = static_cast<unsigned>(op.fps > 0 ? op.fps : 15);
    if (xioctl(fd_, VIDIOC_S_PARM, &parm) == 0 && parm.parm.capture.timeperframe.numerator > 0) {
      fps_ = static_cast<double>(parm.parm.capture.timeperframe.denominator) / parm.parm.capture.timeperframe.numerator;
    }

    v4l2_requestbuffers req{};
    req.count = 4;
    req.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
    req.memory = V4L2_MEMORY_MMAP;
    if (xioctl(fd_, VIDIOC_REQBUFS, &req) == -1 || req.count < 2) return falla(error, "no hay búferes de captura");
    for (unsigned i = 0; i < req.count; ++i) {
      v4l2_buffer b{};
      b.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
      b.memory = V4L2_MEMORY_MMAP;
      b.index = i;
      if (xioctl(fd_, VIDIOC_QUERYBUF, &b) == -1) return falla(error, "VIDIOC_QUERYBUF");
      void* p = mmap(nullptr, b.length, PROT_READ | PROT_WRITE, MAP_SHARED, fd_, b.m.offset);
      if (p == MAP_FAILED) return falla(error, "mmap");
      bufs_.push_back({p, b.length});
      if (xioctl(fd_, VIDIOC_QBUF, &b) == -1) return falla(error, "VIDIOC_QBUF");
    }
    v4l2_buf_type t = V4L2_BUF_TYPE_VIDEO_CAPTURE;
    if (xioctl(fd_, VIDIOC_STREAMON, &t) == -1) return falla(error, std::string("VIDIOC_STREAMON: ") + std::strerror(errno));
    return true;
  }

  bool siguiente(std::vector<unsigned char>& jpeg, std::string& error) override {
    for (int intento = 0; intento < 10; ++intento) {
      fd_set fds;
      FD_ZERO(&fds);
      FD_SET(fd_, &fds);
      timeval tv{2, 0};
      int r = select(fd_ + 1, &fds, nullptr, nullptr, &tv);
      if (r == -1 && errno == EINTR) continue;
      if (r <= 0) {
        error = r == 0 ? "la cámara no entregó frames en 2 s" : std::string("select: ") + std::strerror(errno);
        return false;
      }
      v4l2_buffer b{};
      b.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
      b.memory = V4L2_MEMORY_MMAP;
      if (xioctl(fd_, VIDIOC_DQBUF, &b) == -1) {
        if (errno == EAGAIN) continue;
        error = std::string("VIDIOC_DQBUF: ") + std::strerror(errno);
        return false;
      }
      const unsigned char* p = static_cast<const unsigned char*>(bufs_[b.index].inicio);
      bool corrupto = (b.flags & V4L2_BUF_FLAG_ERROR) != 0 || b.bytesused < 4;
      if (yuyv_) {
        // Se comprime directo desde el búfer del controlador, antes de devolverlo a la cola.
        corrupto = corrupto || b.bytesused < static_cast<unsigned>(stride_) * static_cast<unsigned>(alto_ - 1) +
                                                    2u * static_cast<unsigned>(ancho_);
        if (!corrupto) jpeg = codificarYuyv(p, ancho_, alto_, stride_, calidad_);
        corrupto = corrupto || jpeg.empty();
      } else if (!corrupto) {
        jpeg.assign(p, p + b.bytesused);
      }
      if (xioctl(fd_, VIDIOC_QBUF, &b) == -1) {
        error = std::string("VIDIOC_QBUF: ") + std::strerror(errno);
        return false;
      }
      if (corrupto) continue;
      if (yuyv_) return true;
      recortarTrasEoi(jpeg);
      if (completarTablasHuffman(jpeg)) return true;
      // frame corrupto (pasa al arrancar algunas cámaras): se descarta
    }
    error = "10 frames seguidos sin un JPEG válido";
    return false;
  }

  std::string descripcion() const override {
    char t[64];
    if (yuyv_) std::snprintf(t, sizeof t, " %dx%d YUYV comprimido a JPEG (calidad %d)", ancho_, alto_, calidad_);
    else std::snprintf(t, sizeof t, " %dx%d MJPEG", ancho_, alto_);
    std::string s = disp_ + " (" + nombre_ + ")" + t;
    if (fps_ > 0) {
      std::snprintf(t, sizeof t, " a %.0f fps", fps_);
      s += t;
    }
    return s;
  }

 private:
  struct Buf {
    void* inicio;
    size_t largo;
  };

  bool pedirFormato(const OpcionesCamara& op, unsigned formato, v4l2_format& fmt, std::string& error) {
    fmt = v4l2_format{};
    fmt.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
    fmt.fmt.pix.width = static_cast<unsigned>(op.ancho);
    fmt.fmt.pix.height = static_cast<unsigned>(op.alto);
    fmt.fmt.pix.pixelformat = formato;
    fmt.fmt.pix.field = V4L2_FIELD_ANY;
    if (xioctl(fd_, VIDIOC_S_FMT, &fmt) == -1) return falla(error, std::string("VIDIOC_S_FMT: ") + std::strerror(errno));
    return true;
  }

  bool falla(std::string& error, const std::string& motivo) {
    error = disp_ + ": " + motivo;
    return false;
  }

  std::string disp_, nombre_;
  int fd_ = -1;
  int ancho_ = 0, alto_ = 0, stride_ = 0;
  bool yuyv_ = false;  // la cámara no da MJPEG: se comprime aquí
  int calidad_ = 80;
  double fps_ = 0;
  std::vector<Buf> bufs_;
};

}  // namespace

std::unique_ptr<Fuente> abrirCamara(const OpcionesCamara& op, std::string& error) {
  auto f = std::make_unique<FuenteV4l2>();
  if (!f->abrir(op, error)) return nullptr;
  return f;
}

void listarCamaras() {
  int vistas = 0;
  for (int i = 0; i < 64; ++i) {
    std::string disp = "/dev/video" + std::to_string(i);
    int fd = open(disp.c_str(), O_RDWR | O_NONBLOCK);
    if (fd < 0) continue;
    v4l2_capability cap{};
    if (xioctl(fd, VIDIOC_QUERYCAP, &cap) == 0) {
      unsigned caps = (cap.capabilities & V4L2_CAP_DEVICE_CAPS) ? cap.device_caps : cap.capabilities;
      if (caps & V4L2_CAP_VIDEO_CAPTURE) {
        std::string f = formatos(fd);
        bool mjpeg = f.find("MJPG") != std::string::npos || f.find("JPEG") != std::string::npos;
        bool yuyv = f.find("YUYV") != std::string::npos;
        std::printf("%s  %s  formatos: %s%s\n", disp.c_str(), reinterpret_cast<const char*>(cap.card), f.c_str(),
                    mjpeg ? "" : yuyv ? "  (sin MJPEG: se comprime YUYV a JPEG)" : "  (sin MJPEG ni YUYV: no sirve)");
        ++vistas;
      }
    }
    close(fd);
  }
  if (vistas == 0) std::printf("no hay cámaras V4L2 (/dev/video*)\n");
}

#endif
