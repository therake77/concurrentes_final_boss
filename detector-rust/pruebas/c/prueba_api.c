/*
 * Prueba mínima de la interfaz C: enlaza con libdetector y comprueba resultados calculables a mano y códigos de
 * error. Compila como C y como C++. La corre `compilar.sh test`.
 */
#include <math.h>
#include <stdio.h>
#include <string.h>

#include "detector.h"

static int fallos = 0;

#define EXIGIR(cond)                                                     \
    do {                                                                 \
        if (!(cond)) {                                                   \
            printf("FALLA en %s:%d: %s\n", __FILE__, __LINE__, #cond);   \
            fallos++;                                                    \
        }                                                                \
    } while (0)

static size_t entero(uint8_t *s, size_t i, uint32_t v) {
    s[i] = (uint8_t)(v >> 24);
    s[i + 1] = (uint8_t)(v >> 16);
    s[i + 2] = (uint8_t)(v >> 8);
    s[i + 3] = (uint8_t)v;
    return i + 4;
}

static size_t real(uint8_t *s, size_t i, float v) {
    uint32_t bits;
    memcpy(&bits, &v, 4);
    return entero(s, i, bits);
}

/* Ventana 8x8, p = sigmoide(20 * brillo medio - 10); caraMinPx 8, factor 4, nmsIoU 0,3. */
static size_t modelo(uint8_t *s) {
    size_t i = 0;
    int k;
    memcpy(s, "CUBW", 4);
    i = 4;
    i = entero(s, i, 2); /* versión */
    i = entero(s, i, 1); /* detector */
    i = entero(s, i, 1); /* canales */
    i = entero(s, i, 8);
    i = entero(s, i, 8);
    i = entero(s, i, 0); /* normalización */
    i = entero(s, i, 0); /* salidaNormalizada */
    i = entero(s, i, 1); /* capaSalida */
    i = real(s, i, 8.0f);
    i = real(s, i, 4.0f);
    i = real(s, i, 0.3f);
    i = entero(s, i, 2); /* capas */
    i = entero(s, i, 2); /* FLATTEN */
    i = entero(s, i, 0); /* LINEAR */
    i = entero(s, i, 3); /* activación LINEAR */
    i = entero(s, i, 64);
    i = entero(s, i, 2);
    for (k = 0; k < 64; k++) {
        i = real(s, i, 0.0f);
        i = real(s, i, 20.0f / 64.0f);
    }
    i = real(s, i, 0.0f);
    i = real(s, i, -10.0f);
    return i;
}

int main(void) {
    static uint8_t pesos[1024];
    static uint8_t gris[32 * 32];
    static uint8_t recortes[4 * DET_BYTES_RECORTE];
    Caja cajas[4];
    size_t n_pesos = modelo(pesos);
    void *h;
    int y, n;

    EXIGIR(sizeof(Caja) == 12);
    EXIGIR(det_crear(NULL, 10) == NULL);
    EXIGIR(det_crear(pesos, n_pesos - 1) == NULL);
    EXIGIR(det_crear((const uint8_t *)"CUBW", 4) == NULL);

    h = det_crear(pesos, n_pesos);
    EXIGIR(h != NULL);
    if (h == NULL) {
        return 1;
    }
    for (y = 8; y < 16; y++) {
        memset(gris + y * 32 + 8, 255, 8);
    }
    n = det_detectar(h, gris, 32, 32, 0.9f, cajas, 4, recortes);
    EXIGIR(n == 1);
    EXIGIR(cajas[0].x == 8 && cajas[0].y == 8 && cajas[0].ancho == 8 && cajas[0].alto == 8);
    EXIGIR(fabs((double)cajas[0].puntuacion - 1.0 / (1.0 + exp(-10.0))) < 1e-6);
    EXIGIR(recortes[0] == 0);
    EXIGIR(recortes[32 * 64 + 32] == 255);
    EXIGIR(recortes[32 * 64 + 6] == 131);

    EXIGIR(det_detectar(h, gris, 32, 32, 0.9f, NULL, 0, NULL) == 0);
    EXIGIR(det_detectar(NULL, gris, 32, 32, 0.9f, cajas, 4, recortes) == DET_ERROR_HANDLE);
    EXIGIR(det_detectar(h, NULL, 32, 32, 0.9f, cajas, 4, recortes) == DET_ERROR_ARGUMENTOS);
    EXIGIR(det_detectar(h, gris, 32, 32, 0.9f, NULL, 4, recortes) == DET_ERROR_ARGUMENTOS);
    EXIGIR(det_detectar(h, gris, 0, 32, 0.9f, cajas, 4, recortes) == DET_ERROR_ARGUMENTOS);
    EXIGIR(det_detectar(h, gris, 1921, 1, 0.9f, cajas, 4, recortes) == DET_ERROR_ARGUMENTOS);
    EXIGIR(det_detectar(h, gris, 32, 32, (float)NAN, cajas, 4, recortes) == DET_ERROR_ARGUMENTOS);

    det_destruir(h);
    det_destruir(NULL);

    printf("prueba de la API C: %s\n", fallos == 0 ? "bien" : "CON FALLOS");
    return fallos == 0 ? 0 : 1;
}
