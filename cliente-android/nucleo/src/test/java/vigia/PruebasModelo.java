package vigia;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import vigia.nucleo.Entradas;
import vigia.nucleo.Escritor;
import vigia.nucleo.Fila;
import vigia.nucleo.Mensajes;
import vigia.nucleo.ModeloVigilante;

/** La tabla del vigilante a partir de las entradas del log. */
final class PruebasModelo {
    private PruebasModelo() {}

    private static final byte[] LAPIDA = T.deHex("0000000000000000000000");

    private static byte[] sobre(int tipo, byte[] cuerpo) {
        return new Entradas.Sobre(tipo, "ms1-1", 1, cuerpo).codificar();
    }

    private static byte[] deteccion(int camara, int... personas) {
        Entradas.Caja[] cajas = new Entradas.Caja[personas.length];
        for (int i = 0; i < personas.length; i++) cajas[i] = new Entradas.Caja(i, 1, 10, 10, personas[i], 0.5f);
        return sobre(Entradas.DETECTION,
                new Entradas.Deteccion(1, camara, 1000, 1, new byte[32], cajas).cuerpo());
    }

    private static Mensajes.Catalogo catalogo(long indice, String... personas) {
        Mensajes.Catalogo c = new Mensajes.Catalogo();
        c.indice = indice;
        for (String p : personas) c.personas.put(c.personas.size() + 1, p);
        return c;
    }

    static void correr() {
        T.caso("kit completo en la vista para clientes: filas, nombres, cámaras y versiones", () -> {
            ModeloVigilante m = new ModeloVigilante();
            m.iniciar(catalogo(0), 0, "kit");
            for (int i = 0; i < EjemplosContrato.KIT.length; i++) {
                m.aplicar(i + 1, EjemplosContrato.KIT_OK[i] ? T.deHex(EjemplosContrato.KIT[i]) : LAPIDA);
            }
            List<Fila> f = m.filas();
            T.igual(2, f.size(), "filas (las detecciones de los índices 6 y 17)");
            T.igual(17L, f.get(0).indice, "la más reciente primero");
            T.igual("desconocido", f.get(0).nombre(), "persona 0");
            T.igual("Puerta", f.get(0).camara, "cámara, aunque luego se quitó");
            T.igual("Ana", f.get(1).nombre(), "persona 1");
            T.igual(1L, m.sinteticas(), "la sintética del índice 24 no da fila");
            T.igual("{1=Ana}", m.personas().toString(), "personas");
            T.igual("{}", m.camaras().toString(), "la cámara 1 se quitó");
            T.igual(1L, m.versionDetector(), "detector");
            T.igual(2L, m.versionEmbeddings(), "embeddings");
            T.igual(26L, m.ultimoIndice(), "último índice");
        });

        T.caso("repetidos se ignoran y un salto se detecta", () -> {
            ModeloVigilante m = new ModeloVigilante();
            m.iniciar(catalogo(0), 0, "x");
            m.aplicar(1, deteccion(1, 0));
            m.aplicar(1, deteccion(1, 0));
            m.aplicar(2, LAPIDA);
            T.igual(1, m.filas().size(), "una fila");
            try {
                m.aplicar(4, deteccion(1, 0));
                throw new AssertionError("no detectó el salto");
            } catch (ModeloVigilante.Brecha e) {
                T.igual(2L, m.ultimoIndice(), "no avanza");
                T.igual(1, m.filas().size(), "no agrega");
            }
        });

        T.caso("lo anterior al catálogo da filas pero no repite altas", () -> {
            ModeloVigilante m = new ModeloVigilante();
            m.iniciar(catalogo(10, "Ana"), 7, "x");
            m.aplicar(8, sobre(Entradas.PERSON_ADD, new Escritor().str("Ana").aBytes()));
            m.aplicar(9, sobre(Entradas.CAMERA_ADD, new Escritor().u16(3).str("http://x").str("Patio").aBytes()));
            m.aplicar(10, deteccion(3, 1));
            T.igual("{1=Ana}", m.personas().toString(), "no se duplica");
            T.igual("Patio", m.filas().get(0).camara, "nombre aprendido del historial");
            m.aplicar(11, sobre(Entradas.PERSON_ADD, new Escritor().str("Beto").aBytes()));
            m.aplicar(12, sobre(Entradas.CAMERA_ADD, new Escritor().u16(4).str("http://y").str("Sala").aBytes()));
            m.aplicar(13, deteccion(4, 2));
            T.igual("{1=Ana, 2=Beto}", m.personas().toString(), "alta en vivo");
            T.igual("Beto", m.filas().get(0).nombre(), "nombre nuevo");
            T.igual("Sala", m.filas().get(0).camara, "cámara nueva");
            T.igual("{4=http://y}", m.urlsCamaras().toString(), "URL de la cámara en vivo (la 3 era anterior)");
            m.aplicar(14, sobre(Entradas.CAMERA_REMOVE, new Escritor().u16(4).aBytes()));
            T.igual("{}", m.camaras().toString(), "cámara quitada en vivo");
            T.igual("{}", m.urlsCamaras().toString(), "y su URL");
        });

        T.caso("la tabla no crece sin límite y 32 cajas dan 32 filas distintas", () -> {
            ModeloVigilante m = new ModeloVigilante(100);
            m.iniciar(catalogo(0), 0, "x");
            int[] treintaYDos = new int[32];
            for (long i = 1; i <= 1000; i++) m.aplicar(i, deteccion(1, treintaYDos));
            List<Fila> f = m.filas();
            T.igual(100, f.size(), "acotada");
            T.igual(1000L, f.get(0).indice, "se queda con lo reciente");
            Set<Long> claves = new HashSet<>();
            for (Fila x : f) claves.add(x.clave());
            T.igual(100, claves.size(), "claves únicas");
            T.igual("cámara 1", f.get(0).camara, "cámara sin nombre conocido");
        });

        T.caso("una entrada ilegible no detiene la tabla", () -> {
            ModeloVigilante m = new ModeloVigilante();
            m.iniciar(catalogo(0), 0, "x");
            m.aplicar(1, new byte[] {1, 2});
            m.aplicar(2, sobre(Entradas.DETECTION, new byte[] {9}));
            m.aplicar(3, deteccion(1, 0));
            T.igual(1, m.filas().size(), "una fila");
            T.igual(3L, m.ultimoIndice(), "avanza");
        });
    }
}
