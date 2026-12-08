package mainserver.camaras;

import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Cola corta entre el hilo lector y el hilo de proceso de una cámara (D-14): si está llena, {@link #ofrecer}
 * descarta el frame MÁS VIEJO, porque para video en vivo importa el último frame, no acumular atraso.
 *
 * <p><b>Candado:</b> {@code candado} protege {@code frames}, {@code descartados} y {@code maximo}. El lector ofrece y
 * el proceso toma; nadie más toca la cola.
 */
public final class ColaFrames {
  /** Un JPEG recibido de una cámara, con la hora local de recepción. */
  public record Frame(int camara, long horaMs, byte[] jpeg) {}

  private final int capacidad;
  private final ArrayDeque<Frame> frames;
  private final ReentrantLock candado = new ReentrantLock();
  private final Condition noVacia = candado.newCondition();
  private long descartados;
  private int maximo;

  public ColaFrames(int capacidad) {
    if (capacidad < 1) {
      throw new IllegalArgumentException("capacidad debe ser ≥ 1");
    }
    this.capacidad = capacidad;
    this.frames = new ArrayDeque<>(capacidad);
  }

  public void ofrecer(Frame f) {
    candado.lock();
    try {
      if (frames.size() == capacidad) {
        frames.pollFirst();
        descartados++;
      }
      frames.addLast(f);
      maximo = Math.max(maximo, frames.size());
      noVacia.signal();
    } finally {
      candado.unlock();
    }
  }

  /** Toma el frame más viejo; espera hasta {@code esperaMs}. Devuelve null si no llegó ninguno. */
  public Frame tomar(long esperaMs) throws InterruptedException {
    candado.lock();
    try {
      long nanos = TimeUnit.MILLISECONDS.toNanos(esperaMs);
      while (frames.isEmpty()) {
        if (nanos <= 0) {
          return null;
        }
        nanos = noVacia.awaitNanos(nanos);
      }
      return frames.pollFirst();
    } finally {
      candado.unlock();
    }
  }

  public int tamano() {
    candado.lock();
    try {
      return frames.size();
    } finally {
      candado.unlock();
    }
  }

  public long descartados() {
    candado.lock();
    try {
      return descartados;
    } finally {
      candado.unlock();
    }
  }

  /** Mayor tamaño que llegó a tener (para comprobar que la cola no crece). */
  public int maximo() {
    candado.lock();
    try {
      return maximo;
    } finally {
      candado.unlock();
    }
  }
}
