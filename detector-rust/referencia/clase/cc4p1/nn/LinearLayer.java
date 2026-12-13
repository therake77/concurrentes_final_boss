package cc4p1.nn;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

public class LinearLayer implements Layer {
  private final MatOps ops;
  private final Matriz weights;
  private final Matriz bias;
  private final MatOps.Activation activation;
  private Matriz lastInput;
  private Matriz lastOutput;
  private Matriz dWeights;
  private Matriz dBias;
  private final Matriz accWeights;
  private final Matriz accBias;

  public LinearLayer(int n_in, int n_out, MatOps.Activation activation, MatOps ops) {
    this.ops = ops;
    this.activation = activation;
    this.weights = new Matriz(n_in, n_out);
    this.bias = new Matriz(1, n_out);
    this.accWeights = new Matriz(n_in, n_out);
    this.accBias = new Matriz(1, n_out);
  }

  /** Replica que comparte pesos y sesgos (solo lectura) con caches propias. */
  private LinearLayer(LinearLayer base, MatOps ops) {
    this.ops = ops;
    this.activation = base.activation;
    this.weights = base.weights;
    this.bias = base.bias;
    this.accWeights = new Matriz(base.weights.n_rows, base.weights.n_cols);
    this.accBias = new Matriz(1, base.bias.n_cols);
  }

  public static LinearLayer readFrom(DataInputStream in, MatOps ops) throws IOException {
    int type = in.readInt();
    if (type != TYPE_LINEAR) {
      throw new IllegalArgumentException("LinearLayer: tipo de capa inesperado " + type);
    }
    int n_in = in.readInt();
    int n_out = in.readInt();
    int act = in.readInt();
    if (act < 0 || act >= MatOps.Activation.values().length) {
      throw new IllegalArgumentException("LinearLayer: activación desconocida " + act);
    }
    LinearLayer layer = new LinearLayer(n_in, n_out, MatOps.Activation.values()[act], ops);
    layer.weights.readFrom(in);
    layer.bias.readFrom(in);
    return layer;
  }

  public void init(int seed) {
    this.weights.fill(seed);
    Arrays.fill(this.bias.data, 0.0);
  }

  public Layer replica(MatOps ops) {
    return new LinearLayer(this, ops);
  }

  public Matriz forward(Matriz input) throws IllegalArgumentException {
    if (input.n_cols != weights.n_rows) {
      throw new IllegalArgumentException(
          "LinearLayer: se esperaban " + weights.n_rows + " entradas, se recibieron " + input.n_cols);
    }
    Matriz out = ops.matMul(input, weights);
    ops.addBias(out, bias);
    ops.applyActivation(out, activation);
    this.lastInput = input;
    this.lastOutput = out;
    return out;
  }

  /**
   * Forward de un rango de neuronas de salida {@code [n0, n1)}: el micro chunk
   * MLP. No actualiza los caches de entrenamiento (es solo inferencia).
   */
  public Matriz forwardRange(Matriz input, int n0, int n1) throws IllegalArgumentException {
    if (input.n_cols != weights.n_rows) {
      throw new IllegalArgumentException(
          "LinearLayer: se esperaban " + weights.n_rows + " entradas, se recibieron " + input.n_cols);
    }
    int nOut = weights.n_cols;
    if (n0 < 0 || n1 > nOut || n0 >= n1) {
      throw new IllegalArgumentException(
          "LinearLayer: rango de neuronas inválido [" + n0 + ", " + n1 + ") de " + nOut);
    }
    int nIn = weights.n_rows;
    int nf = n1 - n0;
    Matriz subWeights = new Matriz(nIn, nf);
    for (int i = 0; i < nIn; i++) {
      System.arraycopy(weights.data, i * nOut + n0, subWeights.data, i * nf, nf);
    }
    Matriz out = ops.matMul(input, subWeights);
    for (int j = 0; j < nf; j++) {
      double b = bias.data[n0 + j];
      for (int r = 0; r < out.n_rows; r++) {
        out.data[r * nf + j] += b;
      }
    }
    ops.applyActivation(out, activation);
    return out;
  }

  public Matriz backward(Matriz gradOutput) throws IllegalArgumentException {
    if (lastInput == null || lastOutput == null) {
      throw new IllegalArgumentException("LinearLayer: backward requiere un forward previo");
    }
    if (gradOutput.n_rows != lastOutput.n_rows || gradOutput.n_cols != lastOutput.n_cols) {
      throw new IllegalArgumentException(
          "LinearLayer: gradiente de salida " + gradOutput.n_rows + "x" + gradOutput.n_cols
              + " no coincide con la salida " + lastOutput.n_rows + "x" + lastOutput.n_cols);
    }
    Matriz dZ = ops.activationGrad(gradOutput, lastOutput, activation);
    this.dWeights = ops.matMulAT(lastInput, dZ);
    this.dBias = ops.sumRows(dZ);
    return ops.matMulBT(dZ, weights);
  }

  public boolean hasParams() {
    return true;
  }

  public Matriz paramWeights() {
    return this.weights;
  }

  public Matriz paramBias() {
    return this.bias;
  }

  public Matriz gradWeights() {
    return this.accWeights;
  }

  public Matriz gradBias() {
    return this.accBias;
  }

  public void zeroGrad() {
    Arrays.fill(this.accWeights.data, 0.0);
    Arrays.fill(this.accBias.data, 0.0);
  }

  public void accumulateGrad() {
    double[] acc = this.accWeights.data;
    double[] d = this.dWeights.data;
    for (int i = 0; i < acc.length; i++) {
      acc[i] += d[i];
    }
    double[] accB = this.accBias.data;
    double[] dB = this.dBias.data;
    for (int i = 0; i < accB.length; i++) {
      accB[i] += dB[i];
    }
  }

  public Matriz getWeights() {
    return this.weights;
  }

  public Matriz getBias() {
    return this.bias;
  }

  public MatOps.Activation getActivation() {
    return this.activation;
  }

  public Matriz getDWeights() {
    return this.dWeights;
  }

  public Matriz getDBias() {
    return this.dBias;
  }

  public void writeTo(DataOutputStream out) throws IOException {
    out.writeInt(TYPE_LINEAR);
    out.writeInt(this.weights.n_rows);
    out.writeInt(this.weights.n_cols);
    out.writeInt(this.activation.ordinal());
    this.weights.writeTo(out);
    this.bias.writeTo(out);
  }
}
