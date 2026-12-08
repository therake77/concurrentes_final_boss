package cc4p1.nn;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

public class ConvLayer implements Layer {
  private final MatOps ops;
  private final Matriz kernel;
  private final Matriz bias;
  private final MatOps.Activation activation;
  private final int in_channels;
  private final int in_height;
  private final int in_width;
  private final int kernelSize;
  private final int stride;
  private final int padding;
  private Matriz lastCols;
  private Matriz lastOutput;
  private Matriz dKernel;
  private Matriz dBias;
  private final Matriz accKernel;
  private final Matriz accBias;

  public ConvLayer(int in_channels, int in_height, int in_width, int out_channels,
                   int kernelSize, int stride, int padding,
                   MatOps.Activation activation, MatOps ops) {
    this.ops = ops;
    this.activation = activation;
    this.in_channels = in_channels;
    this.in_height = in_height;
    this.in_width = in_width;
    this.kernelSize = kernelSize;
    this.stride = stride;
    this.padding = padding;
    this.kernel = new Matriz(out_channels, in_channels * kernelSize * kernelSize);
    this.bias = new Matriz(1, out_channels);
    this.accKernel = new Matriz(this.kernel.n_rows, this.kernel.n_cols);
    this.accBias = new Matriz(1, out_channels);
  }

  /** Replica que comparte kernel y bias (solo lectura) con caches propias. */
  private ConvLayer(ConvLayer base, MatOps ops) {
    this.ops = ops;
    this.activation = base.activation;
    this.in_channels = base.in_channels;
    this.in_height = base.in_height;
    this.in_width = base.in_width;
    this.kernelSize = base.kernelSize;
    this.stride = base.stride;
    this.padding = base.padding;
    this.kernel = base.kernel;
    this.bias = base.bias;
    this.accKernel = new Matriz(base.accKernel.n_rows, base.accKernel.n_cols);
    this.accBias = new Matriz(1, base.bias.n_cols);
  }

  public static ConvLayer readFrom(DataInputStream in, MatOps ops) throws IOException {
    int type = in.readInt();
    if (type != TYPE_CONV) {
      throw new IllegalArgumentException("ConvLayer: tipo de capa inesperado " + type);
    }
    int channels = in.readInt();
    int height = in.readInt();
    int width = in.readInt();
    int out_channels = in.readInt();
    int k = in.readInt();
    int s = in.readInt();
    int p = in.readInt();
    int act = in.readInt();
    if (act < 0 || act >= MatOps.Activation.values().length) {
      throw new IllegalArgumentException("ConvLayer: activación desconocida " + act);
    }
    ConvLayer layer = new ConvLayer(channels, height, width, out_channels, k, s, p,
        MatOps.Activation.values()[act], ops);
    layer.kernel.readFrom(in);
    layer.bias.readFrom(in);
    return layer;
  }

  public void init(int seed) {
    this.kernel.fill(seed);
    Arrays.fill(this.bias.data, 0.0);
  }

  public Layer replica(MatOps ops) {
    return new ConvLayer(this, ops);
  }

  public Matriz forward(Matriz input) throws IllegalArgumentException {
    if (input.n_rows != in_channels || input.n_cols != in_height * in_width) {
      throw new IllegalArgumentException(
          "ConvLayer: se esperaba " + in_channels + "x" + (in_height * in_width)
              + ", se recibió " + input.n_rows + "x" + input.n_cols);
    }
    Matriz cols = ops.im2col(input, in_channels, in_height, in_width, kernelSize, stride, padding);
    Matriz out = ops.matMul(kernel, cols);
    for (int c = 0; c < out.n_rows; c++) {
      double b = bias.data[c];
      int row = c * out.n_cols;
      for (int j = 0; j < out.n_cols; j++) {
        out.data[row + j] += b;
      }
    }
    ops.applyActivation(out, activation);
    this.lastCols = cols;
    this.lastOutput = out;
    return out;
  }

  /**
   * Forward de un rango de filtros de salida {@code [f0, f1)}: el micro chunk
   * Conv. Reutiliza im2col + matMul; no actualiza los caches de entrenamiento
   * (es solo inferencia).
   */
  public Matriz forwardRange(Matriz input, int f0, int f1) throws IllegalArgumentException {
    if (input.n_rows != in_channels || input.n_cols != in_height * in_width) {
      throw new IllegalArgumentException(
          "ConvLayer: se esperaba " + in_channels + "x" + (in_height * in_width)
              + ", se recibió " + input.n_rows + "x" + input.n_cols);
    }
    int outChannels = kernel.n_rows;
    if (f0 < 0 || f1 > outChannels || f0 >= f1) {
      throw new IllegalArgumentException(
          "ConvLayer: rango de filtros inválido [" + f0 + ", " + f1 + ") de " + outChannels);
    }
    Matriz cols = ops.im2col(input, in_channels, in_height, in_width, kernelSize, stride, padding);
    int k2 = in_channels * kernelSize * kernelSize;
    int nf = f1 - f0;
    Matriz subKernel = new Matriz(nf, k2);
    System.arraycopy(kernel.data, f0 * k2, subKernel.data, 0, nf * k2);
    Matriz out = ops.matMul(subKernel, cols);
    for (int c = 0; c < nf; c++) {
      double b = bias.data[f0 + c];
      int row = c * out.n_cols;
      for (int j = 0; j < out.n_cols; j++) {
        out.data[row + j] += b;
      }
    }
    ops.applyActivation(out, activation);
    return out;
  }

  public Matriz backward(Matriz gradOutput) throws IllegalArgumentException {
    if (lastCols == null || lastOutput == null) {
      throw new IllegalArgumentException("ConvLayer: backward requiere un forward previo");
    }
    if (gradOutput.n_rows != lastOutput.n_rows || gradOutput.n_cols != lastOutput.n_cols) {
      throw new IllegalArgumentException(
          "ConvLayer: gradiente de salida " + gradOutput.n_rows + "x" + gradOutput.n_cols
              + " no coincide con la salida " + lastOutput.n_rows + "x" + lastOutput.n_cols);
    }
    Matriz dZ = ops.activationGrad(gradOutput, lastOutput, activation);
    this.dKernel = ops.matMulBT(dZ, lastCols);
    this.dBias = ops.sumCols(dZ).reshape(1, dZ.n_rows);
    Matriz dCols = ops.matMulAT(kernel, dZ);
    return ops.col2im(dCols, in_channels, in_height, in_width, kernelSize, stride, padding);
  }

  public boolean hasParams() {
    return true;
  }

  public Matriz paramWeights() {
    return this.kernel;
  }

  public Matriz paramBias() {
    return this.bias;
  }

  public Matriz gradWeights() {
    return this.accKernel;
  }

  public Matriz gradBias() {
    return this.accBias;
  }

  public void zeroGrad() {
    Arrays.fill(this.accKernel.data, 0.0);
    Arrays.fill(this.accBias.data, 0.0);
  }

  public void accumulateGrad() {
    double[] acc = this.accKernel.data;
    double[] d = this.dKernel.data;
    for (int i = 0; i < acc.length; i++) {
      acc[i] += d[i];
    }
    double[] accB = this.accBias.data;
    double[] dB = this.dBias.data;
    for (int i = 0; i < accB.length; i++) {
      accB[i] += dB[i];
    }
  }

  public Matriz getKernel() {
    return this.kernel;
  }

  public Matriz getBias() {
    return this.bias;
  }

  public MatOps.Activation getActivation() {
    return this.activation;
  }

  public int getInChannels() {
    return this.in_channels;
  }

  public int getInHeight() {
    return this.in_height;
  }

  public int getInWidth() {
    return this.in_width;
  }

  public int getKernelSize() {
    return this.kernelSize;
  }

  public int getStride() {
    return this.stride;
  }

  public int getPadding() {
    return this.padding;
  }

  public Matriz getDKernel() {
    return this.dKernel;
  }

  public Matriz getDBias() {
    return this.dBias;
  }

  public void writeTo(DataOutputStream out) throws IOException {
    out.writeInt(TYPE_CONV);
    out.writeInt(this.in_channels);
    out.writeInt(this.in_height);
    out.writeInt(this.in_width);
    out.writeInt(this.kernel.n_rows);
    out.writeInt(this.kernelSize);
    out.writeInt(this.stride);
    out.writeInt(this.padding);
    out.writeInt(this.activation.ordinal());
    this.kernel.writeTo(out);
    this.bias.writeTo(out);
  }
}
