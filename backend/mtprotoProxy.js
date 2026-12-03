const net = require('net');
const crypto = require('crypto');

/**
 * Parses and validates a Telegram MTProto proxy secret.
 * Supports:
 *  - Standard 16-byte obfuscated2 secrets (32 hex chars)
 *  - Padded intermediate secrets starting with `dd` (34 hex chars)
 *  - Fake-TLS secrets starting with `ee` (34+ hex chars + UTF-8 SNI domain)
 *  - Base64url-encoded MTProto secrets
 */
function parseMtprotoSecret(rawSecret) {
  if (!rawSecret || typeof rawSecret !== 'string') {
    return { valid: false, error: 'MTProto secret is required.' };
  }

  let cleaned = rawSecret.trim();
  if (cleaned.startsWith('0x') || cleaned.startsWith('0X')) {
    cleaned = cleaned.slice(2);
  }

  let hex = cleaned.toLowerCase();
  if (!/^[0-9a-f]+$/.test(hex)) {
    // Attempt base64 / base64url decode
    try {
      const normalizedB64 = cleaned.replace(/-/g, '+').replace(/_/g, '/');
      const buf = Buffer.from(normalizedB64, 'base64');
      if (buf.length >= 16) {
        hex = buf.toString('hex');
      }
    } catch (_) {
      return { valid: false, error: 'MTProto secret must be hex or base64url.' };
    }
  }

  if (hex.length % 2 !== 0 || !/^[0-9a-f]+$/.test(hex)) {
    return { valid: false, error: 'Invalid MTProto secret hex encoding.' };
  }

  const bytes = Buffer.from(hex, 'hex');
  if (bytes.length === 16) {
    return {
      valid: true,
      mode: 'standard',
      normalizedHex: hex,
      keyBytes: bytes,
      sniDomain: null,
    };
  }

  if (bytes.length === 17 && bytes[0] === 0xdd) {
    return {
      valid: true,
      mode: 'padded',
      normalizedHex: hex,
      keyBytes: bytes.subarray(1, 17),
      sniDomain: null,
    };
  }

  if (bytes.length >= 18 && bytes[0] === 0xee) {
    const sniDomain = bytes.subarray(17).toString('utf8');
    if (!sniDomain || !/^[a-zA-Z0-9.-]+$/.test(sniDomain)) {
      return { valid: false, error: 'Invalid Fake-TLS SNI domain in ee-prefixed MTProto secret.' };
    }
    return {
      valid: true,
      mode: 'faketls',
      normalizedHex: hex,
      keyBytes: bytes.subarray(1, 17),
      sniDomain,
    };
  }

  return {
    valid: false,
    error: `Unsupported MTProto secret length (${bytes.length} bytes). Expected 16, 17 (dd...), or 18+ (ee...).`,
  };
}

function buildSniExtension(domain) {
  const hostBuf = Buffer.from(domain, 'ascii');
  const listLen = 1 + 2 + hostBuf.length;
  const body = Buffer.alloc(2 + listLen);
  body.writeUInt16BE(listLen, 0);
  body[2] = 0x00; // host_name
  body.writeUInt16BE(hostBuf.length, 3);
  hostBuf.copy(body, 5);

  const ext = Buffer.alloc(4 + body.length);
  ext.writeUInt16BE(0x0000, 0); // server_name
  ext.writeUInt16BE(body.length, 2);
  body.copy(ext, 4);
  return ext;
}

function buildSupportedVersionsExtension() {
  return Buffer.from([
    0x00, 0x2b, // supported_versions
    0x00, 0x03, // ext len
    0x02,       // list len
    0x03, 0x04, // TLS 1.3
  ]);
}

function buildSupportedGroupsExtension() {
  return Buffer.from([
    0x00, 0x0a, // supported_groups
    0x00, 0x04,
    0x00, 0x02,
    0x00, 0x1d, // x25519
  ]);
}

function buildKeyShareExtension() {
  const pub = crypto.randomBytes(32);
  const ext = Buffer.alloc(4 + 2 + 2 + 2 + 32);
  ext.writeUInt16BE(0x0033, 0); // key_share
  ext.writeUInt16BE(38, 2);
  ext.writeUInt16BE(36, 4);
  ext.writeUInt16BE(0x001d, 6); // x25519
  ext.writeUInt16BE(32, 8);
  pub.copy(ext, 10);
  return ext;
}

/**
 * Builds a Telegram Fake-TLS ClientHello stamped with HMAC-SHA256 using the 16-byte proxy key.
 */
function buildFakeTlsClientHello(keyBytes, sniDomain) {
  const randomOffset = 5 + 4 + 2; // TLS record (5) + handshake header (4) + legacy_version (2)
  const sessionId = crypto.randomBytes(32);
  const cipherSuites = Buffer.from([
    0x00, 0x06,
    0x13, 0x01, // TLS_AES_128_GCM_SHA256
    0x13, 0x02, // TLS_AES_256_GCM_SHA384
    0x13, 0x03, // TLS_CHACHA20_POLY1305_SHA256
  ]);
  const compressionMethods = Buffer.from([0x01, 0x00]);
  const extensions = Buffer.concat([
    buildSniExtension(sniDomain || 'www.google.com'),
    buildSupportedVersionsExtension(),
    buildSupportedGroupsExtension(),
    buildKeyShareExtension(),
  ]);

  const extLenBuf = Buffer.alloc(2);
  extLenBuf.writeUInt16BE(extensions.length, 0);

  const clientHelloBody = Buffer.concat([
    Buffer.from([0x03, 0x03]), // legacy_version TLS 1.2
    Buffer.alloc(32, 0),       // random placeholder
    Buffer.from([32]),         // session_id len
    sessionId,
    cipherSuites,
    compressionMethods,
    extLenBuf,
    extensions,
  ]);

  const handshakeHeader = Buffer.alloc(4);
  handshakeHeader[0] = 0x01; // ClientHello
  handshakeHeader.writeUIntBE(clientHelloBody.length, 1, 3);

  const recordHeader = Buffer.alloc(5);
  recordHeader[0] = 0x16; // Handshake
  recordHeader[1] = 0x03;
  recordHeader[2] = 0x01; // TLS 1.0 record legacy version
  recordHeader.writeUInt16BE(handshakeHeader.length + clientHelloBody.length, 3);

  const packet = Buffer.concat([recordHeader, handshakeHeader, clientHelloBody]);

  // Telegram Fake-TLS digest: HMAC-SHA256(key, packet_with_zero_random) with timestamp XORed into bytes 28..31
  const digest = crypto.createHmac('sha256', keyBytes).update(packet).digest();
  const ts = Math.floor(Date.now() / 1000);
  const tsBuf = Buffer.alloc(4);
  tsBuf.writeUInt32LE(ts >>> 0, 0);
  for (let i = 0; i < 4; i++) {
    digest[28 + i] ^= tsBuf[i];
  }
  digest.copy(packet, randomOffset);
  return packet;
}

/**
 * Tests reachability and Fake-TLS/TCP handshake of an MTProto proxy.
 */
function probeMtprotoProxy({ host, port, secret, timeoutMs = 8000 }) {
  return new Promise((resolve) => {
    const parsed = parseMtprotoSecret(secret);
    if (!parsed.valid) {
      resolve({ ok: false, error: parsed.error });
      return;
    }
    if (!host || !port) {
      resolve({ ok: false, error: 'MTProto proxy host and port are required.' });
      return;
    }

    const start = Date.now();
    let settled = false;
    const socket = net.createConnection({ host, port: Number(port) });

    const finish = (result) => {
      if (settled) return;
      settled = true;
      try {
        socket.destroy();
      } catch (_) {}
      resolve(result);
    };

    socket.setTimeout(timeoutMs);

    socket.on('connect', () => {
      if (parsed.mode !== 'faketls') {
        finish({
          ok: true,
          mode: parsed.mode,
          sniDomain: null,
          latencyMs: Date.now() - start,
          message: `MTProto TCP connected (${parsed.mode})`,
        });
        return;
      }
      try {
        const hello = buildFakeTlsClientHello(parsed.keyBytes, parsed.sniDomain);
        socket.write(hello);
      } catch (err) {
        finish({ ok: false, error: `Fake-TLS build failed: ${err.message}` });
      }
    });

    socket.on('data', (chunk) => {
      // Valid TLS ServerHello starts with record type 0x16 (Handshake) and TLS version 0x03 0x03
      if (chunk.length >= 5 && chunk[0] === 0x16 && chunk[1] === 0x03) {
        finish({
          ok: true,
          mode: parsed.mode,
          sniDomain: parsed.sniDomain,
          latencyMs: Date.now() - start,
          message: `MTProto Fake-TLS handshake verified (SNI: ${parsed.sniDomain})`,
        });
      } else {
        finish({
          ok: false,
          error: 'MTProto proxy returned unexpected non-TLS handshake response.',
        });
      }
    });

    socket.on('timeout', () => {
      finish({ ok: false, error: `MTProto proxy ${host}:${port} timed out after ${timeoutMs}ms.` });
    });

    socket.on('error', (err) => {
      finish({ ok: false, error: `MTProto proxy error: ${err.message}` });
    });

    socket.on('close', () => {
      if (!settled) {
        finish({
          ok: false,
          error: 'MTProto proxy closed connection during handshake (verify secret/host/port).',
        });
      }
    });
  });
}

module.exports = {
  parseMtprotoSecret,
  buildFakeTlsClientHello,
  probeMtprotoProxy,
};
