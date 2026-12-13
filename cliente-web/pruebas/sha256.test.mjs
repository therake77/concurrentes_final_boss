import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { sha256 } from '../js/sha256.js';
import { aHex } from '../js/trama.js';

const utf8 = (s) => new TextEncoder().encode(s);

test('SHA-256: vectores de FIPS 180-4', () => {
  assert.equal(aHex(sha256(new Uint8Array(0))), 'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855');
  assert.equal(aHex(sha256(utf8('abc'))), 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');
  assert.equal(
    aHex(sha256(utf8('abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq'))),
    '248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1'
  );
  assert.equal(aHex(sha256(new Uint8Array(1_000_000).fill(0x61))), 'cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0');
});

test('SHA-256: coincide con node:crypto en todos los largos de relleno y en un trozo de 256 KiB', () => {
  for (let n = 0; n <= 200; n++) {
    const d = new Uint8Array(randomBytes(n));
    assert.equal(aHex(sha256(d)), createHash('sha256').update(d).digest('hex'), `largo ${n}`);
  }
  const grande = new Uint8Array(randomBytes(262144));
  assert.equal(aHex(sha256(grande)), createHash('sha256').update(grande).digest('hex'));
});

test('SHA-256: ejemplos de la documentación (ids de fotos y modelos)', () => {
  assert.equal(aHex(sha256(utf8('foto1'))), '1a5918b7cac314aec2ee8f515ef2ecab03fc8d13e9a26ec6d86de8ac88260fff');
  assert.equal(aHex(sha256(utf8('emb2'))), 'ea7edf4550c7a22d9e2b0835aa7d51b36b328c043aee649fcd01b6720d0e0ca5');
  assert.equal(aHex(sha256(utf8('det'))), '3c2d493a01a75bfecc82d86ceb180a1318d50f3ec9ae1a8ca9eca8d26e527906');
});
