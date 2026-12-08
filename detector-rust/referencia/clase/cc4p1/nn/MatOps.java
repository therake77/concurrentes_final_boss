package cc4p1.nn;

/*
 * Copia de open-ai-cubes (D-25). Cambios respecto del original, solo de velocidad (mismos resultados salvo el
 * orden de las sumas en coma flotante): productos de matrices en métodos con los arreglos como parámetros,
 * matMulBT como producto con la traspuesta cuando conviene (y con cuatro acumuladores cuando no), activaciones sin llamada virtual por elemento e im2col/col2im sin
 * comprobar límites cuando no hay relleno. El detector las compara contra los bucles originales en sus pruebas.
 */

public class MatOps {
  private final int n_threads;

  public MatOps() {
    this(Runtime.getRuntime().availableProcessors());
  }

  public MatOps(int n_threads) {
    if (n_threads < 1) {
      throw new IllegalArgumentException("MatOps: se requiere al menos un hilo de trabajo");
    }
    this.n_threads = n_threads;
  }

  public int getThreads() {
    return this.n_threads;
  }

  private interface RangeOp {
    void run(int start, int end);
  }

  private final class Worker extends Thread {
    private final int id;
    private final int count;
    private final RangeOp op;
    private Throwable failure;

    Worker(int id, int count, RangeOp op) {
      this.id = id;
      this.count = count;
      this.op = op;
      setDaemon(true);
      setName("MatOps-worker-" + id);
    }

    public void run() {
      int start = (int) ((long) id * count / n_threads);
      int end = (int) ((long) (id + 1) * count / n_threads);
      try {
        op.run(start, end);
      } catch (Throwable t) {
        this.failure = t;
      }
    }
  }

  private void parallel(int count, RangeOp op) {
    if (n_threads == 1) {
      op.run(0, count);
      return;
    }
    Worker[] workers = new Worker[n_threads];
    for (int i = 0; i < n_threads; i++) {
      workers[i] = new Worker(i, count, op);
      workers[i].start();
    }
    for (Worker worker : workers) {
      try {
        worker.join();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new RuntimeException("MatOps: espera interrumpida", e);
      }
    }
    for (Worker worker : workers) {
      if (worker.failure != null) {
        Throwable t = worker.failure;
        if (t instanceof RuntimeException) {
          throw (RuntimeException) t;
        }
        if (t instanceof Error) {
          throw (Error) t;
        }
        throw new RuntimeException(t);
      }
    }
  }

  public enum Activation {
    RELU {
      public double apply(double x) {
        return x > 0.0 ? x : 0.0;
      }

      public double derivative(double output) {
        return output > 0.0 ? 1.0 : 0.0;
      }
    },
    SIGMOID {
      public double apply(double x) {
        return 1.0 / (1.0 + Math.exp(-x));
      }

      public double derivative(double output) {
        return output * (1.0 - output);
      }
    },
    TANH {
      public double apply(double x) {
        return Math.tanh(x);
      }

      public double derivative(double output) {
        return 1.0 - output * output;
      }
    },
    LINEAR {
      public double apply(double x) {
        return x;
      }

      public double derivative(double output) {
        return 1.0;
      }
    };

    public abstract double apply(double x);

    public abstract double derivative(double output);
  }

  public Matriz matMul(Matriz a, Matriz b) throws IllegalArgumentException {
    if (a.n_cols != b.n_rows) {
      throw new IllegalArgumentException(
          "matMul: dimensiones incompatibles: " + a.n_rows + "x" + a.n_cols + " * " + b.n_rows + "x" + b.n_cols);
    }
    Matriz c = new Matriz(a.n_rows, b.n_cols);
    parallel(a.n_rows, (start, end) -> producto(a.data, a.n_cols, b.data, b.n_cols, c.data, start, end));
    return c;
  }

  /*
   * Los dos núcleos reciben los arreglos como parámetros: así el compilador JIT los vectoriza (accediendo a
   * través de los campos de Matriz dentro de la lambda rinde la mitad).
   */

  /** Filas [desde, hasta) de c = a·b, con a de ancho n y b de ancho m. */
  private static void producto(double[] a, int n, double[] b, int m, double[] c, int desde, int hasta) {
    for (int i = desde; i < hasta; i++) {
      int cRow = i * m;
      for (int k = 0; k < n; k++) {
        axpy(c, cRow, b, k * m, m, a[i * n + k]);
      }
    }
  }

  /** Filas [desde, hasta) de c = traspuesta(a)·b, con a de filas×ancho y b de filas×m. */
  private static void productoAT(double[] a, int filas, int ancho, double[] b, int m, double[] c, int desde,
                                 int hasta) {
    for (int i = desde; i < hasta; i++) {
      int cRow = i * m;
      for (int k = 0; k < filas; k++) {
        axpy(c, cRow, b, k * m, m, a[k * ancho + i]);
      }
    }
  }

  /** c[j] += a·b[j] */
  private static void axpy(double[] c, int ci, double[] b, int bi, int n, double a) {
    for (int j = 0; j < n; j++) {
      c[ci + j] += a * b[bi + j];
    }
  }

  public Matriz addBias(Matriz m, Matriz bias) throws IllegalArgumentException {
    if (bias.data.length != m.n_cols) {
      throw new IllegalArgumentException(
          "addBias espera " + m.n_cols + " valores de sesgo, recibió " + bias.data.length);
    }
    parallel(m.n_rows, (start, end) -> {
      for (int i = start; i < end; i++) {
        int row = i * m.n_cols;
        for (int j = 0; j < m.n_cols; j++) {
          m.data[row + j] += bias.data[j];
        }
      }
    });
    return m;
  }

  public Matriz applyActivation(Matriz m, Activation act) throws IllegalArgumentException {
    if (act == null) {
      throw new IllegalArgumentException("applyActivation requiere una activación no nula");
    }
    parallel(m.data.length, (start, end) -> {
      double[] d = m.data;
      if (act == Activation.RELU) {
        for (int idx = start; idx < end; idx++) {
          d[idx] = d[idx] > 0.0 ? d[idx] : 0.0;
        }
      } else if (act != Activation.LINEAR) {
        for (int idx = start; idx < end; idx++) {
          d[idx] = act.apply(d[idx]);
        }
      }
    });
    return m;
  }

  public Matriz im2col(Matriz image, int channels, int height, int width,
                       int kernelSize, int stride, int padding) throws IllegalArgumentException {
    int outH = (height + 2 * padding - kernelSize) / stride + 1;
    int outW = (width + 2 * padding - kernelSize) / stride + 1;
    if (image.n_rows != channels || image.n_cols != height * width) {
      throw new IllegalArgumentException(
          "im2col: dimensiones incompatibles: se esperaba " + channels + "x" + (height * width)
              + ", se recibió " + image.n_rows + "x" + image.n_cols);
    }
    Matriz cols = new Matriz(channels * kernelSize * kernelSize, outH * outW);
    if (padding == 0 && stride == 1 && n_threads == 1) {
      int fila = 0;
      for (int c = 0; c < channels; c++) {
        for (int ki = 0; ki < kernelSize; ki++) {
          for (int kj = 0; kj < kernelSize; kj++) {
            int destino = fila * cols.n_cols;
            for (int oh = 0; oh < outH; oh++) {
              System.arraycopy(image.data, (c * height + oh + ki) * width + kj, cols.data, destino + oh * outW, outW);
            }
            fila++;
          }
        }
      }
      return cols;
    }
    parallel(outH * outW, (start, end) -> {
      for (int patch = start; patch < end; patch++) {
        int oh = patch / outW;
        int ow = patch % outW;
        for (int c = 0; c < channels; c++) {
          int imageBase = c * height * width;
          for (int ki = 0; ki < kernelSize; ki++) {
            int ih = oh * stride + ki - padding;
            for (int kj = 0; kj < kernelSize; kj++) {
              int iw = ow * stride + kj - padding;
              int colRow = ((c * kernelSize) + ki) * kernelSize + kj;
              double value = 0.0;
              if (ih >= 0 && ih < height && iw >= 0 && iw < width) {
                value = image.data[imageBase + ih * width + iw];
              }
              cols.data[colRow * cols.n_cols + patch] = value;
            }
          }
        }
      }
    });
    return cols;
  }

  public Matriz col2im(Matriz cols, int channels, int height, int width,
                       int kernelSize, int stride, int padding) throws IllegalArgumentException {
    int outH = (height + 2 * padding - kernelSize) / stride + 1;
    int outW = (width + 2 * padding - kernelSize) / stride + 1;
    if (cols.n_rows != channels * kernelSize * kernelSize || cols.n_cols != outH * outW) {
      throw new IllegalArgumentException(
          "col2im: dimensiones incompatibles: se esperaba " + (channels * kernelSize * kernelSize) + "x" + (outH * outW)
              + ", se recibió " + cols.n_rows + "x" + cols.n_cols);
    }
    Matriz image = new Matriz(channels, height * width);
    if (padding == 0 && stride == 1 && n_threads == 1) {
      int fila = 0;
      for (int c = 0; c < channels; c++) {
        for (int ki = 0; ki < kernelSize; ki++) {
          for (int kj = 0; kj < kernelSize; kj++) {
            int origen = fila * cols.n_cols;
            for (int oh = 0; oh < outH; oh++) {
              axpy(image.data, (c * height + oh + ki) * width + kj, cols.data, origen + oh * outW, outW, 1.0);
            }
            fila++;
          }
        }
      }
      return image;
    }
    parallel(channels, (start, end) -> {
      for (int c = start; c < end; c++) {
        int imageBase = c * height * width;
        for (int oh = 0; oh < outH; oh++) {
          for (int ow = 0; ow < outW; ow++) {
            int patch = oh * outW + ow;
            for (int ki = 0; ki < kernelSize; ki++) {
              int ih = oh * stride + ki - padding;
              if (ih < 0 || ih >= height) {
                continue;
              }
              for (int kj = 0; kj < kernelSize; kj++) {
                int iw = ow * stride + kj - padding;
                if (iw < 0 || iw >= width) {
                  continue;
                }
                int colRow = ((c * kernelSize) + ki) * kernelSize + kj;
                image.data[imageBase + ih * width + iw] += cols.data[colRow * cols.n_cols + patch];
              }
            }
          }
        }
      }
    });
    return image;
  }

  public Matriz transpose(Matriz a) {
    Matriz c = new Matriz(a.n_cols, a.n_rows);
    parallel(a.n_rows, (start, end) -> {
      for (int i = start; i < end; i++) {
        int aRow = i * a.n_cols;
        for (int j = 0; j < a.n_cols; j++) {
          c.data[j * c.n_cols + i] = a.data[aRow + j];
        }
      }
    });
    return c;
  }

  public Matriz matMulAT(Matriz a, Matriz b) throws IllegalArgumentException {
    if (a.n_rows != b.n_rows) {
      throw new IllegalArgumentException(
          "matMulAT: dimensiones incompatibles: " + a.n_rows + "x" + a.n_cols + " * " + b.n_rows + "x" + b.n_cols);
    }
    Matriz c = new Matriz(a.n_cols, b.n_cols);
    parallel(a.n_cols, (start, end) -> productoAT(a.data, a.n_rows, a.n_cols, b.data, b.n_cols, c.data, start, end));
    return c;
  }

  public Matriz matMulBT(Matriz a, Matriz b) throws IllegalArgumentException {
    if (a.n_cols != b.n_cols) {
      throw new IllegalArgumentException(
          "matMulBT: dimensiones incompatibles: " + a.n_rows + "x" + a.n_cols + " * " + b.n_rows + "x" + b.n_cols);
    }
    if (b.n_rows >= 32) {
      // Filas largas en el resultado: a · traspuesta(b) vectoriza mejor que los productos punto.
      return matMul(a, transpose(b));
    }
    Matriz c = new Matriz(a.n_rows, b.n_rows);
    parallel(a.n_rows, (start, end) -> {
      for (int i = start; i < end; i++) {
        int aRow = i * a.n_cols;
        int cRow = i * c.n_cols;
        for (int j = 0; j < b.n_rows; j++) {
          int bRow = j * b.n_cols;
          double s0 = 0.0;
          double s1 = 0.0;
          double s2 = 0.0;
          double s3 = 0.0;
          int k = 0;
          for (; k + 3 < a.n_cols; k += 4) {
            s0 += a.data[aRow + k] * b.data[bRow + k];
            s1 += a.data[aRow + k + 1] * b.data[bRow + k + 1];
            s2 += a.data[aRow + k + 2] * b.data[bRow + k + 2];
            s3 += a.data[aRow + k + 3] * b.data[bRow + k + 3];
          }
          for (; k < a.n_cols; k++) {
            s0 += a.data[aRow + k] * b.data[bRow + k];
          }
          c.data[cRow + j] = s0 + s1 + s2 + s3;
        }
      }
    });
    return c;
  }

  public Matriz activationGrad(Matriz grad, Matriz output, Activation act) throws IllegalArgumentException {
    if (act == null) {
      throw new IllegalArgumentException("activationGrad requiere una activación no nula");
    }
    if (grad.n_rows != output.n_rows || grad.n_cols != output.n_cols) {
      throw new IllegalArgumentException(
          "activationGrad: dimensiones incompatibles: " + grad.n_rows + "x" + grad.n_cols
              + " y " + output.n_rows + "x" + output.n_cols);
    }
    Matriz c = new Matriz(grad.n_rows, grad.n_cols);
    parallel(grad.data.length, (start, end) -> {
      if (act == Activation.RELU) {
        for (int idx = start; idx < end; idx++) {
          c.data[idx] = output.data[idx] > 0.0 ? grad.data[idx] : 0.0;
        }
      } else if (act == Activation.LINEAR) {
        System.arraycopy(grad.data, start, c.data, start, end - start);
      } else {
        for (int idx = start; idx < end; idx++) {
          c.data[idx] = grad.data[idx] * act.derivative(output.data[idx]);
        }
      }
    });
    return c;
  }

  public Matriz sumRows(Matriz a) {
    Matriz c = new Matriz(1, a.n_cols);
    parallel(a.n_cols, (start, end) -> {
      for (int j = start; j < end; j++) {
        double sum = 0.0;
        for (int i = 0; i < a.n_rows; i++) {
          sum += a.data[i * a.n_cols + j];
        }
        c.data[j] = sum;
      }
    });
    return c;
  }

  public Matriz sumCols(Matriz a) {
    Matriz c = new Matriz(a.n_rows, 1);
    parallel(a.n_rows, (start, end) -> {
      for (int i = start; i < end; i++) {
        int row = i * a.n_cols;
        double sum = 0.0;
        for (int j = 0; j < a.n_cols; j++) {
          sum += a.data[row + j];
        }
        c.data[i] = sum;
      }
    });
    return c;
  }
}
