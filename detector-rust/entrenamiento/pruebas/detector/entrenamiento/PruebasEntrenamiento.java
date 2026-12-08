package detector.entrenamiento;

import static detector.pruebas.Comprobar.cierto;
import static detector.pruebas.Comprobar.prueba;
import static detector.pruebas.Comprobar.rechaza;

import cc4p1.nn.Matriz;
import detector.golden.Sintetico;
import detector.pruebas.Comprobar;
import detector.referencia.Caja;
import detector.referencia.Cubw;
import detector.referencia.DetectorReferencia;
import detector.referencia.Gris;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.Stream;

/** Pruebas del entrenador, la minería y el evaluador, con datos sintéticos. */
public final class PruebasEntrenamiento {
  private static Path carpeta;

  private PruebasEntrenamiento() {
  }

  public static void main(String[] args) throws IOException {
    carpeta = Files.createTempDirectory("pruebas-detector");
    try {
      prueba("CUBS v1: bytes, ida y vuelta y archivos inválidos", PruebasEntrenamiento::cubs);
      prueba("métricas: AUC, precisión, recall y temperatura", PruebasEntrenamiento::metricas);
      prueba("balance de clases y rotación de negativos", PruebasEntrenamiento::balance);
      prueba("aumentos: reproducibles y con bordes replicados", PruebasEntrenamiento::aumentos);
      prueba("paralelismo de datos: mismos pesos con 1 o 4 hilos; fragmentos = secuencial",
          PruebasEntrenamiento::paralelismo);
      prueba("checkpoint: reanudar es exacto", PruebasEntrenamiento::checkpoint);
      prueba("aprende datos sintéticos y el CUBW exportado puntúa igual", PruebasEntrenamiento::aprende);
      prueba("anotaciones de WIDER y partición", PruebasEntrenamiento::wider);
      prueba("evaluador: acierto, duplicado, falso positivo e ignorada", PruebasEntrenamiento::evaluador);
      prueba("minería: solo guarda detecciones lejos de las caras", PruebasEntrenamiento::mineria);
    } finally {
      try (Stream<Path> s = Files.walk(carpeta)) {
        s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
      }
    }
    Comprobar.terminar();
  }

  private static Cubs sintetico(int n, long semilla, double fraccionCaras) {
    Random r = new Random(semilla);
    List<byte[]> m = new ArrayList<>();
    List<Integer> e = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      int etiqueta = i < n * fraccionCaras ? 1 : 0;
      m.add(Sintetico.muestra(etiqueta == 1, 24, r));
      e.add(etiqueta);
    }
    return Cubs.de(24, 24, m, e);
  }

  private static void cubs() throws IOException {
    byte[] muestra = new byte[576];
    muestra[0] = 7;
    Cubs c = Cubs.de(24, 24, Arrays.asList(muestra, new byte[576]), Arrays.asList(1, 0));
    Path archivo = carpeta.resolve("dos.cubs");
    c.escribir(archivo);
    byte[] bytes = Files.readAllBytes(archivo);
    cierto(bytes.length == 28 + 2 * 580, "tamaño " + bytes.length);
    ByteBuffer b = ByteBuffer.wrap(bytes);
    byte[] magia = new byte[4];
    b.get(magia);
    cierto(new String(magia, StandardCharsets.US_ASCII).equals("CUBS"), "magia");
    int[] cabecera = {1, 1, 24, 24, 2, 2};
    for (int v : cabecera) {
      cierto(b.getInt() == v, "cabecera");
    }
    cierto(b.getInt() == 1 && b.get() == 7, "primera muestra");
    Cubs d = Cubs.leer(archivo);
    cierto(d.n == 2 && d.positivos() == 1 && Arrays.equals(d.muestra(0), muestra), "ida y vuelta");
    Files.write(archivo, Arrays.copyOf(bytes, bytes.length - 1));
    cierto(falla(archivo), "truncado");
    byte[] otro = bytes.clone();
    otro[31] = 5; // etiqueta 5
    Files.write(archivo, otro);
    cierto(falla(archivo), "etiqueta 5");
    otro = bytes.clone();
    otro[11] = 2; // tipoModelo 2
    Files.write(archivo, otro);
    cierto(falla(archivo), "tipoModelo 2");
  }

  private static boolean falla(Path archivo) {
    try {
      Cubs.leer(archivo);
      return false;
    } catch (IOException e) {
      return true;
    }
  }

  private static void metricas() {
    double[] d = {3, 1, -1, -3, 2, -2};
    int[] e = {1, 1, 1, 0, 0, 0};
    // Pares (positivo, negativo) bien ordenados: 3 gana a los tres, 1 y −1 pierden con 2: 7 de 9.
    cierto(Math.abs(Metricas.auc(d, e) - 7.0 / 9.0) < 1e-12, "AUC " + Metricas.auc(d, e));
    cierto(Math.abs(Metricas.auc(new double[] {1, 1}, new int[] {1, 0}) - 0.5) < 1e-12, "empate");
    double[] m = Metricas.enUmbral(d, e, 0.5f);
    cierto(Math.abs(m[0] - 2.0 / 3) < 1e-12 && Math.abs(m[1] - 2.0 / 3) < 1e-12, "precisión y recall");
    // Logits inflados por 3 respecto de las probabilidades reales: la temperatura lo deshace.
    Random r = new Random(1);
    double[] z = new double[20000];
    int[] y = new int[z.length];
    for (int i = 0; i < z.length; i++) {
      double real = r.nextGaussian() * 2;
      y[i] = r.nextDouble() < 1 / (1 + Math.exp(-real)) ? 1 : 0;
      z[i] = 3 * real;
    }
    double t = Metricas.temperatura(z, y);
    cierto(Math.abs(t - 3) < 0.25, "temperatura " + t);
    cierto(Metricas.saturadas(new double[] {100, 1}) == 0.5, "saturadas");
  }

  private static void balance() {
    Cubs base = sintetico(110, 3, 10.0 / 110); // 10 positivos, 100 negativos
    Cubs minados = sintetico(12, 4, 0);
    Entrenador.Config c = config("f,l2");
    c.negativosPorPositivo = 3;
    try (Entrenador e = new Entrenador(c, base, minados)) {
      Set<Integer> vistos = new HashSet<>();
      for (int epoca = 1; epoca <= 6; epoca++) {
        int[] m = e.muestrasDeEpoca(epoca);
        int pos = 0;
        int neg = 0;
        int min = 0;
        for (int i : m) {
          if (i < 0) {
            min++;
          } else if (base.etiquetas[i] == 1) {
            pos++;
          } else {
            neg++;
            vistos.add(i);
          }
        }
        // 3 por positivo = 30 negativos, 12 de ellos minados.
        cierto(pos == 10 && neg == 18 && min == 12, "época " + epoca + ": " + pos + " " + neg + " " + min);
      }
      cierto(vistos.size() == 100, "en 6 épocas se usan los 100 negativos: " + vistos.size());
      cierto(Arrays.equals(e.muestrasDeEpoca(2), e.muestrasDeEpoca(2)), "reproducible");
      cierto(!Arrays.equals(e.muestrasDeEpoca(1), e.muestrasDeEpoca(2)), "cambia por época");
    }
    c.negativosPorPositivo = 0;
    try (Entrenador e = new Entrenador(c, base, null)) {
      cierto(e.muestrasDeEpoca(1).length == 110, "0 = todos");
    }
  }

  private static void aumentos() {
    byte[] m = Sintetico.muestra(true, 24, new Random(5));
    Entrenador.Config c = new Entrenador.Config();
    c.zoom = 0.1;
    double[] a = new double[576];
    double[] b = new double[576];
    Entrenador.preparar(m, 24, 24, 0.5, a, new SplittableRandom(9), c);
    Entrenador.preparar(m, 24, 24, 0.5, b, new SplittableRandom(9), c);
    cierto(Arrays.equals(a, b), "reproducible");
    for (double v : a) {
      cierto(v >= -0.5 && v <= 0.5, "fuera de rango " + v);
    }
    // Sin desplazamiento, brillo ni zoom solo queda el espejo.
    c.desplazamiento = 0;
    c.brillo = 0;
    c.zoom = 0;
    int espejos = 0;
    for (int k = 0; k < 40; k++) {
      Entrenador.preparar(m, 24, 24, 0, a, new SplittableRandom(k), c);
      boolean directo = Math.abs(a[24 * 5 + 2] - (m[24 * 5 + 2] & 0xFF) / 255.0) < 1e-12;
      boolean espejo = Math.abs(a[24 * 5 + 2] - (m[24 * 5 + 21] & 0xFF) / 255.0) < 1e-12;
      cierto(directo || espejo, "ni igual ni espejo");
      espejos += directo ? 0 : 1;
    }
    cierto(espejos > 5 && espejos < 35, "espejos " + espejos);
    Entrenador.preparar(m, 24, 24, 0.5, a, null, c);
    cierto(a[0] == (m[0] & 0xFF) / 255.0 - 0.5, "sin azar es píxel/255 − media");
  }

  private static Entrenador.Config config(String arquitectura) {
    Entrenador.Config c = new Entrenador.Config();
    c.arquitectura = arquitectura;
    c.lote = 16;
    c.fragmentos = 4;
    c.hilos = 4;
    c.semilla = 5;
    return c;
  }

  private static List<double[]> pesos(Entrenador e) {
    List<double[]> r = new ArrayList<>();
    for (Matriz m : e.parametros()) {
      r.add(m.data.clone());
    }
    return r;
  }

  private static boolean iguales(List<double[]> a, List<double[]> b, double tolerancia) {
    for (int i = 0; i < a.size(); i++) {
      for (int k = 0; k < a.get(i).length; k++) {
        if (Math.abs(a.get(i)[k] - b.get(i)[k]) > tolerancia) {
          return false;
        }
      }
    }
    return a.size() == b.size();
  }

  private static List<double[]> entrenar(Entrenador.Config c, Cubs datos, int epocas) {
    try (Entrenador e = new Entrenador(c, datos, null)) {
      for (int epoca = 1; epoca <= epocas; epoca++) {
        e.epoca(epoca, 0.02);
      }
      return pesos(e);
    }
  }

  private static void paralelismo() {
    Cubs datos = sintetico(160, 6, 0.25);
    Entrenador.Config c = config("c4k3,p2,c6k4,p2,f,l16,l2");
    List<double[]> cuatro = entrenar(c, datos, 2);
    c.hilos = 1;
    cierto(iguales(cuatro, entrenar(c, datos, 2), 0), "con 1 y 4 hilos los pesos deben ser idénticos");
    c.fragmentos = 1;
    cierto(iguales(cuatro, entrenar(c, datos, 2), 1e-9), "repartir en fragmentos debe equivaler al secuencial");
    c.semilla = 6;
    cierto(!iguales(cuatro, entrenar(c, datos, 2), 1e-9), "otra semilla debe dar otros pesos");
  }

  private static void checkpoint() throws IOException {
    Cubs datos = sintetico(120, 7, 0.25);
    Entrenador.Config c = config("c4k3,p2,c6k4,p2,f,l16,l2");
    List<double[]> seguido = entrenar(c, datos, 3);
    Path ckpt = carpeta.resolve("a.ckpt");
    try (Entrenador e = new Entrenador(c, datos, null)) {
      e.epoca(1, 0.02);
      e.epoca(2, 0.02);
      e.guardar(ckpt, 2, 0.75);
    }
    try (Entrenador e = new Entrenador(c, datos, null)) {
      double[] r = e.reanudar(ckpt);
      cierto(r[0] == 2 && r[1] == 0.75, "época y mejor métrica");
      e.epoca(3, 0.02);
      cierto(iguales(seguido, pesos(e), 0), "reanudar debe dar los mismos pesos");
    }
    Entrenador.Config otra = config("f,l2");
    try (Entrenador e = new Entrenador(otra, datos, null)) {
      try {
        e.reanudar(ckpt);
        cierto(false, "aceptó un checkpoint de otra red");
      } catch (IOException esperado) {
        // correcto
      }
    }
    cierto(Entrenar.tasa(0.1, 30, 30) < 0.0021 && Entrenar.tasa(0.1, 2, 30) > 0.099, "calendario de la tasa");
  }

  private static void aprende() {
    Cubs datos = sintetico(3000, 8, 0.33);
    Cubs validacion = sintetico(600, 9, 0.33);
    Entrenador.Config c = config("c6k3,p2,c8k4,p2,f,l16,l2");
    c.lote = 32;
    c.zoom = 0.05;
    try (Entrenador e = new Entrenador(c, datos, null)) {
      double primera = e.epoca(1, 0.02).perdida;
      double ultima = primera;
      for (int epoca = 2; epoca <= 8; epoca++) {
        ultima = e.epoca(epoca, 0.03).perdida;
      }
      double[] d = e.diferencias(validacion);
      double auc = Metricas.auc(d, validacion.etiquetas);
      cierto(ultima < primera * 0.5 && auc > 0.98, "pérdida " + primera + " -> " + ultima + ", AUC " + auc);
      Cubw modelo = e.exportar(40f, 1.25f, 0.3f, 1);
      cierto(modelo.tipoModelo == 1 && modelo.alto == 24 && modelo.capaSalida == modelo.capas.size() - 1
          && modelo.caraMinPx == 40f && modelo.factorEscala == 1.25f && modelo.nmsIoU == 0.3f, "cabecera");
      double[] archivo = Evaluacion.diferenciasDelArchivo(modelo.escribir(), validacion, 2);
      for (int i = 0; i < d.length; i++) {
        cierto(Math.abs(d[i] - archivo[i]) < 1e-4, "muestra " + i + ": " + d[i] + " frente a " + archivo[i]);
      }
      double[] fria = Evaluacion.diferenciasDelArchivo(e.exportar(40f, 1.25f, 0.3f, 2).escribir(), validacion, 1);
      for (int i = 0; i < d.length; i++) {
        cierto(Math.abs(d[i] / 2 - fria[i]) < 1e-4, "temperatura 2");
      }
    }
  }

  private static void wider() throws IOException {
    Path gt = carpeta.resolve("gt.txt");
    Files.write(gt, Arrays.asList("a/uno.jpg", "2", "10 20 30 40 0 0 0 0 0 0 ", "1 2 3 4 2 0 0 0 0 0 ", "b/vacia.jpg",
        "0", "0 0 0 0 0 0 0 0 0 0 ", "c/tres.jpg", "1", "5 5 50 50 0 0 0 1 0 0 "));
    Map<String, List<Wider.Cara>> a = Wider.anotaciones(gt);
    cierto(a.size() == 3 && a.get("a/uno.jpg").size() == 2 && a.get("b/vacia.jpg").isEmpty(), "imágenes " + a);
    Wider.Cara cara = a.get("a/uno.jpg").get(0);
    cierto(cara.esPositiva() && cara.cuadrado().ancho == 48 && cara.cuadrado().x == 1 && cara.cuadrado().y == 16,
        "cuadrado " + cara.cuadrado());
    cierto(!a.get("a/uno.jpg").get(1).esPositiva() && !a.get("c/tres.jpg").get(0).esPositiva(), "no positivas");
    Path json = carpeta.resolve("p.json");
    Files.writeString(json, "{\n \"entrenamiento\": [\"a/uno.jpg\", \"b/vacia.jpg\"],\n \"validacion\": [ ]\n}\n");
    cierto(Wider.particion(json, "entrenamiento").equals(Arrays.asList("a/uno.jpg", "b/vacia.jpg")), "partición");
    cierto(Wider.particion(json, "validacion").isEmpty(), "lista vacía");
    Files.write(gt, Arrays.asList("../fuera.jpg", "0", "0 0 0 0 0 0 0 0 0 0"));
    try {
      Wider.anotaciones(gt);
      cierto(false, "aceptó una ruta que sale de la carpeta");
    } catch (IOException esperado) {
      // correcto
    }
    rechaza(() -> new Opciones(new String[] {"--epocaz", "3"}).comprobar(), "opción mal escrita");
  }

  private static void evaluador() {
    Caja objetivo = new Caja(100, 100, 48, 48);
    List<Caja> det = Arrays.asList(new Caja(102, 100, 48, 48, 0.99f, 0, 0, 0, 0),
        new Caja(90, 96, 60, 60, 0.9f, 0, 0, 0, 0), new Caja(300, 300, 48, 48, 0.8f, 0, 0, 0, 0),
        new Caja(0, 0, 40, 40, 0.7f, 0, 0, 0, 0));
    Evaluar.Resultado r = Evaluar.clasificar(det, Arrays.asList(objetivo), Arrays.asList(new Caja(5, 5, 40, 40)), 0.5);
    cierto(Arrays.equals(r.clases, new int[] {Evaluar.ACIERTO, Evaluar.DUPLICADO, Evaluar.FALSO, Evaluar.IGNORADA}),
        "clases " + Arrays.toString(r.clases));
    double[] m = Evaluar.resumen(Arrays.asList(r), 0.5f);
    cierto(m[0] == 1 && m[1] == 2 && m[2] == 1 && Math.abs(m[3] - 1.0 / 3) < 1e-12, "resumen " + Arrays.toString(m));
    m = Evaluar.resumen(Arrays.asList(r), 0.95f);
    cierto(m[0] == 1 && m[1] == 0, "umbral alto");
    // Reducir a la mitad una imagen constante la deja constante.
    Gris g = new Gris(40, 30);
    Arrays.fill(g.pixeles, (byte) 90);
    Gris mitad = Evaluar.reescalar(g, 20, 15);
    for (byte p : mitad.pixeles) {
      cierto(p == 90, "reescalado");
    }
  }

  private static void mineria() {
    // El modelo golden está en el repositorio, pero aquí se entrena uno propio para no depender de rutas.
    Cubs datos = sintetico(2400, 10, 0.33);
    Entrenador.Config c = config("c6k3,p2,c8k4,p2,f,l16,l2");
    c.lote = 32;
    byte[] modelo;
    try (Entrenador e = new Entrenador(c, datos, null)) {
      for (int epoca = 1; epoca <= 5; epoca++) {
        e.epoca(epoca, 0.03);
      }
      modelo = e.exportar(40f, 1.25f, 0.3f, 1).escribir();
    }
    DetectorReferencia d = DetectorReferencia.cargar(modelo);
    Random r = new Random(11);
    Gris f = Sintetico.fondo(200, 150, r);
    Sintetico.cara(f, 60, 70, 48, r);
    Sintetico.cara(f, 140, 70, 48, r);
    List<Wider.Cara> caras = Arrays.asList(new Wider.Cara(36, 46, 48, 48, 0, 0, 0),
        new Wider.Cara(116, 46, 48, 48, 0, 0, 0));
    List<Caja> detecciones = d.detectar(f, 0.5f, 1000);
    int lejos = 0;
    for (Caja det : detecciones) {
      lejos += caras.stream().allMatch(x -> Caja.iou(det, x.caja()) < 0.3) ? 1 : 0;
    }
    cierto(detecciones.size() > lejos, "el detector debe encontrar alguna cara: " + detecciones);
    List<byte[]> minados = Minar.deImagen(d, f, caras, 0.5f, 0.3, 1000);
    cierto(minados.size() == lejos, "minados " + minados.size() + ", detecciones lejanas " + lejos);
    // Sin anotaciones, todas las detecciones son falsos positivos y la ventana guardada puntúa como cara.
    minados = Minar.deImagen(d, f, new ArrayList<>(), 0.5f, 0.3, 1000);
    cierto(minados.size() == detecciones.size(), "sin caras: " + minados.size());
    List<Integer> ceros = new ArrayList<>();
    minados.forEach(x -> ceros.add(0));
    double[] diferencias = Evaluacion.diferenciasDelArchivo(modelo, Cubs.de(24, 24, minados, ceros), 1);
    for (int i = 0; i < diferencias.length; i++) {
      float p = Metricas.probabilidad(diferencias[i]);
      cierto(Math.abs(p - detecciones.get(i).puntuacion) < 0.05,
          "la ventana guardada no es la que vio la red: " + p + " frente a " + detecciones.get(i).puntuacion);
    }
    cierto(Minar.deImagen(d, f, new ArrayList<>(), 0.5f, 0.3, 1).size() == Math.min(1, detecciones.size()),
        "límite por imagen");
  }
}
