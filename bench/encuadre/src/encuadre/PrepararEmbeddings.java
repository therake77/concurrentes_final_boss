package encuadre;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import mainserver.camaras.ImagenGris;
import mainserver.detector.Deteccion;
import mainserver.detector.Detector;
import mainserver.detector.DetectorException;
import mainserver.detector.DetectorNativo;

/**
 * Prepara los datasets de la red de embeddings (D-33) con el recorte que entrega el detector de producción: la red
 * se entrena con el mismo encuadre que recibirá de las cámaras (opción A de la medición del encuadre, 13 dic).
 *
 * <p>Para cada foto alineada de CelebA corre {@code mainserver.detector.Detector} (la misma conversión a gris y el
 * mismo recorte de 64×64 que {@code MainServer}) y se queda con la detección cuyo cuadrado de recorte más se
 * superpone con el cuadrado de 128 px de la cara alineada ({@link Geometria#CELEBA}); si ninguna llega a IoU 0,3, la
 * foto cuenta como "sin cara" y se descarta (en otra foto de la imagen podría haber una cara de fondo).
 *
 * <ul>
 *   <li><b>Entrenamiento:</b> {@code --entrenamiento 1000x20}: 1 000 identidades con al menos 20 fotos en las que el
 *       detector encontró la cara; 20 de cada una. Etiquetas 0 a 999.
 *   <li><b>Validación:</b> {@code --validacion 200x10}: 200 identidades distintas de las de entrenamiento, 10 fotos
 *       de cada una. Etiquetas 0 a 199. Los pares para el umbral los arma {@code bench/exactitud-n} con su semilla.
 *   <li><b>Equipo</b> (opcional, D-10): {@code --equipo <carpeta>} con una subcarpeta por integrante y sus fotos de la
 *       cámara web; se toma la caja más grande de cada foto. Van solo al entrenamiento, con etiquetas a partir de
 *       la última de CelebA (en el orden alfabético de las subcarpetas).
 * </ul>
 *
 * <p>Las identidades y el orden de las fotos se barajan con {@code --semilla}: con los mismos archivos, el mismo
 * modelo y la misma semilla, los datasets salen idénticos byte a byte (los resultados se consumen en orden, no
 * en el orden en que terminan los hilos).
 *
 * <p>Salidas en {@code --salida}: {@code emb-entrenamiento.cubs} y {@code emb-validacion.cubs} (CUBS v1,
 * {@code interfaces.md} §7.5, tipoModelo 2, 64×64), {@code particion.csv} (de dónde sale cada muestra),
 * {@code resumen.txt} (con el SHA-256 de cada dataset) y {@code muestras.png} (8 fotos de las primeras identidades
 * de entrenamiento). Los datasets no se versionan ni van en el zip (licencia de CelebA, D-33).
 *
 * <p><b>Hilos:</b> el principal reparte las fotos y consume los resultados en orden; un pool de {@code --hilos}
 * hilos corre el detector, cada uno con su propio {@link Detector} (un handle por hilo, {@code interfaces.md} §6),
 * creado la primera vez que el hilo lo necesita. La lista de detectores creados (para cerrarlos al final) es lo
 * único compartido y la protege su propio candado. Conviene {@code DETECTOR_HILOS=1}: el paralelismo viene del
 * pool.
 */
public final class PrepararEmbeddings {
  private PrepararEmbeddings() {}

  /** IoU mínima entre el cuadrado de recorte del detector y el de la cara alineada para aceptar la detección. */
  static final double IOU_MINIMA = 0.3;

  /** Identidades cuyas fotos se mandan juntas al pool. */
  private static final int BLOQUE = 64;

  /** Resultado de una foto: el recorte y la caja, o el motivo por el que no se usa. */
  record Resultado(String imagen, String estado, Deteccion deteccion) {
    boolean ok() {
      return deteccion != null;
    }
  }

  /** Muestra elegida para un dataset. */
  record Muestra(String conjunto, int etiqueta, String identidad, Resultado r) {}

  record Cupo(int identidades, int fotos) {
    static Cupo leer(String texto, String opcion) {
      String[] p = texto.toLowerCase(Locale.ROOT).split("x");
      if (p.length != 2) {
        uso("--" + opcion + " va como IDENTIDADESxFOTOS, p. ej. 1000x20");
      }
      Cupo c = new Cupo(Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()));
      if (c.identidades < 1 || c.fotos < 1) {
        uso("--" + opcion + ": los dos valores deben ser al menos 1");
      }
      return c;
    }
  }

  public static void main(String[] args) throws Exception {
    Map<String, String> o = opciones(args);
    String lib = o.get("lib");
    String modelo = o.get("modelo");
    String celeba = o.get("celeba");
    String identidades = o.get("identidades");
    if (lib == null || modelo == null || celeba == null || identidades == null) {
      uso("faltan --lib, --modelo, --celeba o --identidades");
    }
    float umbral = Float.parseFloat(o.getOrDefault("umbral", "0.86").replace(',', '.'));
    Cupo ent = Cupo.leer(o.getOrDefault("entrenamiento", "1000x20"), "entrenamiento");
    Cupo val = Cupo.leer(o.getOrDefault("validacion", "200x10"), "validacion");
    long semilla = Long.parseLong(o.getOrDefault("semilla", "42"));
    int hilos = Integer.parseInt(o.getOrDefault("hilos",
        String.valueOf(Math.min(4, Runtime.getRuntime().availableProcessors()))));
    int maxCajas = Integer.parseInt(o.getOrDefault("max-cajas", "8"));
    Path salida = Paths.get(o.getOrDefault("salida", "data/dataset-emb"));
    Path equipo = o.containsKey("equipo") ? Paths.get(o.get("equipo")) : null;
    if (hilos < 1 || maxCajas < 1) {
      uso("--hilos y --max-cajas deben ser al menos 1");
    }

    Path carpeta = Paths.get(celeba);
    Map<Integer, List<String>> porIdentidad = leerIdentidades(Paths.get(identidades), carpeta);
    if (porIdentidad.isEmpty()) {
      uso("ninguna foto de " + identidades + " está en " + celeba);
    }
    byte[] pesos = Files.readAllBytes(Paths.get(modelo));
    Files.createDirectories(salida);
    DetectorNativo.cargar(lib);
    long inicio = System.nanoTime();

    List<Detector> creados = new ArrayList<>();
    ThreadLocal<Detector> detector = ThreadLocal.withInitial(() -> {
      Detector d = new Detector(pesos, maxCajas);
      synchronized (creados) {
        creados.add(d);
      }
      return d;
    });
    ExecutorService pool = Executors.newFixedThreadPool(hilos);
    List<Muestra> entrenamiento;
    List<Muestra> validacion;
    List<Muestra> deEquipo = List.of();
    Map<String, Integer> estados = new TreeMap<>();
    try {
      List<Integer> orden = new ArrayList<>(porIdentidad.keySet());
      Collections.shuffle(orden, new Random(semilla));

      // Entrenamiento: identidades con al menos ent.fotos fotos, en el orden barajado.
      List<Integer> candidatas = orden.stream().filter(id -> porIdentidad.get(id).size() >= ent.fotos).toList();
      Set<Integer> usadas = new LinkedHashSet<>();
      entrenamiento = elegir("entrenamiento", candidatas, porIdentidad, ent, semilla, carpeta, umbral, pool,
          detector, usadas, estados);

      // Validación: identidades que no están en entrenamiento, con al menos val.fotos fotos.
      List<Integer> resto = orden.stream()
          .filter(id -> !usadas.contains(id) && porIdentidad.get(id).size() >= val.fotos)
          .toList();
      validacion = elegir("validacion", resto, porIdentidad, val, semilla, carpeta, umbral, pool, detector,
          new LinkedHashSet<>(), estados);

      if (equipo != null) {
        deEquipo = equipo(equipo, ent.identidades, umbral, pool, detector, estados);
      }
    } finally {
      pool.shutdown();
      synchronized (creados) {
        for (Detector d : creados) {
          d.close();
        }
      }
    }

    int clasesEquipo = (int) deEquipo.stream().map(Muestra::identidad).distinct().count();
    List<Muestra> todoEntrenamiento = new ArrayList<>(entrenamiento);
    todoEntrenamiento.addAll(deEquipo);
    byte[] cubsEnt = cubs(ent.identidades + clasesEquipo, todoEntrenamiento);
    byte[] cubsVal = cubs(val.identidades, validacion);
    Files.write(salida.resolve("emb-entrenamiento.cubs"), cubsEnt);
    Files.write(salida.resolve("emb-validacion.cubs"), cubsVal);
    escribirParticion(salida.resolve("particion.csv"), todoEntrenamiento, validacion);
    ImageIO.write(mosaico(entrenamiento, 8), "png", salida.resolve("muestras.png").toFile());

    StringBuilder s = new StringBuilder();
    s.append("Datasets de embeddings con el recorte del detector (D-33, opción A del encuadre)\n");
    s.append(String.format(Locale.ROOT, "modelo %s, umbral %.3f, semilla %d, IoU mínima %.2f, hilos %d%n", modelo,
        umbral, semilla, IOU_MINIMA, hilos));
    s.append(String.format(Locale.ROOT, "CelebA: %d identidades y %d fotos en %s%n", porIdentidad.size(),
        porIdentidad.values().stream().mapToInt(List::size).sum(), celeba));
    s.append(String.format(Locale.ROOT, "entrenamiento: %d identidades de CelebA x %d fotos + %d del equipo (%d"
        + " fotos) = %d muestras, %d clases%n", ent.identidades, ent.fotos, clasesEquipo, deEquipo.size(),
        todoEntrenamiento.size(), ent.identidades + clasesEquipo));
    s.append(String.format(Locale.ROOT, "validación: %d identidades x %d fotos = %d muestras%n", val.identidades,
        val.fotos, validacion.size()));
    s.append("fotos procesadas por estado: ").append(estados).append('\n');
    s.append("SHA-256 emb-entrenamiento.cubs ").append(sha256(cubsEnt)).append('\n');
    s.append("SHA-256 emb-validacion.cubs    ").append(sha256(cubsVal)).append('\n');
    s.append(String.format(Locale.ROOT, "tiempo %.1f s%n", (System.nanoTime() - inicio) / 1e9));
    Files.writeString(salida.resolve("resumen.txt"), s.toString(), StandardCharsets.UTF_8);
    System.out.print(s);
    System.out.println("salidas en " + salida.toAbsolutePath());
  }

  /**
   * Recorre {@code candidatas} en orden y se queda con las primeras {@code cupo.identidades} que tengan al menos
   * {@code cupo.fotos} fotos con cara; de cada una toma las primeras {@code cupo.fotos} en el orden barajado.
   */
  static List<Muestra> elegir(String conjunto, List<Integer> candidatas, Map<Integer, List<String>> porIdentidad,
      Cupo cupo, long semilla, Path carpeta, float umbral, ExecutorService pool, ThreadLocal<Detector> detector,
      Set<Integer> usadas, Map<String, Integer> estados) throws InterruptedException, ExecutionException {
    List<Muestra> elegidas = new ArrayList<>();
    int etiqueta = 0;
    int descartadas = 0;
    for (int desde = 0; desde < candidatas.size() && etiqueta < cupo.identidades; desde += BLOQUE) {
      List<Integer> bloque = candidatas.subList(desde, Math.min(desde + BLOQUE, candidatas.size()));
      List<List<Future<Resultado>>> pendientes = new ArrayList<>();
      for (int id : bloque) {
        List<String> fotos = new ArrayList<>(porIdentidad.get(id));
        Collections.shuffle(fotos, new Random(semilla * 1_000_003L + id));
        List<Future<Resultado>> f = new ArrayList<>();
        for (String foto : fotos) {
          f.add(pool.submit(() -> procesarCeleba(carpeta.resolve(foto), umbral, detector.get())));
        }
        pendientes.add(f);
      }
      for (int i = 0; i < bloque.size(); i++) {
        List<Resultado> ok = new ArrayList<>();
        for (Future<Resultado> f : pendientes.get(i)) {
          Resultado r = f.get();
          if (etiqueta < cupo.identidades) {
            estados.merge(r.estado(), 1, Integer::sum);
          }
          if (r.ok()) {
            ok.add(r);
          }
        }
        if (etiqueta >= cupo.identidades) {
          continue; // el bloque se pasó del cupo; sus resultados no cuentan
        }
        if (ok.size() < cupo.fotos) {
          descartadas++;
          continue;
        }
        int id = bloque.get(i);
        usadas.add(id);
        for (Resultado r : ok.subList(0, cupo.fotos)) {
          elegidas.add(new Muestra(conjunto, etiqueta, "celeba:" + id, r));
        }
        etiqueta++;
      }
      System.out.printf(Locale.ROOT, "%s: %d de %d identidades%n", conjunto, etiqueta, cupo.identidades);
    }
    if (etiqueta < cupo.identidades) {
      throw new IllegalStateException(String.format(Locale.ROOT, "%s: solo %d identidades con %d fotos con cara"
          + " (%d descartadas); faltan fotos de CelebA o hay que bajar el cupo", conjunto, etiqueta, cupo.fotos,
          descartadas));
    }
    if (descartadas > 0) {
      System.out.printf(Locale.ROOT, "%s: %d identidades descartadas por tener menos de %d fotos con cara%n",
          conjunto, descartadas, cupo.fotos);
    }
    return elegidas;
  }

  /** Detecta en una foto alineada de CelebA y elige la caja que corresponde a la cara alineada. */
  static Resultado procesarCeleba(Path foto, float umbral, Detector detector) {
    String nombre = foto.getFileName().toString();
    ImagenGris img;
    try {
      img = ImagenGris.decodificar(Files.readAllBytes(foto));
    } catch (IOException e) {
      return new Resultado(nombre, "ilegible", null);
    }
    if (img.ancho() != Geometria.CELEBA_ANCHO || img.alto() != Geometria.CELEBA_ALTO) {
      return new Resultado(nombre, "otro-tamano", null);
    }
    List<Deteccion> cajas;
    try {
      cajas = detector.detectar(img, umbral);
    } catch (DetectorException e) {
      return new Resultado(nombre, "error " + e.codigo, null);
    }
    Deteccion d = caraAlineada(cajas);
    return d == null ? new Resultado(nombre, "sin-cara", null) : new Resultado(nombre, "ok", d);
  }

  /** La detección cuyo cuadrado de recorte más se superpone con el de CelebA, si llega a {@link #IOU_MINIMA}. */
  static Deteccion caraAlineada(List<Deteccion> cajas) {
    Deteccion mejor = null;
    double mejorIou = IOU_MINIMA;
    for (Deteccion d : cajas) {
      double iou = Geometria.iou(Geometria.cuadradoDetector(d.x(), d.y(), d.ancho(), d.alto()), Geometria.CELEBA);
      if (iou >= mejorIou) {
        mejor = d;
        mejorIou = iou;
      }
    }
    return mejor;
  }

  /** La caja más grande (la persona frente a la cámara web); a igual área, la de mayor puntuación. */
  static Deteccion masGrande(List<Deteccion> cajas) {
    Deteccion mejor = null;
    for (Deteccion d : cajas) {
      if (mejor == null || (long) d.ancho() * d.alto() > (long) mejor.ancho() * mejor.alto()) {
        mejor = d;
      }
    }
    return mejor;
  }

  /** Fotos del equipo: una subcarpeta por persona, etiquetas desde {@code primera}. */
  static List<Muestra> equipo(Path carpeta, int primera, float umbral, ExecutorService pool,
      ThreadLocal<Detector> detector, Map<String, Integer> estados)
      throws IOException, InterruptedException, ExecutionException {
    List<Path> personas;
    try (Stream<Path> s = Files.list(carpeta)) {
      personas = s.filter(Files::isDirectory).sorted().toList();
    }
    List<Muestra> muestras = new ArrayList<>();
    int etiqueta = primera;
    for (Path persona : personas) {
      List<Path> fotos;
      try (Stream<Path> s = Files.list(persona)) {
        fotos = s.filter(MedirEncuadre::esImagen).sorted().toList();
      }
      List<Future<Resultado>> f = new ArrayList<>();
      for (Path foto : fotos) {
        f.add(pool.submit(() -> procesarEquipo(foto, umbral, detector.get())));
      }
      int antes = muestras.size();
      String nombre = persona.getFileName().toString();
      for (Future<Resultado> r : f) {
        Resultado res = r.get();
        estados.merge("equipo " + res.estado(), 1, Integer::sum);
        if (res.ok()) {
          muestras.add(new Muestra("entrenamiento", etiqueta, "equipo:" + nombre, res));
        }
      }
      int n = muestras.size() - antes;
      System.out.printf(Locale.ROOT, "equipo: %s, %d de %d fotos con cara%n", nombre, n, fotos.size());
      if (n > 0) {
        etiqueta++;
      }
    }
    return muestras;
  }

  static Resultado procesarEquipo(Path foto, float umbral, Detector detector) {
    String nombre = foto.getParent().getFileName() + "/" + foto.getFileName();
    ImagenGris img;
    try {
      img = ImagenGris.decodificar(Files.readAllBytes(foto));
    } catch (IOException e) {
      return new Resultado(nombre, "ilegible", null);
    }
    try {
      Deteccion d = masGrande(detector.detectar(img, umbral));
      return d == null ? new Resultado(nombre, "sin-cara", null) : new Resultado(nombre, "ok", d);
    } catch (DetectorException e) {
      return new Resultado(nombre, "error " + e.codigo, null);
    }
  }

  /**
   * Lee un archivo de identidades con el formato de {@code identity_CelebA.txt} ({@code 000001.jpg 2971} por
   * línea) o una carpeta con varios {@code *.txt} así. Une por el nombre sin extensión, para aceptar las réplicas
   * que guardan las fotos en PNG. Las fotos que no están en {@code carpeta} se omiten.
   */
  static Map<Integer, List<String>> leerIdentidades(Path identidades, Path carpeta) throws IOException {
    Map<String, String> enCarpeta = new HashMap<>();
    try (Stream<Path> s = Files.list(carpeta)) {
      s.filter(MedirEncuadre::esImagen).forEach(p -> {
        String nombre = p.getFileName().toString();
        enCarpeta.put(sinExtension(nombre), nombre);
      });
    }
    List<Path> archivos;
    if (Files.isDirectory(identidades)) {
      try (Stream<Path> s = Files.list(identidades)) {
        archivos = s.filter(p -> p.getFileName().toString().endsWith(".txt")).sorted().toList();
      }
    } else {
      archivos = List.of(identidades);
    }
    Map<Integer, List<String>> porIdentidad = new TreeMap<>();
    for (Path archivo : archivos) {
      for (String linea : Files.readAllLines(archivo, StandardCharsets.UTF_8)) {
        String[] p = linea.trim().split("\\s+");
        if (p.length != 2) {
          continue;
        }
        String nombre = enCarpeta.get(sinExtension(p[0]));
        if (nombre != null) {
          porIdentidad.computeIfAbsent(Integer.parseInt(p[1]), k -> new ArrayList<>()).add(nombre);
        }
      }
    }
    for (List<String> fotos : porIdentidad.values()) {
      Collections.sort(fotos);
    }
    return porIdentidad;
  }

  static String sinExtension(String nombre) {
    int punto = nombre.lastIndexOf('.');
    return punto < 0 ? nombre : nombre.substring(0, punto);
  }

  /** CUBS v1 ({@code interfaces.md} §7.5): enteros big-endian, tipoModelo 2, 64×64. */
  static byte[] cubs(int nClases, List<Muestra> muestras) {
    int lado = Deteccion.LADO_RECORTE;
    java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(4 + 6 * 4 + muestras.size() * (4 + lado * lado));
    b.put("CUBS".getBytes(StandardCharsets.US_ASCII));
    b.putInt(1).putInt(2).putInt(lado).putInt(lado).putInt(nClases).putInt(muestras.size());
    for (Muestra m : muestras) {
      b.putInt(m.etiqueta());
      b.put(m.r().deteccion().recorte());
    }
    return b.array();
  }

  static void escribirParticion(Path archivo, List<Muestra> entrenamiento, List<Muestra> validacion)
      throws IOException {
    try (BufferedWriter w = Files.newBufferedWriter(archivo, StandardCharsets.UTF_8)) {
      w.write("conjunto,etiqueta,identidad,imagen,x,y,ancho,alto,puntuacion\n");
      for (List<Muestra> lista : List.of(entrenamiento, validacion)) {
        for (Muestra m : lista) {
          Deteccion d = m.r().deteccion();
          w.write(String.format(Locale.ROOT, "%s,%d,%s,%s,%d,%d,%d,%d,%.5f%n", m.conjunto(), m.etiqueta(),
              m.identidad(), m.r().imagen(), d.x(), d.y(), d.ancho(), d.alto(), d.puntuacion()));
        }
      }
    }
  }

  /** {@code porFila} recortes de cada una de las primeras identidades (hasta 8 filas), 4 px de separación. */
  static BufferedImage mosaico(List<Muestra> muestras, int porFila) {
    int lado = Deteccion.LADO_RECORTE;
    int sep = 4;
    Map<Integer, List<byte[]>> filas = new TreeMap<>();
    for (Muestra m : muestras) {
      if (m.etiqueta() >= 8) {
        continue;
      }
      List<byte[]> fila = filas.computeIfAbsent(m.etiqueta(), k -> new ArrayList<>());
      if (fila.size() < porFila) {
        fila.add(m.r().deteccion().recorte());
      }
    }
    int ancho = porFila * (lado + sep) + sep;
    int alto = Math.max(1, filas.size()) * (lado + sep) + sep;
    BufferedImage img = new BufferedImage(ancho, alto, BufferedImage.TYPE_BYTE_GRAY);
    byte[] destino = ((DataBufferByte) img.getRaster().getDataBuffer()).getData();
    Arrays.fill(destino, (byte) 128);
    int f = 0;
    for (List<byte[]> fila : filas.values()) {
      for (int c = 0; c < fila.size(); c++) {
        byte[] r = fila.get(c);
        int x0 = sep + c * (lado + sep);
        int y0 = sep + f * (lado + sep);
        for (int y = 0; y < lado; y++) {
          System.arraycopy(r, y * lado, destino, (y0 + y) * ancho + x0, lado);
        }
      }
      f++;
    }
    return img;
  }

  static String sha256(byte[] datos) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(datos));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Map<String, String> opciones(String[] args) {
    Map<String, String> o = new HashMap<>();
    for (int i = 0; i < args.length; i++) {
      if (!args[i].startsWith("--") || i + 1 >= args.length) {
        uso("argumento inválido: " + args[i]);
      }
      o.put(args[i].substring(2), args[++i]);
    }
    return o;
  }

  private static void uso(String motivo) {
    System.err.println(motivo);
    System.err.println("uso: PrepararEmbeddings --lib <libdetector> --modelo <detector.cubw>"
        + " --celeba <img_align_celeba> --identidades <identity_CelebA.txt o carpeta de .txt>"
        + " [--equipo <carpeta con una subcarpeta por persona>] [--umbral 0,86] [--entrenamiento 1000x20]"
        + " [--validacion 200x10] [--semilla 42] [--hilos 4] [--max-cajas 8] [--salida data/dataset-emb]");
    System.exit(2);
  }
}
