/* Interfaz C del detector de rostros (libdetector.so / detector.dll). Contrato: interfaces.md §6.1. */
#ifndef DETECTOR_H
#define DETECTOR_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Bytes de cada recorte: 64x64 en gris, por filas. */
#define DET_BYTES_RECORTE 4096

/* Retornos negativos de det_detectar. */
#define DET_ERROR_ARGUMENTOS (-1)
#define DET_ERROR_HANDLE (-2)
#define DET_ERROR_INTERNO (-3)

typedef struct {
    uint16_t x, y, ancho, alto; /* en píxeles del frame original */
    float puntuacion;
} Caja;

/* NULL si los pesos no son un modelo CUBW v2 de detector válido. */
void *det_crear(const uint8_t *pesos, size_t n_pesos);

void det_destruir(void *h);

/*
 * Devuelve el número de cajas (>= 0), por puntuación descendente, o un error negativo. `cajas` y `recortes`
 * (max_cajas x 4096 bytes) pueden ser NULL solo si max_cajas es 0. Dos hilos no usan el mismo handle a la vez.
 */
int det_detectar(void *h,
                 const uint8_t *gris, uint32_t ancho, uint32_t alto,
                 float umbral,
                 Caja *cajas, uint32_t max_cajas,
                 uint8_t *recortes);

#ifdef __cplusplus
}
#endif

#endif /* DETECTOR_H */
