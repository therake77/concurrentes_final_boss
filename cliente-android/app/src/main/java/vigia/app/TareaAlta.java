package vigia.app;

import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import vigia.nucleo.ClienteAlta;
import vigia.nucleo.Direccion;
import vigia.nucleo.ErrorRemoto;

/**
 * El borrador del alta y su envío. Las fotos ya preparadas se guardan como archivos, así sobreviven si Android cierra
 * la app mientras está abierta la cámara.
 *
 * <p><b>Hilos:</b> uno, {@code alta}, que prepara las fotos, toma las ráfagas de una cámara del sistema y hace el
 * {@code ENROLL}. <b>Candado:</b> el monitor de la
 * instancia protege el estado que lee la interfaz; no se toma durante la red ni al procesar imágenes.
 */
final class TareaAlta {
    private final AplicacionVigia app;
    private final File carpeta;
    private final ExecutorService hilo = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "alta");
        t.setDaemon(true);
        return t;
    });
    private ClienteAlta cliente;
    private List<Direccion> direcciones;
    /** La última solicitud, para repetirla idéntica si el usuario reintenta sin cambiar nada. */
    private ClienteAlta.Solicitud ultima;
    private long contador;
    private int preparando;
    private boolean enviando;
    private String estado = "";
    private boolean esError;
    /** El estado es el aviso de que la persona quedó agregada (la pantalla lo marca con un ícono). */
    private boolean exito;
    private String errorDialogo;
    private int fotoSenalada;
    private long altas;
    private long cambios;

    TareaAlta(AplicacionVigia app) {
        this.app = app;
        carpeta = new File(app.getFilesDir(), "alta");
        if (!carpeta.isDirectory() && !carpeta.mkdirs()) throw new IllegalStateException("sin almacenamiento");
        for (File f : fotos()) contador = Math.max(contador, numero(f));
    }

    private static long numero(File f) {
        try {
            return Long.parseLong(f.getName().replace(".jpg", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Las fotos del borrador, en el orden en que se agregaron. */
    List<File> fotos() {
        File[] f = carpeta.listFiles((d, n) -> n.endsWith(".jpg"));
        if (f == null) return new ArrayList<>();
        Arrays.sort(f, (a, b) -> Long.compare(numero(a), numero(b)));
        return new ArrayList<>(Arrays.asList(f));
    }

    /** @param despues se ejecuta al terminar (por ejemplo, borrar la captura temporal) */
    void agregar(Context c, Uri origen, Runnable despues) {
        synchronized (this) {
            preparando++;
            fotoSenalada = 0;
            cambios++;
        }
        Context aplicacion = c.getApplicationContext();
        hilo.execute(() -> {
            try (InputStream in = aplicacion.getContentResolver().openInputStream(origen)) {
                if (fotos().size() >= ClienteAlta.MAX_FOTOS) {
                    informar("Ya hay " + ClienteAlta.MAX_FOTOS + " fotos.", true);
                } else {
                    guardar(Fotos.preparar(in));
                }
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                informar("No se pudo agregar la foto: " + e.getMessage(), true);
            } finally {
                synchronized (this) {
                    preparando--;
                    cambios++;
                }
                if (despues != null) despues.run();
            }
        });
    }

    /**
     * Ráfaga: toma hasta {@code n} fotos de una cámara del sistema ({@code GET /shot.jpg}), una cada
     * {@code intervaloMs}, hasta completar {@link ClienteAlta#MAX_FOTOS}. La persona se mueve entre una y otra: con
     * fotos variadas se la reconoce desde más ángulos. Una foto que falla se salta.
     */
    void rafaga(String url, int n, long intervaloMs) {
        synchronized (this) {
            preparando++;
            fotoSenalada = 0;
            cambios++;
        }
        hilo.execute(() -> {
            int tomadas = 0;
            int fallidas = 0;
            String ultimoError = null;
            try {
                for (int k = 1; k <= n && fotos().size() < ClienteAlta.MAX_FOTOS; k++) {
                    if (k > 1) Thread.sleep(intervaloMs);
                    informar("Foto " + k + " de " + n + ": mira a la cámara y cambia de ángulo…", false);
                    try {
                        byte[] jpeg = vigia.nucleo.FotoCamara.tomar(url, 3000);
                        guardar(Fotos.preparar(new java.io.ByteArrayInputStream(jpeg)));
                        tomadas++;
                    } catch (IOException | RuntimeException | OutOfMemoryError e) {
                        fallidas++;
                        ultimoError = e.getMessage();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                synchronized (this) {
                    preparando--;
                    cambios++;
                }
                if (tomadas == 0) informar("No se pudieron tomar fotos de la cámara: " + ultimoError, true);
                else informar(tomadas + " fotos tomadas" + (fallidas > 0 ? " (" + fallidas + " fallaron)" : "")
                        + ". Revisa que en todas salga solo esa persona.", false);
            }
        });
    }

    private void guardar(byte[] jpeg) throws IOException {
        long n;
        synchronized (this) {
            n = ++contador;
        }
        File temporal = new File(carpeta, n + ".parte");
        try (OutputStream out = new FileOutputStream(temporal)) {
            out.write(jpeg);
        }
        if (!temporal.renameTo(new File(carpeta, n + ".jpg"))) throw new IOException("no se pudo guardar");
        informar("", false);
    }

    synchronized void quitar(File f) {
        if (enviando) return;
        if (f.delete()) {
            fotoSenalada = 0;
            cambios++;
        }
    }

    /** Hilo de la interfaz. El nombre y la cantidad de fotos ya se validaron. */
    synchronized void darDeAlta(String nombre) {
        if (enviando || preparando > 0) return;
        if (cliente == null || direcciones != app.instancias()) {
            direcciones = app.instancias();
            cliente = new ClienteAlta(direcciones, app.claves, app.plazos);
            ultima = null;
        }
        ClienteAlta c = cliente;
        List<File> archivos = fotos();
        enviando = true;
        fotoSenalada = 0;
        errorDialogo = null;
        estado = "Preparando…";
        esError = false;
        exito = false;
        cambios++;
        hilo.execute(() -> {
            try {
                List<byte[]> jpegs = new ArrayList<>();
                for (File f : archivos) jpegs.add(leer(f));
                ClienteAlta.Solicitud s = solicitud(c, nombre, jpegs);
                ClienteAlta.Resultado r = c.enviar(s, paso -> informar(paso, false));
                for (File f : archivos) {
                    if (!f.delete()) f.deleteOnExit();
                }
                synchronized (this) {
                    ultima = null;
                    altas++;
                    estado = "Se agregó a " + nombre + " como persona " + r.personaId + " (índice " + r.indice + ").";
                    esError = false;
                    exito = true;
                    cambios++;
                }
            } catch (ErrorRemoto e) {
                int n = ClienteAlta.fotoSenalada(e);
                synchronized (this) {
                    fotoSenalada = n;
                    errorDialogo = e.getMessage();
                }
                informar(e.getMessage(), true);
            } catch (IOException | RuntimeException e) {
                String m = "No se pudo agregar a la persona: " + e.getMessage()
                        + "\nPuedes reintentar sin cambiar nada: no se duplicará.";
                synchronized (this) {
                    errorDialogo = m;
                }
                informar(m, true);
            } finally {
                synchronized (this) {
                    enviando = false;
                    cambios++;
                }
            }
        });
    }

    private synchronized ClienteAlta.Solicitud solicitud(ClienteAlta c, String nombre, List<byte[]> jpegs) {
        if (ultima == null || !ultima.esReintento(nombre, jpegs)) ultima = c.preparar(nombre, jpegs);
        return ultima;
    }

    private static byte[] leer(File f) throws IOException {
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int leidos = 0;
            while (leidos < b.length) {
                int n = in.read(b, leidos, b.length - leidos);
                if (n < 0) throw new IOException("archivo truncado");
                leidos += n;
            }
        }
        return b;
    }

    private synchronized void informar(String texto, boolean error) {
        estado = texto;
        esError = error;
        exito = false;
        cambios++;
    }

    synchronized long cambios() {
        return cambios;
    }

    synchronized boolean ocupada() {
        return enviando || preparando > 0;
    }

    synchronized boolean preparando() {
        return preparando > 0;
    }

    synchronized String estado() {
        return estado;
    }

    synchronized boolean esError() {
        return esError;
    }

    /** {@code true} si el estado es el aviso de que la última persona quedó agregada. */
    synchronized boolean exito() {
        return exito;
    }

    /** El mensaje de un error aún no mostrado en un diálogo, o {@code null}. */
    synchronized String tomarError() {
        String e = errorDialogo;
        errorDialogo = null;
        return e;
    }

    /** Número (desde 1) de la foto que el nodo rechazó, o 0. */
    synchronized int fotoSenalada() {
        return fotoSenalada;
    }

    /** Cuántas altas se completaron en esta ejecución. */
    synchronized long altas() {
        return altas;
    }
}
