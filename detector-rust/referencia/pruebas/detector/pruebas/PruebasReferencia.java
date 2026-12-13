package detector.pruebas;

import static detector.pruebas.Comprobar.cierto;
import static detector.pruebas.Comprobar.prueba;
import static detector.pruebas.Comprobar.rechaza;

import cc4p1.nn.ConvLayer;
import cc4p1.nn.Layer;
import cc4p1.nn.MatOps;
import cc4p1.nn.Matriz;
import cc4p1.nn.Model;
import cc4p1.train.SoftmaxCrossEntropy;
import detector.golden.CasoGolden;
import detector.golden.Sintetico;
import detector.red.RedClase;
import detector.referencia.Caja;
import detector.referencia.Cubw;
import detector.referencia.DetectorReferencia;
import detector.referencia.Gris;
import detector.referencia.Imagenes;
import detector.referencia.ModeloDetector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;

/** Pruebas de la referencia. Argumento opcional: carpeta de los golden. */
public final class PruebasReferencia {
  /** Ejemplo de interfaces.md §7.4: embeddings 1×2×2, FLATTEN + LINEAR 4→2. */
  private static final String EJEMPLO_7_4 =
      "43 55 42 57 00 00 00 02 00 00 00 02 00 00 00 01 00 00 00 02 00 00 00 02 00 00 00 00 00 00 00 01 "
          + "00 00 00 01 00 00 00 02 00 00 00 02 00 00 00 00 00 00 00 03 00 00 00 04 00 00 00 02 3f 80 00 00 "
          + "00 00 00 00 00 00 00 00 3f 80 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 "
          + "00 00 00 00";

  private PruebasReferencia() {
  }

  public static void main(String[] args) throws IOException {
    prueba("ejemplo hexadecimal de interfaces.md §7.4", PruebasReferencia::ejemploHex);
    prueba("núcleos optimizados del framework = bucles originales", PruebasReferencia::nucleos);
    prueba("gradiente del framework por diferencias finitas", PruebasReferencia::diferenciasFinitas);
    prueba("celda convolucional = ventana clasificada con el framework", PruebasReferencia::celdaIgualVentana);
    prueba("media absorbida en el sesgo al exportar", PruebasReferencia::mediaAbsorbida);
    prueba("bilineal, redondeo y recorte con réplica", PruebasReferencia::bilineal);
    prueba("escalas", PruebasReferencia::escalas);
    prueba("NMS: orden, empates y límite estricto", PruebasReferencia::nms);
    prueba("modelos inválidos rechazados", PruebasReferencia::modelosInvalidos);
    prueba("casos límite (ALGORITMO.md §11)", PruebasReferencia::casosLimite);
    prueba("argumentos inválidos de detectar", PruebasReferencia::argumentos);
    Path golden = Paths.get(args.length > 0 ? args[0] : "../pruebas/golden");
    prueba("golden de " + golden, () -> golden(golden));
    Comprobar.terminar();
  }

  private static byte[] hex(String s) {
    String[] partes = s.trim().split("\\s+");
    byte[] r = new byte[partes.length];
    for (int i = 0; i < r.length; i++) {
      r[i] = (byte) Integer.parseInt(partes[i], 16);
    }
    return r;
  }

  private static void ejemploHex() {
    byte[] bytes = hex(EJEMPLO_7_4);
    Cubw m = Cubw.leer(bytes);
    cierto(m.tipoModelo == 2 && m.canales == 1 && m.alto == 2 && m.ancho == 2, "cabecera");
    cierto(m.normalizacion == 0 && m.salidaNormalizada == 1 && m.capaSalida == 1, "cabecera 2");
    cierto(m.capas.size() == 2 && m.capas.get(0).tipo == Cubw.APLANAR && m.capas.get(1).tipo == Cubw.LINEAL, "capas");
    Cubw.Capa l = m.capas.get(1);
    cierto(l.activacion == Cubw.IDENTIDAD && l.entradas == 4 && l.salidas == 2, "densa");
    cierto(Arrays.equals(l.pesos, new float[] {1, 0, 0, 1, 0, 0, 0, 0}), "pesos");
    cierto(Arrays.equals(m.escribir(), bytes), "al reescribir no salen los mismos bytes");
    Matriz r = RedClase.desdeCubw(m, new MatOps(1)).forward(new Matriz(new double[] {1, 2, 3, 4}, 1, 4));
    cierto(r.data.length == 2 && r.data[0] == 1 && r.data[1] == 2, "salida " + Arrays.toString(r.data));
    rechaza(() -> ModeloDetector.cargar(bytes), "un modelo de embeddings como detector");
  }

  private static Matriz azar(int filas, int columnas, Random r) {
    Matriz m = new Matriz(filas, columnas);
    for (int i = 0; i < m.data.length; i++) {
      m.data[i] = r.nextDouble() - 0.5;
    }
    return m;
  }

  private static void iguales(Matriz a, Matriz b, String que) {
    cierto(a.n_rows == b.n_rows && a.n_cols == b.n_cols, que + ": formas");
    for (int i = 0; i < a.data.length; i++) {
      cierto(Math.abs(a.data[i] - b.data[i]) < 1e-12, que + ": elemento " + i);
    }
  }

  private static Matriz productoIngenuo(Matriz a, Matriz b) {
    Matriz c = new Matriz(a.n_rows, b.n_cols);
    for (int i = 0; i < a.n_rows; i++) {
      for (int j = 0; j < b.n_cols; j++) {
        for (int k = 0; k < a.n_cols; k++) {
          c.data[i * c.n_cols + j] += a.data[i * a.n_cols + k] * b.data[k * b.n_cols + j];
        }
      }
    }
    return c;
  }

  private static void nucleos() {
    Random r = new Random(5);
    MatOps ops = new MatOps(1);
    MatOps muchos = new MatOps(3); // el camino original de im2col/col2im (con comprobación de límites)
    for (int[] t : new int[][] {{1, 5, 3}, {7, 9, 11}, {32, 256, 64}, {16, 9, 484}, {1, 512, 64}, {3, 2, 40}}) {
      Matriz a = azar(t[0], t[1], r);
      Matriz b = azar(t[1], t[2], r);
      iguales(ops.matMul(a, b), productoIngenuo(a, b), "matMul");
      Matriz bt = ops.transpose(b);
      iguales(ops.matMulBT(a, bt), productoIngenuo(a, b), "matMulBT");
      Matriz at = ops.transpose(a);
      iguales(ops.matMulAT(at, b), productoIngenuo(a, b), "matMulAT");
    }
    for (int[] t : new int[][] {{1, 24, 24, 3}, {16, 11, 11, 4}, {2, 5, 9, 2}}) {
      Matriz img = azar(t[0], t[1] * t[2], r);
      Matriz rapido = ops.im2col(img, t[0], t[1], t[2], t[3], 1, 0);
      iguales(rapido, muchos.im2col(img, t[0], t[1], t[2], t[3], 1, 0), "im2col");
      Matriz cols = azar(rapido.n_rows, rapido.n_cols, r);
      iguales(ops.col2im(cols, t[0], t[1], t[2], t[3], 1, 0), muchos.col2im(cols, t[0], t[1], t[2], t[3], 1, 0),
          "col2im");
    }
  }

  private static void diferenciasFinitas() {
    Model m = RedClase.construir("c3k3,p2,c4k3r1t,f,l8g,l2", 10, 10, 3, new MatOps(1));
    Random r = new Random(9);
    double[] x = new double[100];
    for (int i = 0; i < x.length; i++) {
      x[i] = r.nextDouble();
    }
    m.zeroGrad();
    Matriz logits = m.forward(new Matriz(x, 1, 100));
    m.backward(SoftmaxCrossEntropy.grad(logits, 1));
    m.accumulateGrad();
    double h = 1e-6;
    int comprobados = 0;
    for (Layer capa : m.getLayers()) {
      if (!capa.hasParams()) {
        continue;
      }
      Matriz[][] pares = {{capa.paramWeights(), capa.gradWeights()}, {capa.paramBias(), capa.gradBias()}};
      for (Matriz[] par : pares) {
        for (int n = 0; n < 6; n++) {
          int i = r.nextInt(par[0].data.length);
          double v = par[0].data[i];
          par[0].data[i] = v + h;
          double mas = SoftmaxCrossEntropy.loss(m.forward(new Matriz(x, 1, 100)), 1);
          par[0].data[i] = v - h;
          double menos = SoftmaxCrossEntropy.loss(m.forward(new Matriz(x, 1, 100)), 1);
          par[0].data[i] = v;
          double numerico = (mas - menos) / (2 * h);
          cierto(Math.abs(numerico - par[1].data[i]) < 1e-6 + 1e-4 * Math.abs(numerico),
              "gradiente numérico " + numerico + " frente a " + par[1].data[i]);
          comprobados++;
        }
      }
    }
    cierto(comprobados == 48, "parámetros comprobados " + comprobados);
  }

  /** Para redes sin relleno, cada celda del mapa es la clasificación de su ventana (interfaces.md §7.2). */
  private static void celdaIgualVentana() {
    Object[][] casos = {
        {RedClase.PARTIDA, 24, 24, 61, 47},
        {"c4k3,p2,c6k3,f,l12t,l2", 20, 16, 35, 52},
        {"c5k5s2g,p2s1,f,l2", 17, 21, 40, 41},
        {"f,l7,l2", 9, 11, 20, 20},
    };
    for (Object[] caso : casos) {
      int alto = (int) caso[1];
      int ancho = (int) caso[2];
      int altoImagen = (int) caso[3];
      int anchoImagen = (int) caso[4];
      Model original = RedClase.construir((String) caso[0], alto, ancho, 77, new MatOps(1));
      Cubw archivo = RedClase.aCubw(original, alto, ancho, 0, 40f, 1.25f, 0.3f);
      byte[] bytes = archivo.escribir();
      ModeloDetector modelo = ModeloDetector.cargar(bytes);
      Model clase = RedClase.desdeCubw(Cubw.leer(bytes), new MatOps(1));
      Random r = new Random(alto * 31L + ancho);
      double[] imagen = new double[altoImagen * anchoImagen];
      for (int i = 0; i < imagen.length; i++) {
        imagen[i] = r.nextDouble();
      }
      ModeloDetector.Mapa mapa = modelo.evaluar(imagen, altoImagen, anchoImagen);
      int celdas = mapa.alto * mapa.ancho;
      cierto(mapa.canales == 2 && celdas > 1, "mapa " + mapa.alto + "x" + mapa.ancho);
      int s = modelo.pasoTotal;
      for (int i = 0; i < mapa.alto; i++) {
        for (int j = 0; j < mapa.ancho; j++) {
          cierto(i * s + alto <= altoImagen && j * s + ancho <= anchoImagen, "celda fuera de la imagen");
          double[] ventana = new double[alto * ancho];
          for (int v = 0; v < alto; v++) {
            System.arraycopy(imagen, (i * s + v) * anchoImagen + j * s, ventana, v * ancho, ancho);
          }
          Matriz logits = clase.forward(new Matriz(ventana, 1, ventana.length));
          for (int k = 0; k < 2; k++) {
            double a = mapa.v[k * celdas + i * mapa.ancho + j];
            cierto(Math.abs(a - logits.data[k]) < 1e-9,
                caso[0] + " celda (" + i + "," + j + "): " + a + " frente a " + logits.data[k]);
          }
        }
      }
    }
  }

  private static void mediaAbsorbida() {
    for (String arquitectura : new String[] {RedClase.PARTIDA, "f,l9,l2"}) {
      Model m = RedClase.construir(arquitectura, 24, 24, 4, new MatOps(1));
      Model cargado = RedClase.desdeCubw(RedClase.aCubw(m, 24, 24, 0.5, 40f, 1.25f, 0.3f), new MatOps(1));
      byte[] muestra = Sintetico.muestra(true, 24, new Random(1));
      double[] centrada = new double[576];
      double[] cruda = new double[576];
      for (int i = 0; i < 576; i++) {
        cruda[i] = (muestra[i] & 0xFF) / 255.0;
        centrada[i] = cruda[i] - 0.5;
      }
      Matriz a = m.forward(new Matriz(centrada, 1, 576));
      Matriz b = cargado.forward(new Matriz(cruda, 1, 576));
      for (int k = 0; k < 2; k++) {
        cierto(Math.abs(a.data[k] - b.data[k]) < 1e-5, a.data[k] + " frente a " + b.data[k]);
      }
    }
  }

  private static void bilineal() {
    Gris g = new Gris(4, 2, new byte[] {10, 20, 30, 40, 50, 60, 70, (byte) 200});
    double[] igual = Imagenes.reducir(g, 4, 2);
    for (int i = 0; i < 8; i++) {
      cierto(igual[i] == (g.pixeles[i] & 0xFF), "mismo tamaño no es identidad");
    }
    // Al reducir a la mitad, los centros caen entre dos píxeles: promedio de cada bloque de 2×2.
    double[] mitad = Imagenes.reducir(g, 2, 1);
    cierto(mitad[0] == 35.0 && mitad[1] == 85.0, "mitad " + Arrays.toString(mitad));
    // Al ampliar, los bordes se recortan a [0, W−1].
    double[] doble = Imagenes.reducir(g, 8, 2);
    cierto(doble[0] == 10.0 && doble[1] == 12.5 && doble[7] == 40.0, "doble " + Arrays.toString(doble));
    cierto((Imagenes.redondear(2.5) & 0xFF) == 3 && (Imagenes.redondear(2.4999) & 0xFF) == 2
        && (Imagenes.redondear(300) & 0xFF) == 255 && Imagenes.redondear(-4) == 0, "redondeo");
    Gris q = Imagenes.cuadrado(g, -2, -1, 4);
    cierto(Arrays.equals(q.pixeles, new byte[] {10, 10, 10, 20, 10, 10, 10, 20, 50, 50, 50, 60, 50, 50, 50, 60}),
        "réplica " + Arrays.toString(q.pixeles));
    cierto(Imagenes.ladoRecorte(40, 40) == 48 && Imagenes.ladoRecorte(10, 25) == 30
        && Imagenes.ladoRecorte(63, 62) == 76, "lado del recorte");
  }

  private static byte[] modeloMinimo(float cara, float factor, float iou) {
    Model m = RedClase.construir("f,l2", 24, 24, 1, new MatOps(1));
    return RedClase.aCubw(m, 24, 24, 0, cara, factor, iou).escribir();
  }

  private static void escalas() {
    DetectorReferencia d = DetectorReferencia.cargar(modeloMinimo(40f, 1.25f, 0.3f));
    List<DetectorReferencia.Escala> e = d.escalas(640, 480);
    // 40, 50, 62,5, …, 465,7: doce escalas; la primera reduce 640×480 por 0,6.
    cierto(e.size() == 12, "número de escalas " + e.size());
    cierto(e.get(0).rw == 384 && e.get(0).rh == 288, "primera " + e.get(0).rw + "x" + e.get(0).rh);
    cierto(e.get(1).rw == 307 && e.get(1).rh == 230, "segunda " + e.get(1).rw + "x" + e.get(1).rh);
    cierto(d.escalas(39, 500).isEmpty(), "frame chico");
    cierto(d.detectar(new Gris(39, 39), 0f, 10).isEmpty(), "frame chico: 0 cajas");
    cierto(d.escalas(40, 40).size() == 1, "frame justo de 40");
  }

  private static void nms() {
    Caja a = new Caja(0, 0, 10, 10, 0.9f, 0, 0, 0, 0);
    Caja b = new Caja(0, 0, 10, 10, 0.9f, 1, 1, 1, 1);
    Caja c = new Caja(5, 0, 10, 10, 0.95f, 0, 0, 0, 0);
    Caja d = new Caja(100, 100, 10, 10, 0.5f, 0, 0, 0, 0);
    List<Caja> r = DetectorReferencia.nms(Arrays.asList(a, b, d, c), 0.3, 10, null);
    // c gana; IoU(c, a) = 1/3 > 0,3 elimina a y b.
    cierto(r.size() == 2 && r.get(0) == c && r.get(1) == d, "resultado " + r);
    r = DetectorReferencia.nms(Arrays.asList(a, b, d, c), 0.5, 10, null);
    cierto(r.size() == 3 && r.get(1) == a, "empate: queda la primera generada " + r);
    // IoU exactamente igual al límite no elimina.
    r = DetectorReferencia.nms(Arrays.asList(c, a), 50.0 / 150.0, 10, null);
    cierto(r.size() == 2, "límite estricto " + r);
    cierto(DetectorReferencia.nms(Arrays.asList(a, d), 0.3, 1, null).size() == 1, "máximo de cajas");
    cierto(DetectorReferencia.nms(new ArrayList<>(), 0.3, 5, null).isEmpty(), "lista vacía");
  }

  private static void modelosInvalidos() {
    byte[] bueno = modeloMinimo(40f, 1.25f, 0.3f);
    ModeloDetector.cargar(bueno);
    ModeloDetector.cargar(modeloMinimo(8f, 1.05f, 0f));
    ModeloDetector.cargar(modeloMinimo(1920f, 4f, 1f));
    rechaza(() -> ModeloDetector.cargar(modeloMinimo(7.9f, 1.25f, 0.3f)), "caraMínPx chica");
    rechaza(() -> ModeloDetector.cargar(modeloMinimo(Float.NaN, 1.25f, 0.3f)), "caraMínPx NaN");
    rechaza(() -> ModeloDetector.cargar(modeloMinimo(40f, 1.0f, 0.3f)), "factorEscala 1");
    rechaza(() -> ModeloDetector.cargar(modeloMinimo(40f, 1.25f, 1.5f)), "nmsIoU 1,5");
    rechaza(() -> ModeloDetector.cargar(Arrays.copyOf(bueno, bueno.length - 1)), "truncado");
    rechaza(() -> ModeloDetector.cargar(Arrays.copyOf(bueno, bueno.length + 1)), "bytes sobrantes");
    byte[] magia = bueno.clone();
    magia[0] = 'X';
    rechaza(() -> ModeloDetector.cargar(magia), "magia");
    byte[] version = bueno.clone();
    version[7] = 1;
    rechaza(() -> ModeloDetector.cargar(version), "versión 1");
    rechaza(() -> {
      Cubw m = Cubw.leer(bueno);
      m.capas.get(1).pesos[3] = Float.POSITIVE_INFINITY;
      ModeloDetector.desde(m);
    }, "peso infinito");
    rechaza(() -> {
      Cubw m = Cubw.leer(bueno);
      m.capaSalida = 2;
      ModeloDetector.desde(m);
    }, "capaSalida fuera de rango");
    rechaza(() -> {
      Cubw m = Cubw.leer(bueno);
      m.capaSalida = 0; // salida del FLATTEN: 576 valores
      ModeloDetector.desde(m);
    }, "salida que no son 2 logits");
    rechaza(() -> {
      Cubw m = Cubw.leer(bueno);
      m.capas.remove(0);
      m.capaSalida = 0;
      ModeloDetector.desde(m);
    }, "LINEAR sin FLATTEN");
    rechaza(() -> {
      Cubw m = Cubw.leer(bueno);
      m.alto = 25;
      ModeloDetector.desde(m);
    }, "formas incoherentes");
    rechaza(() -> {
      Cubw m = Cubw.leer(bueno);
      m.salidaNormalizada = 1;
      ModeloDetector.desde(m);
    }, "salidaNormalizada 1");
  }

  /** ALGORITMO.md §11. */
  private static void casosLimite() {
    Model m = RedClase.construir("c4k3r2,f,l2", 8, 8, 1, new MatOps(1));
    byte[] conRelleno = RedClase.aCubw(m, 8, 8, 0, 40f, 1.25f, 0.3f).escribir();
    ModeloDetector.cargar(conRelleno); // relleno 2 < k 3
    rechaza(() -> {
      Model malo = RedClase.construir("c4k3r3,f,l2", 8, 8, 1, new MatOps(1));
      ModeloDetector.desde(RedClase.aCubw(malo, 8, 8, 0, 40f, 1.25f, 0.3f));
    }, "relleno >= k");
    rechaza(() -> {
      Cubw c = Cubw.leer(modeloMinimo(40f, 1.25f, 0.3f));
      c.capas.add(1, Cubw.Capa.aplanar());
      c.capaSalida = 2;
      ModeloDetector.desde(c);
    }, "FLATTEN sobre un tensor plano");

    // Salida convolucional 2×1×1, con y sin FLATTEN detrás.
    Model conv = RedClase.construir("c2k8i", 8, 8, 2, new MatOps(1));
    Cubw c = RedClase.aCubw(conv, 8, 8, 0, 16f, 1.25f, 0.3f);
    cierto(ModeloDetector.desde(c).evaluar(new double[100], 10, 10).ancho == 3, "salida convolucional 2×1×1");
    c.capas.add(Cubw.Capa.aplanar());
    c.capaSalida = 1;
    ModeloDetector.desde(c);

    // Un FLATTEN de salida que no viene de 2×1×1 se rechaza aunque tenga 2 valores (1×1×2).
    rechaza(() -> {
      Cubw d = Cubw.leer(modeloMinimo(40f, 1.25f, 0.3f));
      d.alto = 8;
      d.ancho = 9;
      d.capas.clear();
      d.capas.add(Cubw.Capa.maxpool(1, 8, 9, 8, 1));
      d.capas.add(Cubw.Capa.aplanar());
      d.capaSalida = 1;
      ModeloDetector.desde(d);
    }, "FLATTEN de salida sin densa");

    rellenoSobreLaImagenCompleta(Cubw.leer(conRelleno));
  }

  /**
   * El relleno rodea la imagen reducida completa, no cada ventana: el mapa es el de la convolución del
   * framework sobre toda la imagen seguida de la densa sobre cada bloque de 10×10 rasgos.
   */
  private static void rellenoSobreLaImagenCompleta(Cubw archivo) {
    Cubw.Capa conv = archivo.capas.get(0);
    Cubw.Capa densa = archivo.capas.get(2);
    ConvLayer entera = new ConvLayer(1, 16, 16, 4, 3, 1, 2, MatOps.Activation.RELU, new MatOps(1));
    for (int i = 0; i < conv.pesos.length; i++) {
      entera.getKernel().data[i] = conv.pesos[i];
    }
    for (int i = 0; i < conv.sesgos.length; i++) {
      entera.getBias().data[i] = conv.sesgos[i];
    }
    Random r = new Random(8);
    double[] imagen = new double[16 * 16];
    for (int i = 0; i < imagen.length; i++) {
      imagen[i] = r.nextDouble();
    }
    Matriz rasgos = entera.forward(new Matriz(imagen, 1, 256)); // 4 × 18×18
    ModeloDetector.Mapa mapa = ModeloDetector.desde(archivo).evaluar(imagen, 16, 16);
    cierto(mapa.ancho == 9 && mapa.alto == 9, "mapa con relleno " + mapa.ancho + "x" + mapa.alto);
    for (int i = 0; i < 9; i++) {
      for (int j = 0; j < 9; j++) {
        for (int o = 0; o < 2; o++) {
          double v = densa.sesgos[o];
          for (int c = 0; c < 4; c++) {
            for (int y = 0; y < 10; y++) {
              for (int x = 0; x < 10; x++) {
                v += densa.pesos[((c * 10 + y) * 10 + x) * 2 + o] * rasgos.data[c * 324 + (i + y) * 18 + j + x];
              }
            }
          }
          cierto(Math.abs(v - mapa.v[(o * 9 + i) * 9 + j]) < 1e-9, "relleno, celda (" + i + "," + j + ")");
        }
      }
    }
  }

  private static void argumentos() {
    DetectorReferencia d = DetectorReferencia.cargar(modeloMinimo(40f, 1.25f, 0.3f));
    rechaza(() -> d.detectar(new Gris(64, 64), Float.NaN, 4), "umbral NaN");
    rechaza(() -> d.detectar(new Gris(1921, 8), 0.5f, 4), "ancho 1921");
    rechaza(() -> d.detectar(new Gris(1100, 1100), 0.5f, 4), "lado menor 1100");
    cierto(d.detectar(new Gris(64, 64), 0f, 0).isEmpty(), "max_cajas 0");
  }

  private static void golden(Path carpeta) throws IOException {
    List<Path> casos = new ArrayList<>();
    try (Stream<Path> s = Files.list(carpeta)) {
      s.filter(Files::isDirectory).sorted().forEach(casos::add);
    }
    cierto(casos.size() >= 6, "faltan casos golden en " + carpeta);
    boolean vacio = false;
    for (Path caso : casos) {
      CasoGolden g = CasoGolden.leer(caso);
      String error = g.comprobar();
      cierto(error.isEmpty(), caso.getFileName() + ": " + error);
      vacio |= g.cajas.isEmpty();
    }
    cierto(vacio, "falta un caso sin cajas");
  }
}
