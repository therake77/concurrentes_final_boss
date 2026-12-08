package detector.referencia;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Archivo de pesos CUBW v2 (interfaces.md §7): lectura y escritura del formato, sin interpretar la red.
 * Las reglas propias del detector (ALGORITMO.md §1) las aplica {@link ModeloDetector}.
 *
 * <p>Todo big-endian. La lectura rechaza (con {@link IllegalArgumentException}) archivos truncados, con
 * bytes sobrantes, tipos o activaciones desconocidos y tamaños absurdos.
 */
public final class Cubw {
  public static final int LINEAL = 0;
  public static final int CONV = 1;
  public static final int APLANAR = 2;
  public static final int MAXPOOL = 3;

  public static final int RELU = 0;
  public static final int SIGMOIDE = 1;
  public static final int TANH = 2;
  public static final int IDENTIDAD = 3;

  private static final int MAX_DIM = 1 << 16;
  private static final int MAX_CAPAS = 1024;
  private static final long MAX_ELEMENTOS = 1L << 26;

  /** Una capa tal como está en el archivo. Los campos que no aplican al tipo quedan en 0 o null. */
  public static final class Capa {
    public int tipo;
    public int activacion;
    // CONV y MAXPOOL
    public int canales;
    public int alto;
    public int ancho;
    public int k;
    public int paso;
    // CONV
    public int salidas;
    public int relleno;
    // LINEAL
    public int entradas;
    /** CONV: [salidas][canales][k][k]; LINEAL: [entradas][salidas]. */
    public float[] pesos;
    public float[] sesgos;

    public static Capa conv(int activacion, int canales, int alto, int ancho, int salidas, int k, int paso,
        int relleno, float[] pesos, float[] sesgos) {
      Capa c = new Capa();
      c.tipo = CONV;
      c.activacion = activacion;
      c.canales = canales;
      c.alto = alto;
      c.ancho = ancho;
      c.salidas = salidas;
      c.k = k;
      c.paso = paso;
      c.relleno = relleno;
      c.pesos = pesos;
      c.sesgos = sesgos;
      return c;
    }

    public static Capa lineal(int activacion, int entradas, int salidas, float[] pesos, float[] sesgos) {
      Capa c = new Capa();
      c.tipo = LINEAL;
      c.activacion = activacion;
      c.entradas = entradas;
      c.salidas = salidas;
      c.pesos = pesos;
      c.sesgos = sesgos;
      return c;
    }

    public static Capa maxpool(int canales, int alto, int ancho, int k, int paso) {
      Capa c = new Capa();
      c.tipo = MAXPOOL;
      c.canales = canales;
      c.alto = alto;
      c.ancho = ancho;
      c.k = k;
      c.paso = paso;
      return c;
    }

    public static Capa aplanar() {
      Capa c = new Capa();
      c.tipo = APLANAR;
      return c;
    }
  }

  public int tipoModelo;
  public int canales;
  public int alto;
  public int ancho;
  public int normalizacion;
  public int salidaNormalizada;
  public int capaSalida;
  public float caraMinPx;
  public float factorEscala;
  public float nmsIoU;
  public final List<Capa> capas = new ArrayList<>();

  public static Cubw leer(byte[] datos) {
    ByteBuffer b = ByteBuffer.wrap(datos); // big-endian por defecto
    if (b.remaining() < 8 || b.get() != 'C' || b.get() != 'U' || b.get() != 'B' || b.get() != 'W') {
      throw new IllegalArgumentException("CUBW: magia incorrecta");
    }
    int version = entero(b);
    if (version != 2) {
      throw new IllegalArgumentException("CUBW: versión incompatible " + version);
    }
    Cubw m = new Cubw();
    m.tipoModelo = entero(b);
    if (m.tipoModelo != 1 && m.tipoModelo != 2) {
      throw new IllegalArgumentException("CUBW: tipoModelo desconocido " + m.tipoModelo);
    }
    m.canales = dimension(b, "canales");
    m.alto = dimension(b, "alto");
    m.ancho = dimension(b, "ancho");
    m.normalizacion = entero(b);
    m.salidaNormalizada = entero(b);
    m.capaSalida = entero(b);
    if (m.tipoModelo == 1) {
      m.caraMinPx = flotante(b);
      m.factorEscala = flotante(b);
      m.nmsIoU = flotante(b);
    }
    int n = entero(b);
    if (n < 1 || n > MAX_CAPAS) {
      throw new IllegalArgumentException("CUBW: número de capas fuera de rango " + n);
    }
    for (int i = 0; i < n; i++) {
      m.capas.add(leerCapa(b));
    }
    if (b.hasRemaining()) {
      throw new IllegalArgumentException("CUBW: bytes sobrantes al final: " + b.remaining());
    }
    return m;
  }

  private static Capa leerCapa(ByteBuffer b) {
    int tipo = entero(b);
    switch (tipo) {
      case CONV: {
        int act = activacion(b);
        int canales = dimension(b, "canales");
        int alto = dimension(b, "alto");
        int ancho = dimension(b, "ancho");
        int salidas = dimension(b, "salidas");
        int k = dimension(b, "k");
        int paso = dimension(b, "paso");
        int relleno = entero(b);
        if (relleno < 0 || relleno > MAX_DIM) {
          throw new IllegalArgumentException("CUBW: relleno fuera de rango " + relleno);
        }
        long nPesos = (long) salidas * canales;
        if (nPesos > MAX_ELEMENTOS || nPesos * k > MAX_ELEMENTOS) {
          throw new IllegalArgumentException("CUBW: capa demasiado grande");
        }
        float[] w = flotantes(b, nPesos * k * k);
        float[] s = flotantes(b, salidas);
        return Capa.conv(act, canales, alto, ancho, salidas, k, paso, relleno, w, s);
      }
      case LINEAL: {
        int act = activacion(b);
        int entradas = dimension(b, "entradas");
        int salidas = dimension(b, "salidas");
        float[] w = flotantes(b, (long) entradas * salidas);
        float[] s = flotantes(b, salidas);
        return Capa.lineal(act, entradas, salidas, w, s);
      }
      case MAXPOOL: {
        int canales = dimension(b, "canales");
        int alto = dimension(b, "alto");
        int ancho = dimension(b, "ancho");
        int k = dimension(b, "k");
        int paso = dimension(b, "paso");
        return Capa.maxpool(canales, alto, ancho, k, paso);
      }
      case APLANAR:
        return Capa.aplanar();
      default:
        throw new IllegalArgumentException("CUBW: tipo de capa desconocido " + tipo);
    }
  }

  private static int entero(ByteBuffer b) {
    if (b.remaining() < 4) {
      throw new IllegalArgumentException("CUBW: archivo truncado");
    }
    return b.getInt();
  }

  private static float flotante(ByteBuffer b) {
    return Float.intBitsToFloat(entero(b));
  }

  private static int dimension(ByteBuffer b, String campo) {
    int v = entero(b);
    if (v <= 0 || v > MAX_DIM) {
      throw new IllegalArgumentException("CUBW: campo fuera de rango: " + campo + " = " + v);
    }
    return v;
  }

  private static int activacion(ByteBuffer b) {
    int a = entero(b);
    if (a < RELU || a > IDENTIDAD) {
      throw new IllegalArgumentException("CUBW: activación desconocida " + a);
    }
    return a;
  }

  private static float[] flotantes(ByteBuffer b, long n) {
    if (n > MAX_ELEMENTOS || b.remaining() < n * 4) {
      throw new IllegalArgumentException("CUBW: archivo truncado o capa demasiado grande");
    }
    float[] v = new float[(int) n];
    b.asFloatBuffer().get(v);
    b.position(b.position() + (int) n * 4);
    return v;
  }

  public byte[] escribir() {
    try {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      DataOutputStream o = new DataOutputStream(bytes);
      o.write(new byte[] {'C', 'U', 'B', 'W'});
      o.writeInt(2);
      o.writeInt(tipoModelo);
      o.writeInt(canales);
      o.writeInt(alto);
      o.writeInt(ancho);
      o.writeInt(normalizacion);
      o.writeInt(salidaNormalizada);
      o.writeInt(capaSalida);
      if (tipoModelo == 1) {
        o.writeFloat(caraMinPx);
        o.writeFloat(factorEscala);
        o.writeFloat(nmsIoU);
      }
      o.writeInt(capas.size());
      for (Capa c : capas) {
        o.writeInt(c.tipo);
        if (c.tipo == CONV) {
          o.writeInt(c.activacion);
          o.writeInt(c.canales);
          o.writeInt(c.alto);
          o.writeInt(c.ancho);
          o.writeInt(c.salidas);
          o.writeInt(c.k);
          o.writeInt(c.paso);
          o.writeInt(c.relleno);
        } else if (c.tipo == LINEAL) {
          o.writeInt(c.activacion);
          o.writeInt(c.entradas);
          o.writeInt(c.salidas);
        } else if (c.tipo == MAXPOOL) {
          o.writeInt(c.canales);
          o.writeInt(c.alto);
          o.writeInt(c.ancho);
          o.writeInt(c.k);
          o.writeInt(c.paso);
        }
        if (c.pesos != null) {
          for (float v : c.pesos) {
            o.writeFloat(v);
          }
          for (float v : c.sesgos) {
            o.writeFloat(v);
          }
        }
      }
      o.flush();
      return bytes.toByteArray();
    } catch (IOException e) {
      throw new UncheckedIOException(e); // un ByteArrayOutputStream no falla
    }
  }
}
