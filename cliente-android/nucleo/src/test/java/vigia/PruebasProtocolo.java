package vigia;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import vigia.nucleo.ClienteAlta;
import vigia.nucleo.Claves;
import vigia.nucleo.Entradas;
import vigia.nucleo.ErrorRemoto;
import vigia.nucleo.Hashes;
import vigia.nucleo.MalFormada;
import vigia.nucleo.Mensajes;
import vigia.nucleo.Tipos;
import vigia.nucleo.Trama;

/** El cliente contra los ejemplos en hexadecimal de los contratos. */
final class PruebasProtocolo {
    private PruebasProtocolo() {}

    private static Trama trama(String hex) throws Exception {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(T.deHex(hex)));
        Trama t = Trama.leer(in);
        T.igual(0, in.available(), "bytes sobrantes tras la trama");
        return t;
    }

    private static byte[] sha(String s) {
        return Hashes.sha256(s.getBytes(StandardCharsets.US_ASCII));
    }

    /** La trama que arma el cliente debe ser byte a byte la del contrato. */
    private static void sale(String esperado, int tipo, byte[] carga) {
        T.igual(T.deHex(esperado), Trama.codificar(tipo, carga), "trama 0x" + Integer.toHexString(tipo));
    }

    static void correr() {
        T.caso("§1.2 ERROR 20", () -> {
            Trama t = trama(EjemplosContrato.ERROR_20);
            T.igual(Tipos.ERROR, t.tipo, "tipo");
            Mensajes.Fallo f = Mensajes.error(t.carga);
            T.igual(20, f.codigo, "código");
            T.igual(3L, f.reqId, "reqId");
            T.igual("la foto 2 no tiene rostro", f.mensaje, "mensaje");
            ErrorRemoto e = f.excepcion();
            T.igual(2, ClienteAlta.fotoSenalada(e), "foto señalada");
            T.cierto(e.getMessage().contains("rostro"), "explicación");
        });

        // Los detalles son, letra por letra, los que MainServer manda en el alta (Altas.java, Applier.errorText).
        T.caso("ERROR del alta: cada texto real de MainServer tiene su explicación", () -> {
            String[][] casos = {
                // código, detalle del servidor, lo que debe decir el mensaje, lo que no debe decir
                {"99", "no hay modelo de detector activo", "detector de rostros activo", "Error interno"},
                {"99", "detector no disponible: no se pudo cargar libdetector", "no pudo cargar el detector",
                        "Error interno"},
                {"99", "interno: java.lang.NullPointerException", "Error interno de la instancia", "detector"},
                {"99", "interno", "Error interno de la instancia", "detector"},
                {"34", "no hay modelo de embeddings activo", "modelo de reconocimiento", "cambió mientras"},
                {"34", "el modelo cambió durante el alta varias veces; reintentar", "cambió varias veces",
                        "todavía no tiene"},
                {"34", "versión de modelo obsoleta", "cambió mientras se procesaba", "todavía no tiene"},
                {"31", "el alta lleva de 3 a 10 fotos", "entre 3 y 10 fotos", "Un campo no es válido"},
                {"31", "campo inválido", "Un campo no es válido", "entre 3 y 10"},
                {"5", "no se pudo guardar el recorte de la foto 2", "guardar el recorte", "quórum"},
                {"5", "sin quórum", "quórum", "recorte"},
                {"22", "la foto 3 no está en el almacén", "no se encontró", "Error"},
                {"20", "la foto 2 no tiene rostro", "ningún rostro", "Error"},
                {"21", "la foto 1 tiene 2 rostros", "más de un rostro", "Error"},
                {"23", "subsistema de IA no disponible", "no está disponible", "Error"},
                {"23", "subsistema de IA no disponible: embed: sin respuesta", "no está disponible", "Error"},
            };
            for (String[] c : casos) {
                ErrorRemoto e = new ErrorRemoto(Integer.parseInt(c[0]), c[1]);
                T.igual(Integer.parseInt(c[0]), e.codigo, "código");
                T.igual(c[1], e.detalle, "el detalle del servidor se conserva");
                T.cierto(e.getMessage().contains(c[2]), "[" + c[0] + " " + c[1] + "] debía decir «" + c[2] + "»: "
                        + e.getMessage());
                T.cierto(!e.getMessage().contains(c[3]), "[" + c[0] + " " + c[1] + "] no debía decir «" + c[3] + "»: "
                        + e.getMessage());
            }
        });

        T.caso("§2.7 CLIENT_HELLO y CLIENT_WELCOME", () -> {
            sale(EjemplosContrato.CLIENT_HELLO, Tipos.CLIENT_HELLO,
                    Mensajes.clientHello(1, "and-1a2b3c4d", Tipos.PAPEL_VIGILANTE));
            Trama t = trama(EjemplosContrato.CLIENT_WELCOME);
            T.igual(Tipos.CLIENT_WELCOME, t.tipo, "tipo");
            Mensajes.Bienvenida b = Mensajes.clientWelcome(t.carga);
            T.igual(1L, b.reqId, "reqId");
            T.igual(2, b.idNodo, "nodo");
            T.igual(1, b.idLider, "líder");
            T.igual(42L, b.indice, "índice");
            T.igual(2, b.instancias.size(), "instancias");
            T.igual("192.168.50.11:7001", b.instancias.get(0).toString(), "dirección 1");
            T.igual(7201, b.instancias.get(0).puertoArchivos, "archivos 1");
            T.igual(2, b.instancias.get(1).id, "id 2");
            T.igual(7202, b.instancias.get(1).puertoArchivos, "archivos 2");
        });

        T.caso("§2.7 SUBSCRIBE y SUBSCRIBE_OK", () -> {
            sale(EjemplosContrato.SUBSCRIBE, Tipos.SUBSCRIBE, Mensajes.subscribe(2, 40));
            Trama t = trama(EjemplosContrato.SUBSCRIBE_OK);
            T.igual(Tipos.SUBSCRIBE_OK, t.tipo, "tipo");
            Mensajes.Indice ok = Mensajes.indice(t.carga);
            T.igual(2L, ok.reqId, "reqId");
            T.igual(42L, ok.indice, "índice");
        });

        T.caso("§2.7 ENROLL y ENROLL_OK", () -> {
            Claves claves = new Claves("and-1a2b3c4d", 1733600000000L);
            sale(EjemplosContrato.ENROLL, Tipos.ENROLL,
                    Mensajes.enroll(3, claves.origen, 7, "Ana", Arrays.asList(sha("foto1"), sha("foto2"), sha("foto3"))));
            Trama t = trama(EjemplosContrato.ENROLL_OK);
            T.igual(Tipos.ENROLL_OK, t.tipo, "tipo");
            Mensajes.AltaOk a = Mensajes.enrollOk(t.carga);
            T.igual(3L, a.reqId, "reqId");
            T.igual(43L, a.indice, "índice");
            T.igual(1L, a.personaId, "persona");
        });

        T.caso("§2.7 MODEL_ACTIVATE y MODEL_ACTIVATE_OK", () -> {
            sale(EjemplosContrato.MODEL_ACTIVATE, Tipos.MODEL_ACTIVATE, Mensajes.modelActivate(4, 2, sha("emb2")));
            Trama t = trama(EjemplosContrato.MODEL_ACTIVATE_OK);
            T.igual(Tipos.MODEL_ACTIVATE_OK, t.tipo, "tipo");
            Mensajes.AltaOk a = Mensajes.enrollOk(t.carga); // misma forma: reqId, índice, u32
            T.igual(44L, a.indice, "índice");
            T.igual(2L, a.personaId, "versión");
        });

        T.caso("§2.7 CATALOG_REQ y CATALOG", () -> {
            sale(EjemplosContrato.CATALOG_REQ, Tipos.CATALOG_REQ, Mensajes.catalogReq(5));
            Trama t = trama(EjemplosContrato.CATALOG);
            T.igual(Tipos.CATALOG, t.tipo, "tipo");
            Mensajes.Catalogo c = Mensajes.catalog(t.carga);
            T.igual(5L, c.reqId, "reqId");
            T.igual(44L, c.indice, "índice");
            T.igual(2L, c.versionEmbeddings, "versión de embeddings");
            T.igual(1L, c.versionDetector, "versión del detector");
            T.igual("{1=Ana}", c.personas.toString(), "personas");
            T.igual(1, c.camaras.size(), "cámaras");
            T.igual("Puerta", c.camaras.get(0).nombre, "nombre de la cámara");
            T.igual("http://192.168.50.21:8080/video", c.camaras.get(0).url, "url");
        });

        T.caso("kit: el sobre y los cuerpos que lee el cliente", () -> {
            Mensajes.Camara k = Entradas.altaCamara(cuerpo(0, Entradas.CAMERA_ADD));
            T.igual(1, k.id, "cámara");
            T.igual("Puerta", k.nombre, "nombre");
            T.igual("Ana", Entradas.nombrePersona(cuerpo(4, Entradas.PERSON_ADD)), "persona");
            byte[] det = cuerpo(5, Entradas.DETECTION);
            Entradas.Deteccion d = Entradas.deteccion(det);
            T.igual(1, d.instancia, "instancia");
            T.igual(1, d.camara, "cámara");
            T.igual(0x193a29e3ea0L, d.horaMs, "hora");
            T.igual(1L, d.versionModelo, "versión");
            T.igual(sha("frame1"), d.frame, "frame");
            T.igual(1, d.cajas.length, "cajas");
            Entradas.Caja c = d.cajas[0];
            T.igual("100,80,64,64,1", c.x + "," + c.y + "," + c.ancho + "," + c.alto + "," + c.persona, "caja");
            T.cierto(Math.abs(c.similitud - 0.83f) < 1e-6, "similitud " + c.similitud);
            T.igual(det, d.cuerpo(), "volver a codificar la DETECTION");
            T.igual(1, Entradas.bajaCamara(cuerpo(21, Entradas.CAMERA_REMOVE)), "cámara quitada");
            T.cierto(Entradas.deteccion(cuerpo(23, Entradas.DETECTION)).sintetica(), "sintética");
            T.igual(2, Entradas.tipoModelo(cuerpo(15, Entradas.MODEL_ACTIVE)), "tipo de modelo");
        });

        T.caso("kit: MANUAL_ENTRY que arma el cliente = entrada 8", () -> {
            byte[] mia = Entradas.manual("and-1a2b3c4d-1733600000000", 1, "Ingreso manual de prueba");
            T.igual(T.deHex(EjemplosContrato.KIT[7]), mia, "entrada 8");
        });

        T.caso("cargas mal formadas se rechazan", () -> {
            byte[] sobrante = Entradas.sobre(T.deHex(EjemplosContrato.KIT[25])).cuerpo;
            lanza(() -> Entradas.textoManual(sobrante));
            lanza(() -> Mensajes.indice(new byte[15]));
            lanza(() -> Mensajes.indice(new byte[17]));
            lanza(() -> Entradas.sobre(T.deHex(EjemplosContrato.KIT[18])));
            byte[] det = cuerpo(5, Entradas.DETECTION);
            lanza(() -> Entradas.deteccion(Arrays.copyOf(det, det.length - 1)));
            lanza(() -> Trama.leer(new DataInputStream(new ByteArrayInputStream(T.deHex("0000000001")))));
            lanza(() -> Trama.leer(new DataInputStream(new ByteArrayInputStream(T.deHex("0010000201")))));
        });

        T.caso("recorte de texto a bytes UTF-8", () -> {
            T.igual("añ", Entradas.recortarUtf8("añó", 3), "no parte un carácter");
            T.igual(500, Entradas.bytesUtf8(Entradas.recortarUtf8(String.join("", java.util.Collections.nCopies(600, "x")), 500)),
                    "límite");
            T.igual("", Entradas.recortarUtf8("😀", 3), "par sustituto");
        });
    }

    private static byte[] cuerpo(int posicion, int tipo) throws MalFormada {
        Entradas.Sobre s = Entradas.sobre(T.deHex(EjemplosContrato.KIT[posicion]));
        T.igual(tipo, s.tipo, "tipo de la entrada " + (posicion + 1));
        return s.cuerpo;
    }

    private static void lanza(T.Caso c) {
        try {
            c.correr();
        } catch (java.io.IOException e) {
            return;
        } catch (Exception e) {
            throw new AssertionError("se esperaba IOException y fue " + e);
        }
        throw new AssertionError("no lanzó");
    }
}
