import cc4p1.nn.ConvLayer;
import cc4p1.nn.FlattenLayer;
import cc4p1.nn.Layer;
import cc4p1.nn.LinearLayer;
import cc4p1.nn.MatOps;
import cc4p1.nn.Matriz;
import cc4p1.nn.MaxPoolLayer;
import cc4p1.nn.Model;
import cc4p1.nn.PesosIO;
import cc4p1.train.SoftmaxCrossEntropy;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Genera el golden de gradientes ("CUBD") con el framework Java de open-ai-cubes, para comparar el backward
 * del AIWorker en C++. Herramienta de desarrollo: no es parte del sistema.
 *
 * <p>Compilar y correr (desde aiworker-cpp/):
 * <pre>
 *   javac -d build/gen -sourcepath ../open-ai-cubes/src herramientas/GenGradGolden.java
 *   java -cp build/gen GenGradGolden build/grad-golden.bin
 * </pre>
 *
 * <p>Los pesos se pasan por CUBW (float32) y se vuelven a leer antes de calcular, y las entradas se redondean
 * a float32, para que Java y C++ partan exactamente de los mismos números. El formato está descrito en
 * pruebas/pruebas.cpp (pruebaGoldenGradientes).
 */
public final class GenGradGolden {
  private static final int CANALES = 1;
  private static final int ALTO = 8;
  private static final int ANCHO = 8;
  private static final int[] OBJETIVOS = {3, 0, 4};

  private GenGradGolden() {
  }

  public static void main(String[] args) throws IOException {
    String salida = args.length > 0 ? args[0] : "build/grad-golden.bin";
    MatOps ops = new MatOps(1);

    Model inicial = new Model(77);
    inicial.add(new ConvLayer(CANALES, ALTO, ANCHO, 4, 3, 1, 1, MatOps.Activation.RELU, ops));
    inicial.add(new MaxPoolLayer(4, ALTO, ANCHO, 2, 2));
    inicial.add(new FlattenLayer());
    inicial.add(new LinearLayer(64, 5, MatOps.Activation.LINEAR, ops));

    ByteArrayOutputStream bufPesos = new ByteArrayOutputStream();
    PesosIO.writeTo(new DataOutputStream(bufPesos), inicial);
    byte[] pesos = bufPesos.toByteArray();
    Model modelo = PesosIO.readFrom(new DataInputStream(new ByteArrayInputStream(pesos)), ops);

    int n = CANALES * ALTO * ANCHO;
    double[][] entradas = new double[OBJETIVOS.length][n];
    for (int s = 0; s < OBJETIVOS.length; s++) {
      for (int i = 0; i < n; i++) {
        entradas[s][i] = (float) (Math.sin(i * 0.31 + s) * 0.8);
      }
    }

    modelo.zeroGrad();
    double perdidaTotal = 0.0;
    Matriz dxUltima = null;
    for (int s = 0; s < OBJETIVOS.length; s++) {
      Matriz logits = modelo.forward(new Matriz(entradas[s].clone(), CANALES, ALTO * ANCHO));
      perdidaTotal += SoftmaxCrossEntropy.loss(logits, OBJETIVOS[s]);
      dxUltima = modelo.backward(SoftmaxCrossEntropy.grad(logits, OBJETIVOS[s]));
      modelo.accumulateGrad();
    }

    try (DataOutputStream out = new DataOutputStream(new FileOutputStream(salida))) {
      out.writeBytes("CUBD");
      out.writeInt(1);
      out.writeInt(pesos.length);
      out.write(pesos);
      out.writeInt(CANALES);
      out.writeInt(ALTO);
      out.writeInt(ANCHO);
      out.writeInt(OBJETIVOS.length);
      for (int s = 0; s < OBJETIVOS.length; s++) {
        for (double v : entradas[s]) {
          out.writeFloat((float) v);
        }
        out.writeInt(OBJETIVOS[s]);
      }
      out.writeDouble(perdidaTotal);
      int matrices = 0;
      for (Layer capa : modelo.getLayers()) {
        if (capa.hasParams()) {
          matrices += 2;
        }
      }
      out.writeInt(matrices);
      for (Layer capa : modelo.getLayers()) {
        if (capa.hasParams()) {
          escribir(out, capa.gradWeights());
          escribir(out, capa.gradBias());
        }
      }
      escribir(out, dxUltima);
    }
    System.out.println("escrito " + salida + " (pérdida total " + perdidaTotal + ")");
  }

  private static void escribir(DataOutputStream out, Matriz m) throws IOException {
    out.writeInt(m.data.length);
    for (double v : m.data) {
      out.writeDouble(v);
    }
  }
}
