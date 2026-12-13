package cc4p1.nn;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class Model {
  private static final String MAGIC = "NXNN";
  private static final int VERSION = 1;

  private final List<Layer> layers;
  private final int global_seed;

  public Model(int global_seed) {
    this.global_seed = global_seed;
    this.layers = new ArrayList<>();
  }

  private Model(int global_seed, List<Layer> layers) {
    this.global_seed = global_seed;
    this.layers = layers;
  }

  /** Construye un modelo a partir de capas ya creadas (sin inicializar pesos). */
  public static Model of(List<Layer> layers) {
    return new Model(0, layers);
  }

  /** Replica del modelo con parametros compartidos y caches independientes. */
  public Model replica(MatOps ops) {
    List<Layer> copy = new ArrayList<>();
    for (Layer layer : this.layers) {
      copy.add(layer.replica(ops));
    }
    return new Model(this.global_seed, copy);
  }

  public Model(String filename, MatOps ops) throws IOException {
    List<Layer> loaded = new ArrayList<>();
    int seed;
    try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(filename)))) {
      String magic = in.readUTF();
      if (!MAGIC.equals(magic)) {
        throw new IllegalArgumentException("Model: el archivo no es .nx (magia " + magic + ")");
      }
      int version = in.readInt();
      if (version != VERSION) {
        throw new IllegalArgumentException("Model: versión incompatible " + version);
      }
      seed = in.readInt();
      int count = in.readInt();
      for (int i = 0; i < count; i++) {
        in.mark(4);
        int type = in.readInt();
        in.reset();
        switch (type) {
          case Layer.TYPE_LINEAR:
            loaded.add(LinearLayer.readFrom(in, ops));
            break;
          case Layer.TYPE_CONV:
            loaded.add(ConvLayer.readFrom(in, ops));
            break;
          case Layer.TYPE_FLATTEN:
            loaded.add(FlattenLayer.readFrom(in, ops));
            break;
          case Layer.TYPE_MAXPOOL:
            loaded.add(MaxPoolLayer.readFrom(in, ops));
            break;
          default:
            throw new IllegalArgumentException("Model: tipo de capa desconocido " + type);
        }
      }
    }
    this.global_seed = seed;
    this.layers = loaded;
  }

  public void add(Layer layer) {
    layer.init(subSeed(this.layers.size()));
    this.layers.add(layer);
  }

  public int subSeed(int layerIndex) {
    int h = this.global_seed + layerIndex * 0x9E3779B9;
    h = (h ^ (h >>> 16)) * 0x85EBCA6B;
    h = (h ^ (h >>> 13)) * 0xC2B2AE35;
    return h ^ (h >>> 16);
  }

  public Matriz forward(Matriz input) {
    Matriz out = input;
    for (Layer layer : this.layers) {
      out = layer.forward(out);
    }
    return out;
  }

  public Matriz backward(Matriz gradOutput) {
    Matriz grad = gradOutput;
    for (int i = this.layers.size() - 1; i >= 0; i--) {
      grad = this.layers.get(i).backward(grad);
    }
    return grad;
  }

  /** Reinicia los acumuladores de gradiente de todas las capas. */
  public void zeroGrad() {
    for (Layer layer : this.layers) {
      layer.zeroGrad();
    }
  }

  /** Suma a los acumuladores el gradiente de la ultima muestra procesada. */
  public void accumulateGrad() {
    for (Layer layer : this.layers) {
      layer.accumulateGrad();
    }
  }

  public void save(String filename) throws IOException {
    try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(filename)))) {
      out.writeUTF(MAGIC);
      out.writeInt(VERSION);
      out.writeInt(this.global_seed);
      out.writeInt(this.layers.size());
      for (Layer layer : this.layers) {
        layer.writeTo(out);
      }
    }
  }

  public List<Layer> getLayers() {
    return this.layers;
  }

  public int getGlobalSeed() {
    return this.global_seed;
  }
}
