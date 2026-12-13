package detector.entrenamiento;

import detector.referencia.Caja;
import detector.referencia.Gris;
import detector.referencia.Imagenes;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Prepara los datasets del detector según D-33 y {@code ALGORITMO.md} §10 a partir de WIDER FACE descargado por
 * cada integrante (no se versiona ni va en el zip). Recorta con la referencia ({@code Imagenes}), igual que la
 * inferencia.
 *
 * <p>Uso: {@code ./compilar.sh preparar <wider_face_train_bbx_gt.txt> <WIDER_train/images> <carpeta de datos>
 * [semilla]}. Con semilla 42 (la de omisión) salen los datasets del modelo entrenado el 13 dic.
 *
 * <p>Escribe en la carpeta de datos (con la estructura que espera ronda-completa.sh):
 * {@code datasets/det-entrenamiento.cubs}, {@code datasets/det-validacion.cubs} y
 * {@code validacion/particion.json}.
 *
 * <ul>
 *   <li>Partición por imagen: 90 % entrenamiento, 10 % validación, con semilla fija.
 *   <li>Positivos: caras con {@code Cara.esPositiva()} (≥ 24 px de alto, sin desenfoque ni oclusión fuertes, no
 *       inválidas), recorte cuadrado de 1,2 veces la caja reducido a 24×24 ({@code Imagenes.recorte}). Hasta 30 000
 *       en entrenamiento y 3 000 en validación.
 *   <li>Negativos: ventanas cuadradas al azar (lado log-uniforme entre 24 px y el lado menor) con IoU &lt; 0,3 con
 *       el cuadrado de 1,2 veces de toda cara anotada; 3 por positivo.
 * </ul>
 *
 * <p>Hilos: un pool de {@code min(8, núcleos)} decodifica y recorta imágenes; cada tarea usa su propio
 * {@link Random} (semilla + índice de la imagen) y devuelve sus muestras, así el resultado no depende del orden de
 * terminación. El hilo principal junta los resultados en orden; no hay estado compartido.
 */
public final class Preparar {
  private Preparar() {}

  static final int LADO = 24;
  static final int MAX_POS_ENTRENAMIENTO = 30_000;
  static final int MAX_POS_VALIDACION = 3_000;
  static final int NEG_POR_POS = 3;
  static final double IOU_MAX = 0.3;

  record Muestras(List<byte[]> positivos, List<byte[]> negativos) {}

  public static void main(String[] args) throws Exception {
    if (args.length < 3) {
      System.err.println("uso: preparar <wider_face_train_bbx_gt.txt> <WIDER_train/images> <datos> [semilla]");
      System.exit(2);
    }
    Path anotaciones = Paths.get(args[0]);
    Path imagenes = Paths.get(args[1]);
    Path datos = Paths.get(args[2]);
    long semilla = args.length > 3 ? Long.parseLong(args[3]) : 42;

    Map<String, List<Wider.Cara>> todas = Wider.anotaciones(anotaciones);
    List<String> nombres = new ArrayList<>(todas.keySet());
    Collections.sort(nombres);
    Collections.shuffle(nombres, new Random(semilla));
    int corte = (int) Math.round(nombres.size() * 0.9);
    List<String> entrenamiento = new ArrayList<>(nombres.subList(0, corte));
    List<String> validacion = new ArrayList<>(nombres.subList(corte, nombres.size()));
    Collections.sort(entrenamiento);
    Collections.sort(validacion);

    Files.createDirectories(datos.resolve("datasets"));
    Files.createDirectories(datos.resolve("validacion"));
    Files.writeString(datos.resolve("validacion/particion.json"),
        "{\n  \"entrenamiento\": " + lista(entrenamiento) + ",\n  \"validacion\": " + lista(validacion) + "\n}\n",
        StandardCharsets.UTF_8);
    System.out.printf("imágenes: %d entrenamiento, %d validación%n", entrenamiento.size(), validacion.size());

    int hilos = Math.min(8, Runtime.getRuntime().availableProcessors());
    ExecutorService pool = Executors.newFixedThreadPool(hilos);
    try {
      escribir(pool, todas, imagenes, entrenamiento, MAX_POS_ENTRENAMIENTO, semilla,
          datos.resolve("datasets/det-entrenamiento.cubs"));
      escribir(pool, todas, imagenes, validacion, MAX_POS_VALIDACION, semilla + 1,
          datos.resolve("datasets/det-validacion.cubs"));
    } finally {
      pool.shutdownNow();
    }
  }

  static void escribir(ExecutorService pool, Map<String, List<Wider.Cara>> todas, Path imagenes, List<String> parte,
      int maxPositivos, long semilla, Path salida) throws Exception {
    List<Future<Muestras>> tareas = new ArrayList<>();
    for (int i = 0; i < parte.size(); i++) {
      String nombre = parte.get(i);
      long s = semilla * 1_000_003L + i;
      tareas.add(pool.submit(() -> deImagen(imagenes.resolve(nombre).toFile(), todas.get(nombre), new Random(s))));
    }
    List<byte[]> pos = new ArrayList<>();
    List<byte[]> neg = new ArrayList<>();
    int errores = 0;
    for (Future<Muestras> t : tareas) {
      try {
        Muestras m = t.get();
        pos.addAll(m.positivos());
        neg.addAll(m.negativos());
      } catch (java.util.concurrent.ExecutionException e) {
        errores++;
      }
    }
    Random r = new Random(semilla);
    Collections.shuffle(pos, r);
    Collections.shuffle(neg, r);
    if (pos.size() > maxPositivos) {
      pos = pos.subList(0, maxPositivos);
    }
    int nNeg = Math.min(neg.size(), NEG_POR_POS * pos.size());
    neg = neg.subList(0, nNeg);

    List<byte[]> muestras = new ArrayList<>(pos.size() + neg.size());
    List<Integer> etiquetas = new ArrayList<>(pos.size() + neg.size());
    for (byte[] p : pos) {
      muestras.add(p);
      etiquetas.add(1);
    }
    for (byte[] n : neg) {
      muestras.add(n);
      etiquetas.add(0);
    }
    Cubs.de(LADO, LADO, muestras, etiquetas).escribir(salida);
    System.out.printf("%s: %d positivos, %d negativos, %d imágenes ilegibles%n", salida.getFileName(), pos.size(),
        neg.size(), errores);
  }

  static Muestras deImagen(File archivo, List<Wider.Cara> caras, Random r) throws IOException {
    Gris frame = Gris.leer(archivo);
    List<byte[]> pos = new ArrayList<>();
    List<Caja> cuadrados = new ArrayList<>();
    for (Wider.Cara c : caras) {
      if (c.ancho <= 0 || c.alto <= 0) {
        continue; // la línea de ceros de las imágenes sin caras
      }
      cuadrados.add(c.cuadrado());
      if (c.esPositiva()) {
        pos.add(Imagenes.recorte(frame, c.x, c.y, c.ancho, c.alto, LADO));
      }
    }
    List<byte[]> neg = new ArrayList<>();
    int menor = Math.min(frame.ancho, frame.alto);
    int quiero = NEG_POR_POS * pos.size();
    for (int intento = 0; neg.size() < quiero && intento < 50 * quiero && menor >= LADO; intento++) {
      int lado = (int) Math.round(Math.exp(Math.log(LADO) + r.nextDouble() * (Math.log(menor) - Math.log(LADO))));
      lado = Math.max(LADO, Math.min(menor, lado));
      int ox = r.nextInt(frame.ancho - lado + 1);
      int oy = r.nextInt(frame.alto - lado + 1);
      Caja ventana = new Caja(ox, oy, lado, lado);
      boolean libre = true;
      for (Caja q : cuadrados) {
        if (Caja.iou(ventana, q) >= IOU_MAX) {
          libre = false;
          break;
        }
      }
      if (libre) {
        neg.add(Imagenes.cuadradoReducido(frame, ox, oy, lado, LADO));
      }
    }
    return new Muestras(pos, neg);
  }

  static String lista(List<String> nombres) {
    StringBuilder s = new StringBuilder("[");
    for (int i = 0; i < nombres.size(); i++) {
      if (i > 0) {
        s.append(", ");
      }
      s.append('"').append(nombres.get(i)).append('"');
    }
    return s.append(']').toString();
  }
}
