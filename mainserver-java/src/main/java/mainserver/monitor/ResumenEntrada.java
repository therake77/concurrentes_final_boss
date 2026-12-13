package mainserver.monitor;

import java.util.HexFormat;
import java.util.Locale;
import java.util.function.IntFunction;
import mainserver.node.In;
import mainserver.wire.Sobre;

/**
 * Texto corto de una entrada del log para el monitor (D-36): tipo, origen y un resumen del cuerpo según
 * {@code maquina-estados.md} §2. Sin estado; si el cuerpo no se puede leer, lo dice.
 */
public final class ResumenEntrada {
  private ResumenEntrada() {}

  /** Tipo, origen/seq, resumen y resultado. */
  public record Texto(String tipo, String origen, String resumen, String resultado) {}

  public static Texto resumir(byte[] entrada, int resultado, IntFunction<String> persona,
      IntFunction<String> camara) {
    String res = resultado(resultado);
    if (entrada.length == 0) {
      return new Texto("(vacía)", "", "no-op del consenso", res);
    }
    Sobre s = Sobre.decodificar(entrada);
    if (s == null) {
      return new Texto("?", "", "sobre ilegible", res);
    }
    String origen = s.origen() + "/" + s.seq();
    try {
      In in = new In(s.cuerpo());
      switch (s.tipo()) {
        case 1: {
          int inst = in.u8();
          int cam = in.u16();
          in.u64();
          long version = in.u32();
          in.bytes();
          int n = in.u16();
          StringBuilder b = new StringBuilder();
          if (inst == 0) {
            b.append("sintética");
          } else {
            b.append("instancia ").append(inst).append(", cámara ").append(cam);
            String nc = camara.apply(cam);
            if (nc != null) {
              b.append(" (").append(nc).append(')');
            }
            b.append(", modelo v").append(version);
          }
          b.append(":");
          for (int i = 0; i < n; i++) {
            in.u16();
            in.u16();
            in.u16();
            in.u16();
            int pid = (int) in.u32();
            float sim = Float.intBitsToFloat((int) in.u32());
            String nombre = pid == 0 ? "desconocido" : persona.apply(pid);
            b.append(i == 0 ? " " : "; ").append(nombre != null ? nombre : "persona " + pid)
                .append(String.format(Locale.ROOT, " %.2f", sim));
          }
          return new Texto("DETECTION", origen, b.toString(), res);
        }
        case 2:
          return new Texto("MANUAL_ENTRY", origen, "«" + in.str() + "»", res);
        case 3: {
          String nombre = in.str();
          int n = in.u16();
          for (int i = 0; i < 2 * n; i++) {
            in.bytes();
          }
          return new Texto("PERSON_ADD", origen, nombre + ", " + n + " fotos, modelo v" + in.u32(), res);
        }
        case 5: {
          int tipo = in.u8();
          String sha = HexFormat.of().formatHex(in.bytes(), 0, 8);
          String extra = tipo == 2 ? ", galería de " + in.u16() + " personas" : "";
          return new Texto("MODEL_ACTIVE", origen, (tipo == 1 ? "detector " : tipo == 2 ? "embeddings " : "tipo "
              + tipo + " ") + sha + extra, res);
        }
        case 6: {
          int cam = in.u16();
          String url = in.str();
          return new Texto("CAMERA_ADD", origen, "cámara " + cam + " «" + in.str() + "» " + url, res);
        }
        case 7:
          return new Texto("CAMERA_REMOVE", origen, "cámara " + in.u16(), res);
        case 8: {
          int id = in.u8();
          int motivo = in.u8();
          return new Texto("INSTANCE_DOWN", origen, "instancia " + id + (motivo == 1 ? " sin latidos"
              : motivo == 2 ? " con el módulo de cámaras caído" : " motivo " + motivo), res);
        }
        case 9:
          return new Texto("INSTANCE_UP", origen, "instancia " + in.u8(), res);
        case 10: {
          int tipo = in.u8();
          int modo = in.u8();
          String arq = in.str();
          in.bytes();
          in.bytes();
          long epocas = in.u32();
          return new Texto("TRAIN_REQUEST", origen, (tipo == 1 ? "detector" : "embeddings") + ", "
              + (modo == 1 ? "secuencial" : "distribuido") + ", " + arq + ", " + epocas + " épocas", res);
        }
        default:
          return new Texto("tipo " + s.tipo(), origen, "", res);
      }
    } catch (In.Malformed m) {
      return new Texto("tipo " + s.tipo(), origen, "cuerpo ilegible", res);
    }
  }

  public static String resultado(int r) {
    switch (r) {
      case 0: return "OK";
      case 1: return "MAL_FORMADA";
      case 30: return "TIPO_DESCONOCIDO";
      case 31: return "CAMPO_INVÁLIDO";
      case 32: return "YA_EXISTE";
      case 33: return "NO_EXISTE";
      case 34: return "VERSIÓN_OBSOLETA";
      case 35: return "GALERÍA_DESACTUALIZADA";
      case 0xFFFE: return "INTERNO";
      case 0xFFFF: return "DUPLICADO";
      case -1: return "rechazada";
      default: return String.valueOf(r);
    }
  }
}
