package vigia.app;

/** Lo que la actividad pide a cada pantalla; todo en el hilo de la interfaz. */
interface Pantalla {
    /** Cuatro veces por segundo mientras la pantalla se ve: redibujar lo que haya cambiado. */
    void refrescar();
}
