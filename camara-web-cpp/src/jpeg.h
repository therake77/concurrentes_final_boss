// Utilidades de JPEG sin decodificar.
#pragma once

#include <vector>

// Muchas cámaras web mandan MJPEG sin las tablas de Huffman (segmento DHT) porque usan las estándar de la norma
// (ITU T.81, anexo K.3). Un JPEG suelto sin DHT no lo abre cualquier decodificador, así que se agregan antes del
// primer SOS si faltan. Devuelve false si no parece un JPEG (no empieza con SOI o los segmentos están rotos).
bool completarTablasHuffman(std::vector<unsigned char>& jpeg);

// Recorta lo que sobre después del marcador EOI (FF D9): algunas cámaras rellenan el búfer con ceros.
void recortarTrasEoi(std::vector<unsigned char>& jpeg);
