package detector.entrenamiento;

import cc4p1.nn.Layer;
import cc4p1.nn.MatOps;
import cc4p1.nn.Matriz;
import cc4p1.nn.Model;
import cc4p1.train.SGD;
import cc4p1.train.SoftmaxCrossEntropy;
import detector.red.RedClase;
import detector.referencia.Cubw;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * SGD con momento y decaimiento sobre el framework de clase, con paralelismo de datos.
 *
 * <p><b>Hilos.</b> El hilo principal baraja, reparte, reduce los gradientes y actualiza los pesos;
 * {@code hilos} hilos fijos calculan. Cada lote se parte en {@code fragmentos} trozos y cada trozo tiene su
 * réplica de la red (pesos compartidos, cachés y acumuladores propios), con {@code MatOps(1)}.
 *
 * <p><b>Candados.</b> No hay: mientras los trabajadores corren, los pesos solo se leen y cada tarea escribe
 * únicamente en su réplica; el hilo principal escribe los pesos solo cuando {@code invokeAll} ya terminó.
 * {@code invokeAll} da la relación de "ocurre antes" en los dos sentidos.
 *
 * <p><b>Reproducibilidad.</b> El reparto y la suma de gradientes dependen de {@code fragmentos}, no de
 * {@code hilos}, y el azar sale de (semilla, época, posición): con la misma semilla y los mismos fragmentos se
 * obtienen los mismos pesos con cualquier número de hilos, y reanudar un checkpoint es exacto.
 */
public final class Entrenador implements AutoCloseable {
  public static final class Config {
    public String arquitectura = RedClase.PARTIDA;
    public int lote = 128;
    public double momento = 0.9;
    public double decaimiento = 5e-4;
    public int hilos = 8;
    public int fragmentos = 8;
    public long semilla = 1;
    public double pesoCara = 1.0;
    /** Negativos por positivo en cada época (balance de clases); 0 = usar todos. */
    public double negativosPorPositivo = 3.0;
    public boolean aumentos = true;
    public int desplazamiento = 2;
    public double brillo = 0.15;
    public double zoom = 0.0;
    /** La red entrena con píxel/255 − media; al exportar se absorbe en los sesgos. */
    public double media = 0.5;
  }

  public static final class Estadistica {
    public int muestras;
    public int positivos;
    public double perdida;
    public double exactitud;
    public double segundos;
  }

  /** Estado de un fragmento: solo lo toca la tarea que lo está procesando. */
  private final class Fragmento {
    final Model replica;
    final double[] entrada;
    double perdida;
    int aciertos;

    Fragmento() {
      replica = modelo.replica(new MatOps(1));
      entrada = new double[alto * ancho];
    }
  }

  private final Config c;
  private final int alto;
  private final int ancho;
  private final Cubs base;
  private final Cubs mineria;
  private final int[] positivos;
  private final int[] negativos;
  private final Model modelo;
  private final SGD sgd;
  private final ExecutorService hilos;
  private final List<Fragmento> fragmentos = new ArrayList<>();

  /**
   * @param base conjunto principal; sus positivos se usan en cada época y sus negativos rotan
   * @param mineria negativos minados que se usan en todas las épocas, o null
   */
  public Entrenador(Config c, Cubs base, Cubs mineria) {
    if (c.lote < 1 || c.hilos < 1 || c.fragmentos < 1) {
      throw new IllegalArgumentException("lote, hilos y fragmentos deben ser positivos");
    }
    this.c = c;
    this.base = base;
    this.mineria = mineria;
    this.alto = base.alto;
    this.ancho = base.ancho;
    if (mineria != null && (mineria.alto != alto || mineria.ancho != ancho)) {
      throw new IllegalArgumentException("la minería tiene otro tamaño de muestra");
    }
    int np = base.positivos();
    positivos = new int[np];
    negativos = new int[base.n - np];
    for (int i = 0, p = 0, n = 0; i < base.n; i++) {
      if (base.etiquetas[i] == 1) {
        positivos[p++] = i;
      } else {
        negativos[n++] = i;
      }
    }
    if (np == 0) {
      throw new IllegalArgumentException("no hay positivos");
    }
    mezclar(negativos, new SplittableRandom(c.semilla ^ 0x5eedL));
    modelo = RedClase.construir(c.arquitectura, alto, ancho, (int) c.semilla, new MatOps(1));
    sgd = new SGD(c.momento, c.decaimiento);
    hilos = Executors.newFixedThreadPool(c.hilos, r -> {
      Thread t = new Thread(r, "entrenador");
      t.setDaemon(true);
      return t;
    });
    for (int i = 0; i < c.fragmentos; i++) {
      fragmentos.add(new Fragmento());
    }
  }

  public Model modelo() {
    return modelo;
  }

  @Override
  public void close() {
    hilos.shutdownNow();
  }

  private static void mezclar(int[] v, SplittableRandom r) {
    for (int i = v.length - 1; i > 0; i--) {
      int j = r.nextInt(i + 1);
      int t = v[i];
      v[i] = v[j];
      v[j] = t;
    }
  }

  /**
   * Muestras de una época, barajadas. Un índice {@code >= 0} es de {@code base}; {@code ~i} (negativo) es la
   * muestra i de la minería.
   */
  int[] muestrasDeEpoca(int epoca) {
    int minados = mineria == null ? 0 : mineria.n;
    int cuantosNeg = negativos.length;
    if (c.negativosPorPositivo > 0) {
      long deseados = Math.round(c.negativosPorPositivo * positivos.length) - minados;
      cuantosNeg = (int) Math.min(negativos.length, Math.max(positivos.length, deseados));
    }
    int[] r = new int[positivos.length + cuantosNeg + minados];
    int k = 0;
    for (int i : positivos) {
      r[k++] = i;
    }
    if (cuantosNeg > 0) {
      // Ventana rotativa sobre los negativos ya barajados: a lo largo de las épocas se usan todos.
      long inicio = (long) (epoca - 1) * cuantosNeg % negativos.length;
      for (int i = 0; i < cuantosNeg; i++) {
        r[k++] = negativos[(int) ((inicio + i) % negativos.length)];
      }
    }
    for (int i = 0; i < minados; i++) {
      r[k++] = ~i;
    }
    mezclar(r, new SplittableRandom(c.semilla * 1_000_003L + epoca));
    return r;
  }

  /** Espejo, desplazamiento, brillo y (opcional) zoom, replicando bordes; deja píxel/255 − media. */
  static void preparar(byte[] pixeles, int alto, int ancho, double media, double[] salida, SplittableRandom r,
      Config c) {
    if (r == null) {
      for (int i = 0; i < salida.length; i++) {
        salida[i] = (pixeles[i] & 0xFF) / 255.0 - media;
      }
      return;
    }
    boolean espejo = r.nextBoolean();
    int dx = r.nextInt(2 * c.desplazamiento + 1) - c.desplazamiento;
    int dy = r.nextInt(2 * c.desplazamiento + 1) - c.desplazamiento;
    double brillo = 1 + (2 * r.nextDouble() - 1) * c.brillo;
    double zoom = 1 + (2 * r.nextDouble() - 1) * c.zoom;
    double cx = (ancho - 1) / 2.0;
    double cy = (alto - 1) / 2.0;
    for (int v = 0; v < alto; v++) {
      double sy = Math.max(0, Math.min(alto - 1, cy + (v - cy) * zoom + dy));
      int y0 = (int) sy;
      int y1 = Math.min(y0 + 1, alto - 1);
      double fy = sy - y0;
      for (int u = 0; u < ancho; u++) {
        int um = espejo ? ancho - 1 - u : u;
        double sx = Math.max(0, Math.min(ancho - 1, cx + (um - cx) * zoom + dx));
        int x0 = (int) sx;
        int x1 = Math.min(x0 + 1, ancho - 1);
        double fx = sx - x0;
        double p = (1 - fy) * ((1 - fx) * (pixeles[y0 * ancho + x0] & 0xFF) + fx * (pixeles[y0 * ancho + x1] & 0xFF))
            + fy * ((1 - fx) * (pixeles[y1 * ancho + x0] & 0xFF) + fx * (pixeles[y1 * ancho + x1] & 0xFF));
        p = Math.min(255, p * brillo);
        salida[v * ancho + u] = p / 255.0 - media;
      }
    }
  }

  /** Una época de SGD por mini-lotes con la tasa dada. {@code epoca} se cuenta desde 1. */
  public Estadistica epoca(int epoca, double tasa) {
    long inicio = System.nanoTime();
    int[] orden = muestrasDeEpoca(epoca);
    Estadistica e = new Estadistica();
    e.muestras = orden.length;
    int aciertos = 0;
    for (int ini = 0; ini < orden.length; ini += c.lote) {
      final int desde = ini;
      final int cuantas = Math.min(c.lote, orden.length - ini);
      List<Callable<Void>> tareas = new ArrayList<>();
      for (int f = 0; f < fragmentos.size(); f++) {
        final Fragmento fr = fragmentos.get(f);
        final int a = desde + (int) ((long) f * cuantas / fragmentos.size());
        final int b = desde + (int) ((long) (f + 1) * cuantas / fragmentos.size());
        tareas.add(() -> {
          gradientes(fr, orden, a, b, epoca);
          return null;
        });
      }
      ejecutar(tareas);
      for (Fragmento fr : fragmentos) {
        e.perdida += fr.perdida;
        aciertos += fr.aciertos;
      }
      aplicar(cuantas, tasa);
    }
    for (int i : orden) {
      e.positivos += i >= 0 ? base.etiquetas[i] : 0;
    }
    e.perdida /= orden.length;
    e.exactitud = aciertos / (double) orden.length;
    e.segundos = (System.nanoTime() - inicio) / 1e9;
    return e;
  }

  /** Suma de gradientes de un fragmento del lote (la corre un hilo trabajador). */
  private void gradientes(Fragmento f, int[] orden, int a, int b, int epoca) {
    f.replica.zeroGrad();
    f.perdida = 0;
    f.aciertos = 0;
    for (int k = a; k < b; k++) {
      int i = orden[k];
      byte[] pixeles = i >= 0 ? base.muestra(i) : mineria.muestra(~i);
      int etiqueta = i >= 0 ? base.etiquetas[i] : 0;
      SplittableRandom azar = c.aumentos ? new SplittableRandom(c.semilla * 31 + epoca * 100_000_007L + k) : null;
      preparar(pixeles, alto, ancho, c.media, f.entrada, azar, c);
      Matriz logits = f.replica.forward(new Matriz(f.entrada, 1, f.entrada.length));
      Matriz g = SoftmaxCrossEntropy.grad(logits, etiqueta);
      if (etiqueta == 1 && c.pesoCara != 1.0) {
        g.data[0] *= c.pesoCara;
        g.data[1] *= c.pesoCara;
      }
      f.replica.backward(g);
      f.replica.accumulateGrad();
      f.perdida += SoftmaxCrossEntropy.loss(logits, etiqueta);
      f.aciertos += SoftmaxCrossEntropy.argmax(logits) == etiqueta ? 1 : 0;
    }
  }

  /** Reduce los acumuladores (en orden de fragmento), promedia y da un paso de SGD. Hilo principal. */
  private void aplicar(int cuantas, double tasa) {
    List<Layer> capas = modelo.getLayers();
    for (int i = 0; i < capas.size(); i++) {
      Layer capa = capas.get(i);
      if (!capa.hasParams()) {
        continue;
      }
      capa.zeroGrad();
      Matriz gw = capa.gradWeights();
      Matriz gb = capa.gradBias();
      for (Fragmento f : fragmentos) {
        sumar(gw.data, f.replica.getLayers().get(i).gradWeights().data);
        sumar(gb.data, f.replica.getLayers().get(i).gradBias().data);
      }
      for (int k = 0; k < gw.data.length; k++) {
        gw.data[k] /= cuantas;
      }
      for (int k = 0; k < gb.data.length; k++) {
        gb.data[k] /= cuantas;
      }
      sgd.step(capa.paramWeights(), gw, tasa);
      sgd.step(capa.paramBias(), gb, tasa);
    }
  }

  private static void sumar(double[] destino, double[] origen) {
    for (int i = 0; i < destino.length; i++) {
      destino[i] += origen[i];
    }
  }

  private void ejecutar(List<Callable<Void>> tareas) {
    try {
      for (Future<Void> f : hilos.invokeAll(tareas)) {
        f.get();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("entrenamiento interrumpido", e);
    } catch (ExecutionException e) {
      throw new IllegalStateException("falló un hilo del entrenador", e.getCause());
    }
  }

  /** Diferencia de logits l1 − l0 de cada muestra, sin aumentos, en paralelo. */
  public double[] diferencias(Cubs conjunto) {
    if (conjunto.alto != alto || conjunto.ancho != ancho) {
      throw new IllegalArgumentException("el conjunto tiene otro tamaño de muestra");
    }
    double[] r = new double[conjunto.n];
    List<Callable<Void>> tareas = new ArrayList<>();
    for (int f = 0; f < fragmentos.size(); f++) {
      final Fragmento fr = fragmentos.get(f);
      final int a = (int) ((long) f * conjunto.n / fragmentos.size());
      final int b = (int) ((long) (f + 1) * conjunto.n / fragmentos.size());
      tareas.add(() -> {
        for (int i = a; i < b; i++) {
          preparar(conjunto.muestra(i), alto, ancho, c.media, fr.entrada, null, c);
          Matriz logits = fr.replica.forward(new Matriz(fr.entrada, 1, fr.entrada.length));
          r[i] = logits.data[1] - logits.data[0];
        }
        return null;
      });
    }
    ejecutar(tareas);
    return r;
  }

  /** La red como detector CUBW v2, con los logits divididos por {@code temperatura} (1 = sin cambio). */
  public Cubw exportar(float caraMinPx, float factorEscala, float nmsIoU, double temperatura) {
    Cubw m = RedClase.aCubw(modelo, alto, ancho, c.media, caraMinPx, factorEscala, nmsIoU);
    if (temperatura != 1.0) {
      Cubw.Capa salida = m.capas.get(m.capaSalida);
      for (int i = 0; i < salida.pesos.length; i++) {
        salida.pesos[i] = (float) (salida.pesos[i] / temperatura);
      }
      for (int i = 0; i < salida.sesgos.length; i++) {
        salida.sesgos[i] = (float) (salida.sesgos[i] / temperatura);
      }
    }
    return m;
  }

  /** Checkpoint en double (pesos y velocidades del optimizador), suficiente para reanudar sin diferencias. */
  public void guardar(Path archivo, int epoca, double mejor) throws IOException {
    Path temporal = archivo.resolveSibling(archivo.getFileName() + ".tmp");
    try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temporal)))) {
      out.writeInt(0x44434B50); // "DCKP"
      out.writeInt(1);
      out.writeUTF(c.arquitectura);
      out.writeInt(alto);
      out.writeInt(ancho);
      out.writeDouble(c.media);
      out.writeLong(c.semilla);
      out.writeInt(c.fragmentos);
      out.writeInt(epoca);
      out.writeDouble(mejor);
      for (Matriz m : parametros()) {
        out.writeInt(m.data.length);
        for (double v : m.data) {
          out.writeDouble(v);
        }
        for (double v : sgd.velocidad(m)) {
          out.writeDouble(v);
        }
      }
    }
    Files.move(temporal, archivo, StandardCopyOption.REPLACE_EXISTING);
  }

  /** @return {época guardada, mejor métrica guardada} */
  public double[] reanudar(Path archivo) throws IOException {
    try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(archivo)))) {
      if (in.readInt() != 0x44434B50 || in.readInt() != 1) {
        throw new IOException(archivo + ": no es un checkpoint del detector");
      }
      String arquitectura = in.readUTF();
      int h = in.readInt();
      int w = in.readInt();
      double media = in.readDouble();
      long semilla = in.readLong();
      int frag = in.readInt();
      if (!arquitectura.equals(c.arquitectura) || h != alto || w != ancho || media != c.media) {
        throw new IOException("el checkpoint es de otra red: " + arquitectura + " " + h + "x" + w);
      }
      if (semilla != c.semilla || frag != c.fragmentos) {
        System.out.println("aviso: cambió la semilla o los fragmentos; la reanudación no será exacta");
      }
      int epoca = in.readInt();
      double mejor = in.readDouble();
      for (Matriz m : parametros()) {
        if (in.readInt() != m.data.length) {
          throw new IOException("checkpoint con parámetros de otro tamaño");
        }
        for (int i = 0; i < m.data.length; i++) {
          m.data[i] = in.readDouble();
        }
        double[] v = sgd.velocidad(m);
        for (int i = 0; i < v.length; i++) {
          v[i] = in.readDouble();
        }
      }
      return new double[] {epoca, mejor};
    }
  }

  /** Pesos y sesgos en el orden del formato (interfaces.md §7.3). */
  List<Matriz> parametros() {
    List<Matriz> r = new ArrayList<>();
    for (Layer capa : modelo.getLayers()) {
      if (capa.hasParams()) {
        r.add(capa.paramWeights());
        r.add(capa.paramBias());
      }
    }
    return r;
  }
}
