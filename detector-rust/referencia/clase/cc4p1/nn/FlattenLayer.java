package cc4p1.nn;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

public class FlattenLayer implements Layer {
  private int lastRows;
  private int lastCols;

  public static FlattenLayer readFrom(DataInputStream in, MatOps ops) throws IOException {
    int type = in.readInt();
    if (type != TYPE_FLATTEN) {
      throw new IllegalArgumentException("FlattenLayer: tipo de capa inesperado " + type);
    }
    return new FlattenLayer();
  }

  public void init(int seed) {
  }

  public Layer replica(MatOps ops) {
    return new FlattenLayer();
  }

  public Matriz forward(Matriz input) throws IllegalArgumentException {
    this.lastRows = input.n_rows;
    this.lastCols = input.n_cols;
    return input.reshape(1, input.data.length);
  }

  public Matriz backward(Matriz gradOutput) throws IllegalArgumentException {
    if (lastRows == 0 || lastCols == 0) {
      throw new IllegalArgumentException("FlattenLayer: backward requiere un forward previo");
    }
    return gradOutput.reshape(lastRows, lastCols);
  }

  public void writeTo(DataOutputStream out) throws IOException {
    out.writeInt(TYPE_FLATTEN);
  }
}
