// Cálculo del recorte de la miniatura, de la caja sobre el frame ampliado y de la fecha y hora (D-30).

import test from 'node:test';
import assert from 'node:assert/strict';
import { rectMiniatura, escalaAjustada, cajaEnLienzo, recortarCaja, fechaHora } from '../js/geometria.js';

test('miniatura: cuadrado centrado en la caja con 25 % de margen por lado', () => {
  // caja 64×64 en (100,80) de un frame 640×480: lado = round(64 × 1,5) = 96, centro (132,112) -> (84,64)
  assert.deepEqual(rectMiniatura({ x: 100, y: 80, ancho: 64, alto: 64 }, 640, 480), { sx: 84, sy: 64, lado: 96 });
});

test('miniatura: el lado sale del mayor de ancho y alto', () => {
  const r = rectMiniatura({ x: 200, y: 100, ancho: 40, alto: 80 }, 640, 480);
  assert.equal(r.lado, 120);
  assert.deepEqual({ sx: r.sx, sy: r.sy }, { sx: 160, sy: 80 }); // centro (220,140)
});

test('miniatura: contra los bordes se desplaza para no salirse del frame', () => {
  assert.deepEqual(rectMiniatura({ x: 0, y: 0, ancho: 40, alto: 40 }, 640, 480), { sx: 0, sy: 0, lado: 60 });
  assert.deepEqual(rectMiniatura({ x: 600, y: 440, ancho: 40, alto: 40 }, 640, 480), { sx: 580, sy: 420, lado: 60 });
});

test('miniatura: si el cuadrado no cabe se reduce al lado menor del frame', () => {
  const r = rectMiniatura({ x: 100, y: 50, ancho: 400, alto: 400 }, 640, 480);
  assert.equal(r.lado, 480);
  assert.deepEqual({ sx: r.sx, sy: r.sy }, { sx: 60, sy: 0 });
});

test('miniatura: caja de 1 píxel y caja que se sale del frame siguen dando un recorte válido', () => {
  const a = rectMiniatura({ x: 5, y: 5, ancho: 1, alto: 1 }, 640, 480);
  assert.equal(a.lado, 2);
  const b = rectMiniatura({ x: 630, y: 470, ancho: 50, alto: 50 }, 640, 480);
  assert.ok(b.sx >= 0 && b.sy >= 0 && b.sx + b.lado <= 640 && b.sy + b.lado <= 480);
});

test('miniatura: propiedad, 2000 cajas al azar quedan siempre dentro del frame y son cuadradas de lado entero', () => {
  let semilla = 12345;
  const azar = (n) => {
    semilla = (semilla * 1103515245 + 12345) & 0x7fffffff;
    return semilla % n;
  };
  for (let i = 0; i < 2000; i++) {
    const w = 1 + azar(700);
    const h = 1 + azar(500);
    const anchoImg = 16 + azar(700);
    const altoImg = 16 + azar(500);
    const caja = { x: azar(anchoImg), y: azar(altoImg), ancho: w, alto: h };
    const r = rectMiniatura(caja, anchoImg, altoImg);
    assert.ok(Number.isInteger(r.sx) && Number.isInteger(r.sy) && Number.isInteger(r.lado));
    assert.ok(r.lado >= 1 && r.lado <= Math.min(anchoImg, altoImg));
    assert.ok(r.sx >= 0 && r.sy >= 0 && r.sx + r.lado <= anchoImg && r.sy + r.lado <= altoImg, JSON.stringify({ caja, anchoImg, altoImg, r }));
  }
});

test('recortarCaja: lleva al frame una caja que se sale unos píxeles', () => {
  assert.deepEqual(recortarCaja({ x: -5, y: 10, ancho: 30, alto: 20 }, 640, 480), { x: 0, y: 10, ancho: 25, alto: 20 });
  assert.deepEqual(recortarCaja({ x: 630, y: 470, ancho: 30, alto: 30 }, 640, 480), { x: 630, y: 470, ancho: 10, alto: 10 });
  assert.deepEqual(recortarCaja({ x: 700, y: 10, ancho: 30, alto: 20 }, 640, 480), { x: 640, y: 10, ancho: 0, alto: 20 });
});

test('frame ampliado: escala para caber, con tope de zoom, y caja llevada al lienzo', () => {
  assert.equal(escalaAjustada(640, 480, 1280, 960, 2), 2);
  assert.equal(escalaAjustada(640, 480, 1280, 960, 1.5), 1.5);
  assert.equal(escalaAjustada(640, 480, 320, 480, 2), 0.5);
  assert.equal(escalaAjustada(0, 0, 100, 100), 1);
  assert.deepEqual(cajaEnLienzo({ x: 100, y: 80, ancho: 64, alto: 64 }, 1.5), { x: 150, y: 120, ancho: 96, alto: 96 });
});

test('fecha y hora de la captura en UTC y con milisegundos', () => {
  assert.deepEqual(fechaHora(0, true), { fecha: '1970-01-01', hora: '00:00:00.000' });
  assert.deepEqual(fechaHora(1733600000123, true), { fecha: '2024-12-07', hora: '19:33:20.123' });
  assert.deepEqual(fechaHora(Number.NaN), { fecha: '—', hora: '—' });
  // en hora local solo se comprueba el formato
  const l = fechaHora(1733600000123);
  assert.match(l.fecha, /^\d{4}-\d{2}-\d{2}$/);
  assert.match(l.hora, /^\d{2}:\d{2}:\d{2}\.\d{3}$/);
});
