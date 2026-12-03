const test = require('node:test');
const assert = require('node:assert/strict');
const { parseMtprotoSecret, buildFakeTlsClientHello } = require('./mtprotoProxy');

test('parses standard 16-byte MTProto secret', () => {
  const res = parseMtprotoSecret('00112233445566778899aabbccddeeff');
  assert.equal(res.valid, true);
  assert.equal(res.mode, 'standard');
  assert.equal(res.keyBytes.length, 16);
  assert.equal(res.sniDomain, null);
});

test('parses dd-prefixed padded MTProto secret', () => {
  const res = parseMtprotoSecret('dd00112233445566778899aabbccddeeff');
  assert.equal(res.valid, true);
  assert.equal(res.mode, 'padded');
  assert.equal(res.keyBytes.length, 16);
});

test('parses ee-prefixed Fake-TLS MTProto secret and extracts SNI domain', () => {
  const domainHex = Buffer.from('example.com', 'ascii').toString('hex');
  const res = parseMtprotoSecret('ee00112233445566778899aabbccddeeff' + domainHex);
  assert.equal(res.valid, true);
  assert.equal(res.mode, 'faketls');
  assert.equal(res.sniDomain, 'example.com');
  assert.equal(res.keyBytes.length, 16);

  const hello = buildFakeTlsClientHello(res.keyBytes, res.sniDomain);
  assert.equal(hello[0], 0x16);
  assert.equal(hello[1], 0x03);
  assert.equal(hello[5], 0x01);
  assert.ok(hello.includes(Buffer.from('example.com', 'ascii')));
});

test('rejects malformed MTProto secret', () => {
  const res = parseMtprotoSecret('invalid-secret');
  assert.equal(res.valid, false);
});
