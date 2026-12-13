package cc4p1.nn;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Random;

public class Matriz {
  public double data[];
  public int n_rows;
  public int n_cols;
  public int local_seed;
  private Random ran;

  public Matriz(int n_rows, int n_cols) {
    this.n_cols = n_cols;
    this.n_rows = n_rows;
    this.data = new double[n_rows * n_cols];
  }

  public Matriz() {
    this(50, 50);
  }

  public Matriz(double[] data, int n_rows, int n_cols) {
    if (data.length != n_rows * n_cols) {
      throw new IllegalArgumentException(
          "Matriz: se esperaban " + (n_rows * n_cols) + " elementos, se recibieron " + data.length);
    }
    this.data = data;
    this.n_rows = n_rows;
    this.n_cols = n_cols;
  }

  public Matriz reshape(int n_rows, int n_cols) {
    if (this.data.length != n_rows * n_cols) {
      throw new IllegalArgumentException(
          "reshape: " + this.n_rows + "x" + this.n_cols + " no puede convertirse en " + n_rows + "x" + n_cols);
    }
    return new Matriz(this.data, n_rows, n_cols);
  }

  public void fill(int local_seed) {
    this.local_seed = local_seed;
    this.ran = new Random(local_seed);
    double limit = Math.sqrt(6.0 / (this.n_rows + this.n_cols));
    for (int i = 0; i < this.n_rows; i++) {
      for (int j = 0; j < this.n_cols; j++) {
        this.data[(this.n_cols * i) + j] = (this.ran.nextDouble() * 2.0 - 1.0) * limit;
      }
    }
  }

  public void writeTo(DataOutputStream out) throws IOException {
    for (int i = 0; i < this.n_rows; i++) {
      for (int j = 0; j < this.n_cols; j++) {
        out.writeDouble(this.data[i * n_cols + j]);
      }
    }
  }

  public void readFrom(DataInputStream in) throws IOException {
    for (int i = 0; i < this.n_rows; i++) {
      for (int j = 0; j < this.n_cols; j++) {
        this.data[i * n_cols + j] = in.readDouble();
      }
    }
  }
}
