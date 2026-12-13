package cc4p1.nn;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Max pooling 2D sobre la forma de imagen {@code (channels, height*width)}.
 * Guarda el indice del maximo durante el forward para repartir el gradiente en
 * el backward.
 */
public class MaxPoolLayer implements Layer {
  private final int channels;
  private final int inHeight;
  private final int inWidth;
  private final int kernelSize;
  private final int stride;
  private final int outHeight;
  private final int outWidth;

  private int[] argmax;
  private int lastChannels;
  private int lastHeight;
  private int lastWidth;

  public MaxPoolLayer(int channels, int height, int width, int kernelSize, int stride) {
    this.channels = channels;
    this.inHeight = height;
    this.inWidth = width;
    this.kernelSize = kernelSize;
    this.stride = stride;
    this.outHeight = (height - kernelSize) / stride + 1;
    this.outWidth = (width - kernelSize) / stride + 1;
  }

  public static MaxPoolLayer readFrom(DataInputStream in, MatOps ops) throws IOException {
    int type = in.readInt();
    if (type != TYPE_MAXPOOL) {
      throw new IllegalArgumentException("MaxPoolLayer: tipo de capa inesperado " + type);
    }
    int c = in.readInt();
    int h = in.readInt();
    int w = in.readInt();
    int k = in.readInt();
    int s = in.readInt();
    return new MaxPoolLayer(c, h, w, k, s);
  }

  public void init(int seed) {
  }

  public Layer replica(MatOps ops) {
    return new MaxPoolLayer(channels, inHeight, inWidth, kernelSize, stride);
  }

  public Matriz forward(Matriz input) throws IllegalArgumentException {
    if (input.n_rows != channels || input.n_cols != inHeight * inWidth) {
      throw new IllegalArgumentException(
          "MaxPoolLayer: se esperaba " + channels + "x" + (inHeight * inWidth)
              + ", se recibió " + input.n_rows + "x" + input.n_cols);
    }
    this.lastChannels = input.n_rows;
    this.lastHeight = inHeight;
    this.lastWidth = inWidth;
    this.argmax = new int[channels * outHeight * outWidth];
    Matriz out = new Matriz(channels, outHeight * outWidth);
    for (int c = 0; c < channels; c++) {
      int chIn = c * inHeight * inWidth;
      int chOut = c * outHeight * outWidth;
      for (int oh = 0; oh < outHeight; oh++) {
        for (int ow = 0; ow < outWidth; ow++) {
          int best = -1;
          double bestVal = Double.NEGATIVE_INFINITY;
          for (int ki = 0; ki < kernelSize; ki++) {
            int ih = oh * stride + ki;
            for (int kj = 0; kj < kernelSize; kj++) {
              int iw = ow * stride + kj;
              int idx = chIn + ih * inWidth + iw;
              double v = input.data[idx];
              if (v > bestVal) {
                bestVal = v;
                best = idx;
              }
            }
          }
          int outIdx = chOut + oh * outWidth + ow;
          out.data[outIdx] = bestVal;
          this.argmax[outIdx] = best;
        }
      }
    }
    return out;
  }

  public Matriz backward(Matriz gradOutput) throws IllegalArgumentException {
    if (this.argmax == null) {
      throw new IllegalArgumentException("MaxPoolLayer: backward requiere un forward previo");
    }
    if (gradOutput.n_rows != channels || gradOutput.n_cols != outHeight * outWidth) {
      throw new IllegalArgumentException(
          "MaxPoolLayer: gradiente de salida " + gradOutput.n_rows + "x" + gradOutput.n_cols
              + " no coincide con la salida " + channels + "x" + (outHeight * outWidth));
    }
    Matriz grad = new Matriz(lastChannels, lastHeight * lastWidth);
    for (int i = 0; i < gradOutput.data.length; i++) {
      grad.data[this.argmax[i]] += gradOutput.data[i];
    }
    return grad;
  }

  public void writeTo(DataOutputStream out) throws IOException {
    out.writeInt(TYPE_MAXPOOL);
    out.writeInt(this.channels);
    out.writeInt(this.inHeight);
    out.writeInt(this.inWidth);
    out.writeInt(this.kernelSize);
    out.writeInt(this.stride);
  }

  public int getOutputHeight() {
    return this.outHeight;
  }

  public int getOutputWidth() {
    return this.outWidth;
  }

  public int getChannels() {
    return this.channels;
  }

  public int getInHeight() {
    return this.inHeight;
  }

  public int getInWidth() {
    return this.inWidth;
  }

  public int getKernelSize() {
    return this.kernelSize;
  }

  public int getStride() {
    return this.stride;
  }
}
