package barrido;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Pruebas del cálculo del resumen con métricas sintéticas (no necesitan un clúster). */
public final class PruebasBarrido {
  private PruebasBarrido() {}

  static int pasaron, fallaron;

  static void check(boolean c, String msg) {
    if (!c) throw new AssertionError(msg);
  }

  static void prueba(String nombre, Runnable r) {
    try {
      r.run();
      pasaron++;
      System.out.println("  ok    " + nombre);
    } catch (AssertionError | RuntimeException e) {
      fallaron++;
      System.out.println("  FALLA " + nombre + ": " + e.getMessage());
    }
  }

  static Resumen.Fila fila(long t, int inst, int cam, long procesados) {
    return new Resumen.Fila(t, inst, cam, procesados * 3, procesados, 0, procesados / 10, 0.25 + inst / 100.0, 100 + inst);
  }

  public static void main(String[] args) {
    prueba("incremento con base antes de la ventana y reinicio del contador", () -> {
      List<Resumen.Fila> s = List.of(fila(0, 1, 1, 10), fila(1000, 1, 1, 13), fila(2000, 1, 1, 2), fila(3000, 1, 1, 5),
          fila(4000, 1, 1, 99));
      check(Resumen.incremento(s, 0, 3000, Resumen.Fila::procesados) == 3 + 2 + 3, "incremento");
    });
    prueba("fps por cámara, cámaras sin datos y saturación por fps", () -> {
      List<Resumen.Fila> f = new ArrayList<>();
      for (int t = 0; t <= 10; t++) {
        f.add(fila(t * 1000L, 1, 1, 3L * t)); // 3 fps
        f.add(fila(t * 1000L, 2, 2, 2L * t)); // 2 fps
      }
      Resumen.Resultado r = Resumen.calcular(new Resumen.Punto("x", 3, 0, 10_000, 20), 3, 1, f, List.of());
      check(r.camarasConDatos() == 2, "con datos " + r.camarasConDatos());
      check(Math.abs(r.fpsMedio() - 5.0 / 3) < 1e-9, "medio " + r.fpsMedio());
      check(r.fpsMin() == 0, "la cámara 3 no procesó");
      check(r.saturado().startsWith("sí"), r.saturado());
      check(Math.abs(r.deteccionesPorS() - 2) < 1e-9, "det/s");
      check(r.cpu().size() == 2 && Math.abs(r.cpu().get(1) - 0.26) < 1e-9, "cpu " + r.cpu());
      check(r.heap().get(2) == 102, "heap");
    });
    prueba("latencias de la ventana: p50, p99 y saturación por p99", () -> {
      List<Resumen.Fila> f = new ArrayList<>();
      for (int t = 0; t <= 10; t++) f.add(fila(t * 1000L, 1, 1, 3L * t));
      List<Resumen.Latencia> l = new ArrayList<>();
      for (int i = 1; i <= 100; i++) l.add(new Resumen.Latencia(i * 50L, 1, 1, i * 10L));
      l.add(new Resumen.Latencia(20_000, 1, 1, 99_999)); // fuera de la ventana
      Resumen.Resultado r = Resumen.calcular(new Resumen.Punto("x", 1, 0, 10_000, 0), 3, 1, f, l);
      check(r.muestrasLat() == 100, "muestras " + r.muestrasLat());
      check(r.p50() == 510 && r.p99() == 990, r.p50() + " " + r.p99());
      check(r.saturado().equals("no"), r.saturado());
      l.add(new Resumen.Latencia(9_000, 1, 1, 5_000));
      l.add(new Resumen.Latencia(9_001, 1, 1, 5_000));
      check(Resumen.calcular(new Resumen.Punto("x", 1, 0, 10_000, 0), 3, 1, f, l).saturado().contains("p99"), "p99");
    });
    prueba("reasignación tras una caída", () -> {
      List<Resumen.Fila> f = new ArrayList<>();
      for (int t = 0; t <= 5; t++) {
        f.add(fila(t * 1000L, 1, 1, t));
        f.add(fila(t * 1000L, 2, 2, t));
      }
      f.add(fila(7000, 2, 1, 0)); // asignada, aún sin procesar
      f.add(fila(8000, 2, 1, 3));
      f.add(fila(8000, 2, 2, 8));
      Map<Integer, Long> r = Resumen.reasignacion(f, 5500);
      check(r.equals(Map.of(1, 2500L)), r.toString());
    });
    System.out.println("barrido: " + pasaron + " pasaron, " + fallaron + " fallaron");
    System.exit(fallaron == 0 ? 0 : 1);
  }
}
