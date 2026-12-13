// Cámara por Media Foundation (Windows): captura en RGB32 con el procesador de video del sistema y comprime a
// JPEG con WIC (D-28). Ambas son APIs del sistema operativo. COM en modo MTA en el hilo que abre la fuente, que
// es el mismo que la usa (el de captura de main.cpp).
#ifdef _WIN32

#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <mfapi.h>
#include <mferror.h>
#include <mfidl.h>
#include <mfreadwrite.h>
#include <objidl.h>
#include <wincodec.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

#include "fuente.h"

#ifdef _MSC_VER
#pragma comment(lib, "mfplat.lib")
#pragma comment(lib, "mf.lib")
#pragma comment(lib, "mfreadwrite.lib")
#pragma comment(lib, "mfuuid.lib")
#pragma comment(lib, "ole32.lib")
#pragma comment(lib, "oleaut32.lib")
#pragma comment(lib, "windowscodecs.lib")
#endif

namespace {

template <class T>
void soltar(T*& p) {
  if (p) {
    p->Release();
    p = nullptr;
  }
}

std::string hr(const char* que, HRESULT h) {
  char t[96];
  std::snprintf(t, sizeof t, "%s falló (HRESULT 0x%08lX)", que, static_cast<unsigned long>(h));
  return t;
}

std::string utf8(const wchar_t* w) {
  if (!w) return "";
  int n = WideCharToMultiByte(CP_UTF8, 0, w, -1, nullptr, 0, nullptr, nullptr);
  std::string s(n > 0 ? n - 1 : 0, '\0');
  if (n > 1) WideCharToMultiByte(CP_UTF8, 0, w, -1, &s[0], n, nullptr, nullptr);
  return s;
}

// COM y Media Foundation por hilo; se inician una vez por hilo y no se cierran (el proceso vive lo que la cámara).
bool iniciarMf(std::string& error) {
  thread_local bool listo = false;
  if (listo) return true;
  HRESULT h = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
  if (FAILED(h) && h != RPC_E_CHANGED_MODE) {
    error = hr("CoInitializeEx", h);
    return false;
  }
  h = MFStartup(MF_VERSION, MFSTARTUP_LITE);
  if (FAILED(h)) {
    error = hr("MFStartup", h);
    return false;
  }
  listo = true;
  return true;
}

// Dispositivos de captura de video. El llamador libera cada uno y llama CoTaskMemFree(lista).
HRESULT enumerar(IMFActivate*** lista, UINT32* n) {
  IMFAttributes* attr = nullptr;
  HRESULT h = MFCreateAttributes(&attr, 1);
  if (SUCCEEDED(h)) h = attr->SetGUID(MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE, MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID);
  if (SUCCEEDED(h)) h = MFEnumDeviceSources(attr, lista, n);
  soltar(attr);
  return h;
}

std::string nombreDe(IMFActivate* a) {
  WCHAR* w = nullptr;
  UINT32 largo = 0;
  std::string s = "?";
  if (SUCCEEDED(a->GetAllocatedString(MF_DEVSOURCE_ATTRIBUTE_FRIENDLY_NAME, &w, &largo))) {
    s = utf8(w);
    CoTaskMemFree(w);
  }
  return s;
}

class FuenteMf : public Fuente {
 public:
  ~FuenteMf() override {
    soltar(lector_);
    if (fuente_) fuente_->Shutdown();
    soltar(fuente_);
    soltar(wic_);
  }

  bool abrir(const OpcionesCamara& op, std::string& error) {
    if (!iniciarMf(error)) return false;
    calidad_ = op.calidad;
    int indice = 0;
    if (!op.dispositivo.empty()) {
      char* fin = nullptr;
      long v = std::strtol(op.dispositivo.c_str(), &fin, 10);
      if (*fin != '\0' || v < 0) {
        error = "--dispositivo en Windows es el índice de la cámara (0, 1, …; ver --listar)";
        return false;
      }
      indice = static_cast<int>(v);
    }
    IMFActivate** lista = nullptr;
    UINT32 n = 0;
    HRESULT h = enumerar(&lista, &n);
    if (FAILED(h)) {
      error = hr("MFEnumDeviceSources", h);
      return false;
    }
    if (static_cast<UINT32>(indice) < n) {
      nombre_ = nombreDe(lista[indice]);
      h = lista[indice]->ActivateObject(IID_PPV_ARGS(&fuente_));
    }
    for (UINT32 i = 0; i < n; ++i) lista[i]->Release();
    CoTaskMemFree(lista);
    if (static_cast<UINT32>(indice) >= n) {
      error = "no hay cámara con índice " + std::to_string(indice) + " (hay " + std::to_string(n) + ")";
      return false;
    }
    if (FAILED(h)) {
      error = hr("ActivateObject", h);
      return false;
    }

    IMFAttributes* attr = nullptr;
    h = MFCreateAttributes(&attr, 1);
    if (SUCCEEDED(h)) h = attr->SetUINT32(MF_SOURCE_READER_ENABLE_VIDEO_PROCESSING, TRUE);  // YUV → RGB32
    if (SUCCEEDED(h)) h = MFCreateSourceReaderFromMediaSource(fuente_, attr, &lector_);
    soltar(attr);
    if (FAILED(h)) {
      error = hr("MFCreateSourceReaderFromMediaSource", h);
      return false;
    }
    const DWORD flujo = static_cast<DWORD>(MF_SOURCE_READER_FIRST_VIDEO_STREAM);

    // Formato nativo: el de mayor área que no pase de ancho×alto (si ninguno, el más chico).
    IMFMediaType* elegido = nullptr;
    UINT64 mejor = 0, menor = ~0ULL;
    IMFMediaType* masChico = nullptr;
    for (DWORD i = 0;; ++i) {
      IMFMediaType* t = nullptr;
      if (FAILED(lector_->GetNativeMediaType(flujo, i, &t))) break;
      UINT32 w = 0, a = 0;
      MFGetAttributeSize(t, MF_MT_FRAME_SIZE, &w, &a);
      UINT64 area = static_cast<UINT64>(w) * a;
      if (w <= static_cast<UINT32>(op.ancho) && a <= static_cast<UINT32>(op.alto) && area > mejor) {
        soltar(elegido);
        elegido = t;
        t->AddRef();
        mejor = area;
      }
      if (area > 0 && area < menor) {
        soltar(masChico);
        masChico = t;
        t->AddRef();
        menor = area;
      }
      t->Release();
    }
    if (!elegido) {
      elegido = masChico;
      masChico = nullptr;
    }
    soltar(masChico);
    if (elegido) {
      lector_->SetCurrentMediaType(flujo, nullptr, elegido);  // si falla, queda el que tenga la cámara
      soltar(elegido);
    }

    IMFMediaType* salida = nullptr;
    h = MFCreateMediaType(&salida);
    if (SUCCEEDED(h)) h = salida->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video);
    if (SUCCEEDED(h)) h = salida->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_RGB32);
    if (SUCCEEDED(h)) h = lector_->SetCurrentMediaType(flujo, nullptr, salida);
    soltar(salida);
    if (FAILED(h)) {
      error = hr("SetCurrentMediaType(RGB32)", h);
      return false;
    }
    IMFMediaType* actual = nullptr;
    h = lector_->GetCurrentMediaType(flujo, &actual);
    if (SUCCEEDED(h)) {
      UINT32 w = 0, a = 0;
      MFGetAttributeSize(actual, MF_MT_FRAME_SIZE, &w, &a);
      ancho_ = static_cast<int>(w);
      alto_ = static_cast<int>(a);
      UINT32 s = 0;
      paso_ = SUCCEEDED(actual->GetUINT32(MF_MT_DEFAULT_STRIDE, &s)) ? static_cast<LONG>(static_cast<INT32>(s))  // con signo
                                                                     : ancho_ * 4;
      soltar(actual);
    }
    if (FAILED(h) || ancho_ <= 0 || alto_ <= 0) {
      error = hr("GetCurrentMediaType", h);
      return false;
    }
    h = CoCreateInstance(CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&wic_));
    if (FAILED(h)) {
      error = hr("CoCreateInstance(WICImagingFactory)", h);
      return false;
    }
    return true;
  }

  bool siguiente(std::vector<unsigned char>& jpeg, std::string& error) override {
    const DWORD flujo = static_cast<DWORD>(MF_SOURCE_READER_FIRST_VIDEO_STREAM);
    for (int intento = 0; intento < 50; ++intento) {
      DWORD real = 0, flags = 0;
      LONGLONG ts = 0;
      IMFSample* muestra = nullptr;
      HRESULT h = lector_->ReadSample(flujo, 0, &real, &flags, &ts, &muestra);
      if (FAILED(h)) {
        error = hr("ReadSample", h);
        return false;
      }
      if (flags & (MF_SOURCE_READERF_ENDOFSTREAM | MF_SOURCE_READERF_ERROR)) {
        soltar(muestra);
        error = "la cámara dejó de entregar frames";
        return false;
      }
      if (!muestra) continue;  // hueco en el flujo
      bool ok = comprimir(muestra, jpeg, error);
      soltar(muestra);
      return ok;
    }
    error = "la cámara no entregó frames";
    return false;
  }

  std::string descripcion() const override {
    char t[64];
    std::snprintf(t, sizeof t, " %dx%d (Media Foundation + WIC)", ancho_, alto_);
    return nombre_ + t;
  }

 private:
  // RGB32 (B, G, R, X por píxel) → JPEG con WIC.
  bool comprimir(IMFSample* muestra, std::vector<unsigned char>& jpeg, std::string& error) {
    IMFMediaBuffer* buf = nullptr;
    HRESULT h = muestra->ConvertToContiguousBuffer(&buf);
    if (FAILED(h)) {
      error = hr("ConvertToContiguousBuffer", h);
      return false;
    }
    BYTE* fila0 = nullptr;
    LONG paso = paso_;
    IMF2DBuffer* b2 = nullptr;
    BYTE* plano = nullptr;
    DWORD largo = 0;
    bool con2d = SUCCEEDED(buf->QueryInterface(IID_PPV_ARGS(&b2))) && SUCCEEDED(b2->Lock2D(&fila0, &paso));
    if (!con2d) {
      soltar(b2);
      h = buf->Lock(&plano, nullptr, &largo);
      if (FAILED(h)) {
        soltar(buf);
        error = hr("IMFMediaBuffer::Lock", h);
        return false;
      }
      LONG absPaso = paso < 0 ? -paso : paso;
      if (largo < static_cast<DWORD>(absPaso) * static_cast<DWORD>(alto_)) {
        buf->Unlock();
        soltar(buf);
        error = "búfer de frame más chico de lo esperado";
        return false;
      }
      fila0 = paso < 0 ? plano + static_cast<size_t>(absPaso) * (alto_ - 1) : plano;
    }
    // Copia de arriba hacia abajo (el paso negativo indica imagen invertida).
    pixeles_.resize(static_cast<size_t>(ancho_) * 4 * alto_);
    for (int y = 0; y < alto_; ++y) {
      std::memcpy(&pixeles_[static_cast<size_t>(y) * ancho_ * 4], fila0 + static_cast<ptrdiff_t>(y) * paso,
                  static_cast<size_t>(ancho_) * 4);
    }
    if (con2d) {
      b2->Unlock2D();
      soltar(b2);
    } else {
      buf->Unlock();
    }
    soltar(buf);

    IWICBitmap* bmp = nullptr;
    IStream* stream = nullptr;
    IWICBitmapEncoder* enc = nullptr;
    IWICBitmapFrameEncode* cuadro = nullptr;
    IPropertyBag2* props = nullptr;
    h = wic_->CreateBitmapFromMemory(static_cast<UINT>(ancho_), static_cast<UINT>(alto_), GUID_WICPixelFormat32bppBGR,
                                     static_cast<UINT>(ancho_ * 4), static_cast<UINT>(pixeles_.size()), pixeles_.data(),
                                     &bmp);
    if (SUCCEEDED(h)) h = CreateStreamOnHGlobal(nullptr, TRUE, &stream);
    if (SUCCEEDED(h)) h = wic_->CreateEncoder(GUID_ContainerFormatJpeg, nullptr, &enc);
    if (SUCCEEDED(h)) h = enc->Initialize(stream, WICBitmapEncoderNoCache);
    if (SUCCEEDED(h)) h = enc->CreateNewFrame(&cuadro, &props);
    if (SUCCEEDED(h)) {
      PROPBAG2 opcion{};
      opcion.pstrName = const_cast<LPOLESTR>(L"ImageQuality");
      VARIANT v;
      VariantInit(&v);
      v.vt = VT_R4;
      v.fltVal = static_cast<float>(calidad_) / 100.0f;
      props->Write(1, &opcion, &v);  // si no se puede, queda la calidad por defecto
      h = cuadro->Initialize(props);
    }
    if (SUCCEEDED(h)) h = cuadro->SetSize(static_cast<UINT>(ancho_), static_cast<UINT>(alto_));
    if (SUCCEEDED(h)) h = cuadro->WriteSource(bmp, nullptr);  // convierte a 24 bpp si hace falta
    if (SUCCEEDED(h)) h = cuadro->Commit();
    if (SUCCEEDED(h)) h = enc->Commit();
    if (SUCCEEDED(h)) {
      STATSTG st{};
      HGLOBAL mem = nullptr;
      h = stream->Stat(&st, STATFLAG_NONAME);
      if (SUCCEEDED(h)) h = GetHGlobalFromStream(stream, &mem);
      if (SUCCEEDED(h)) {
        const unsigned char* p = static_cast<const unsigned char*>(GlobalLock(mem));
        if (p) {
          jpeg.assign(p, p + st.cbSize.QuadPart);
          GlobalUnlock(mem);
        } else {
          h = E_FAIL;
        }
      }
    }
    soltar(props);
    soltar(cuadro);
    soltar(enc);
    soltar(stream);
    soltar(bmp);
    if (FAILED(h)) {
      error = hr("compresión JPEG con WIC", h);
      return false;
    }
    return true;
  }

  IMFMediaSource* fuente_ = nullptr;
  IMFSourceReader* lector_ = nullptr;
  IWICImagingFactory* wic_ = nullptr;
  std::string nombre_;
  int ancho_ = 0, alto_ = 0, calidad_ = 80;
  LONG paso_ = 0;
  std::vector<unsigned char> pixeles_;
};

}  // namespace

std::unique_ptr<Fuente> abrirCamara(const OpcionesCamara& op, std::string& error) {
  auto f = std::make_unique<FuenteMf>();
  if (!f->abrir(op, error)) return nullptr;
  return f;
}

void listarCamaras() {
  std::string error;
  if (!iniciarMf(error)) {
    std::printf("%s\n", error.c_str());
    return;
  }
  IMFActivate** lista = nullptr;
  UINT32 n = 0;
  HRESULT h = enumerar(&lista, &n);
  if (FAILED(h)) {
    std::printf("%s\n", hr("MFEnumDeviceSources", h).c_str());
    return;
  }
  for (UINT32 i = 0; i < n; ++i) {
    std::printf("%u  %s\n", i, nombreDe(lista[i]).c_str());
    lista[i]->Release();
  }
  CoTaskMemFree(lista);
  if (n == 0) std::printf("no hay cámaras (Media Foundation)\n");
}

#endif
