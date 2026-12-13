package mainserver.reconocimiento;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import mainserver.camaras.DestinoFrames;
import mainserver.camaras.ImagenGris;
import mainserver.detector.Deteccion;
import mainserver.detector.Detector;
import mainserver.detector.DetectorException;
import mainserver.wire.WireWriter;

/**
 * Pipeline de una detección (arquitectura.md §6, pasos 2 a 7), llamado por el módulo de cámaras con cada frame
 * muestreado:
 *
 * <ol>
 *   <li>Detector del modelo vigente (Rust por JNI): cajas y recortes de 64×64.
 *   <li>{@code EMBED} de los recortes con el modelo de embeddings vigente.
 *   <li>Comparación con la galería (similitud coseno, umbral).
 *   <li>Filtro temporal por cámara (o modo sin filtro, D-15).
 *   <li>Si hay eventos: sube el JPEG al almacén y propone {@code DETECTION} con las cajas de los eventos.
 * </ol>
 *
 * <p>Sin modelo de detector o de embeddings, o con la IA ocupada o caída, el frame se muestra en el monitor pero
 * no produce detecciones ("perder algún frame antes que acumular retraso", arquitectura.md §11).
 *
 * <p><b>Hilos:</b> ninguno propio. {@link #recibir} corre en el hilo de proceso de cada cámara y espera el
 * {@code EMBED} (con plazo); la subida del frame y la propuesta siguen en segundo plano (hilos del almacén y del
 * proponedor). <b>Candados:</b> ninguno propio; los filtros (uno por cámara) tienen el suyo y el resto del estado
 * es inmutable o concurrente.
 */
public final class Reconocimiento implements DestinoFrames {
  /** Lo que el pipeline lee del estado replicado (la máquina de estados). */
  public interface Estado {
    /** SHA-256 del detector vigente, o {@code null} si no hay. */
    byte[] shaDetector();

    /** Galería vigente con su versión y modelo de embeddings ({@link Galeria#VACIA} si no hay). */
    Galeria galeria();
  }

  /** Servicios del nodo que usa el pipeline. */
  public interface Servicios {
    CompletableFuture<float[][]> embed(byte[] sha, List<byte[]> recortes);

    /** Guarda el JPEG del frame en el almacén; termina con su SHA-256. */
    CompletableFuture<byte[]> guardarFrame(byte[] jpeg);

    /** Propone {@code DETECTION} con este cuerpo; termina con el resultado de la máquina de estados. */
    CompletableFuture<Integer> proponerDeteccion(byte[] cuerpo);
  }

  /**
   * @param umbralDetector puntuación mínima del detector (D-35: 0,85–0,9)
   * @param umbralSimilitud similitud coseno mínima para reconocer (el de la calibración, D-23)
   * @param plazoEmbedMs cuánto espera el hilo de la cámara los embeddings
   */
  public record Parametros(int idInstancia, float umbralDetector, float umbralSimilitud, long filtroMs,
      boolean sinFiltro, long plazoEmbedMs) {}

  /** Cajas máximas de una {@code DETECTION} (maquina-estados.md §2.1). */
  public static final int MAX_CAJAS = 32;

  private final Parametros p;
  private final Estado estado;
  private final Servicios servicios;
  private final ModelosDetector modelos;
  private final VistaCamaras vista;
  private final Map<Integer, FiltroTemporal> filtros = new ConcurrentHashMap<>();

  public Reconocimiento(Parametros p, Estado estado, Servicios servicios, ModelosDetector modelos,
      VistaCamaras vista) {
    this.p = p;
    this.estado = estado;
    this.servicios = servicios;
    this.modelos = modelos;
    this.vista = vista;
  }

  public VistaCamaras vista() {
    return vista;
  }

  /** La cámara dejó de ser de esta instancia: olvida su filtro (si vuelve, empieza de cero). */
  public void olvidar(int camara) {
    filtros.remove(camara);
    vista.quitar(camara);
  }

  @Override
  public void recibir(int camara, long horaMs, ImagenGris imagen, byte[] jpeg) throws InterruptedException {
    VistaCamaras.Contadores cont = vista.contadores(camara);
    cont.procesados.incrementAndGet();
    FiltroTemporal filtro = filtros.computeIfAbsent(camara, k -> new FiltroTemporal(p.filtroMs(), 2, 3, 0.3, p.sinFiltro()));

    // 1. Detector.
    byte[] shaDet = estado.shaDetector();
    List<Deteccion> cajas = List.of();
    String nota = null;
    Detector d = modelos.tomar(shaDet);
    if (d == null) {
      nota = shaDet == null ? "sin modelo de detector"
          : modelos.error() != null ? modelos.error() : "cargando el detector";
    } else {
      try {
        cajas = d.detectar(imagen, p.umbralDetector());
      } catch (DetectorException e) {
        nota = "detector: " + e.getMessage();
      } finally {
        modelos.devolver(shaDet, d);
      }
    }
    if (cajas.size() > MAX_CAJAS) {
      cajas = cajas.subList(0, MAX_CAJAS);
    }
    if (cajas.isEmpty()) {
      filtro.procesar(horaMs, List.of());
      publicar(camara, horaMs, jpeg, imagen, List.of(), nota);
      return;
    }
    cont.conCaras.incrementAndGet();

    // 2. Embeddings con el modelo vigente.
    Galeria g = estado.galeria();
    if (g.version() == 0) {
      publicar(camara, horaMs, jpeg, imagen, sinNombre(cajas), "sin modelo de embeddings");
      return;
    }
    List<byte[]> recortes = new ArrayList<>(cajas.size());
    for (Deteccion c : cajas) {
      recortes.add(c.recorte());
    }
    float[][] vectores;
    try {
      vectores = servicios.embed(g.sha(), recortes).get(p.plazoEmbedMs(), TimeUnit.MILLISECONDS);
    } catch (ExecutionException | TimeoutException e) {
      cont.sinIA.incrementAndGet();
      Throwable causa = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
      publicar(camara, horaMs, jpeg, imagen, sinNombre(cajas), "IA: " + causa.getMessage());
      return;
    }

    // 3. Galería y 4. filtro temporal.
    List<FiltroTemporal.Cara> caras = new ArrayList<>(cajas.size());
    List<Galeria.Coincidencia> coincidencias = new ArrayList<>(cajas.size());
    for (int i = 0; i < cajas.size(); i++) {
      Deteccion c = cajas.get(i);
      Galeria.Coincidencia m = g.comparar(vectores[i], p.umbralSimilitud());
      coincidencias.add(m);
      caras.add(new FiltroTemporal.Cara(c.x(), c.y(), c.ancho(), c.alto(), m.personaId(), m.similitud()));
    }
    List<Integer> eventos = filtro.procesar(horaMs, caras);
    List<VistaCamaras.Caja> dibujo = new ArrayList<>(cajas.size());
    for (int i = 0; i < cajas.size(); i++) {
      FiltroTemporal.Cara c = caras.get(i);
      dibujo.add(new VistaCamaras.Caja(c.x(), c.y(), c.ancho(), c.alto(), c.personaId(),
          coincidencias.get(i).nombre(), c.similitud(), eventos.contains(i)));
    }
    publicar(camara, horaMs, jpeg, imagen, dibujo, null);
    if (eventos.isEmpty()) {
      return;
    }

    // 5. Almacén y DETECTION (en segundo plano: el hilo de la cámara sigue con el próximo frame).
    List<FiltroTemporal.Cara> enEvento = new ArrayList<>(eventos.size());
    for (int i : eventos) {
      enEvento.add(caras.get(i));
    }
    cont.eventos.addAndGet(enEvento.size());
    cont.propuestas.incrementAndGet();
    int version = g.version();
    servicios.guardarFrame(jpeg)
        .thenCompose(shaFrame -> servicios.proponerDeteccion(
            cuerpoDeteccion(p.idInstancia(), camara, horaMs, version, shaFrame, enEvento)))
        .whenComplete((resultado, err) -> {
          if (err == null && resultado == 0) {
            cont.confirmadas.incrementAndGet();
            long ahora = System.currentTimeMillis();
            vista.latencia(camara, ahora, ahora - horaMs);
          } else {
            cont.fallidas.incrementAndGet();
            System.err.println("camaras: DETECTION de la cámara " + camara + " no se registró: "
                + (err != null ? err : "resultado " + resultado));
          }
        });
  }

  private void publicar(int camara, long horaMs, byte[] jpeg, ImagenGris img, List<VistaCamaras.Caja> cajas,
      String nota) {
    vista.publicar(new VistaCamaras.Fotograma(camara, horaMs, jpeg, img.ancho(), img.alto(), cajas, nota));
  }

  private static List<VistaCamaras.Caja> sinNombre(List<Deteccion> cajas) {
    List<VistaCamaras.Caja> l = new ArrayList<>(cajas.size());
    for (Deteccion c : cajas) {
      l.add(new VistaCamaras.Caja(c.x(), c.y(), c.ancho(), c.alto(), 0, null, Float.NaN, false));
    }
    return l;
  }

  /**
   * Cuerpo de {@code DETECTION} (maquina-estados.md §2.1): {@code u8 idInstancia}, {@code u16 cámara},
   * {@code u64 horaMs}, {@code u32 versiónModelo}, {@code sha frame}, {@code u16 n} y por caja {@code u16 x, y,
   * ancho, alto}, {@code u32 personaId}, {@code f32 similitud}.
   */
  public static byte[] cuerpoDeteccion(int idInstancia, int camara, long horaMs, int version, byte[] shaFrame,
      List<FiltroTemporal.Cara> caras) {
    if (caras.isEmpty() || caras.size() > MAX_CAJAS) {
      throw new IllegalArgumentException("DETECTION lleva de 1 a 32 cajas: " + caras.size());
    }
    WireWriter w = new WireWriter().u8(idInstancia).u16(camara).u64(horaMs).u32(version).bytes(shaFrame)
        .u16(caras.size());
    for (FiltroTemporal.Cara c : caras) {
      int x = Math.max(0, Math.min(0xFFFF, c.x()));
      int y = Math.max(0, Math.min(0xFFFF, c.y()));
      int an = Math.max(1, Math.min(0xFFFF, c.ancho()));
      int al = Math.max(1, Math.min(0xFFFF, c.alto()));
      float s = Float.isNaN(c.similitud()) ? 0f : Math.max(-1f, Math.min(1f, c.similitud()));
      w.u16(x).u16(y).u16(an).u16(al).u32(c.personaId()).u32(Float.floatToIntBits(s));
    }
    return w.toBytes();
  }
}
