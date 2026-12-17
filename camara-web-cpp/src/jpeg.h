// Utilidades de JPEG: arreglos de MJPEG sin decodificar y un codificador JPEG baseline para cámaras sin MJPEG.
#pragma once

#include <vector>

// Muchas cámaras web mandan MJPEG sin las tablas de Huffman (segmento DHT) porque usan las estándar de la norma
// (ITU T.81, anexo K.3). Un JPEG suelto sin DHT no lo abre cualquier decodificador, así que se agregan antes del
// primer SOS si faltan. Devuelve false si no parece un JPEG (no empieza con SOI o los segmentos están rotos).
bool completarTablasHuffman(std::vector<unsigned char>& jpeg);

// Recorta lo que sobre después del marcador EOI (FF D9): algunas cámaras rellenan el búfer con ceros.
void recortarTrasEoi(std::vector<unsigned char>& jpeg);

// Codifica un frame YUYV (YUV 4:2:2 empaquetado: Y0 U Y1 V por cada 2 píxeles, el formato crudo de casi todas las
// cámaras web en V4L2) como JPEG baseline en color, 4:2:2, con las tablas de cuantización del anexo K.1 escaladas
// por calidad (1 a 100, como libjpeg) y las de Huffman estándar del anexo K.3. ancho debe ser par y stride (bytes por
// fila) al menos 2·ancho. Devuelve vacío si los argumentos no son válidos. Escrito a mano (AGENTS.md: sin bibliotecas).
std::vector<unsigned char> codificarYuyv(const unsigned char* yuyv, int ancho, int alto, int stride, int calidad);
