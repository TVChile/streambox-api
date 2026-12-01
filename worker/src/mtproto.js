// Cliente mínimo del protocolo de Telegram (MTProto 2.0) para el Worker (01-12, pedido del usuario: «que la API ya
// esté con la sesión iniciada y los equipos no tengan que entrar uno por uno»). Solo sirve para pedirle a Telegram
// cosas chicas con una sesión YA autorizada (la clave se creó en el navegador, en /telegram): aprobar el inicio de
// sesión de un equipo nuevo (auth.acceptLoginToken) y comprobar que la sesión sigue viva. Nunca crea claves (eso
// pide cálculos grandes que no caben en los 10 ms de procesador del plan gratis) ni baja video.
//
// Conexión: WebSocket a <dc>.web.telegram.org/apiws (la misma que usa Telegram Web), transporte «abreviado» con
// ofuscación (AES-CTR). Mensajes cifrados con AES-IGE y SHA-256 como manda MTProto 2.0. AES va hecho a mano porque
// WebCrypto no trae IGE ni deja seguir un CTR de a trozos; para unos pocos cientos de bytes cuesta casi nada.
// Funciona igual en el Worker (fetch con Upgrade) y en un navegador (new WebSocket), así se prueba desde la sesión.

// ---------- AES-256 por bloques ----------
const SBOX = new Uint8Array(256);
const INV = new Uint8Array(256);
(() => {
  const rot = (x, s) => ((x << s) | (x >>> (8 - s))) & 0xff;
  let p = 1;
  let q = 1;
  do {
    p = (p ^ ((p << 1) & 0xff) ^ (p & 0x80 ? 0x1b : 0)) & 0xff;
    q ^= q << 1;
    q ^= q << 2;
    q ^= q << 4;
    q &= 0xff;
    if (q & 0x80) q ^= 0x09;
    const x = (q ^ rot(q, 1) ^ rot(q, 2) ^ rot(q, 3) ^ rot(q, 4) ^ 0x63) & 0xff;
    SBOX[p] = x;
    INV[x] = p;
  } while (p !== 1);
  SBOX[0] = 0x63;
  INV[0x63] = 0;
})();
const xt = (a) => ((a << 1) ^ (a & 0x80 ? 0x1b : 0)) & 0xff;
const mul = (a, b) => {
  let r = 0;
  while (b) {
    if (b & 1) r ^= a;
    a = xt(a);
    b >>= 1;
  }
  return r;
};

class Aes {
  constructor(key) {
    // 256 bits: 14 vueltas, 60 palabras de 4 bytes
    const w = new Uint8Array(240);
    w.set(key);
    let rcon = 1;
    for (let i = 32; i < 240; i += 4) {
      let t = w.slice(i - 4, i);
      if (i % 32 === 0) {
        t = [SBOX[t[1]] ^ rcon, SBOX[t[2]], SBOX[t[3]], SBOX[t[0]]];
        rcon = xt(rcon);
      } else if (i % 32 === 16) t = [SBOX[t[0]], SBOX[t[1]], SBOX[t[2]], SBOX[t[3]]];
      for (let j = 0; j < 4; j++) w[i + j] = w[i - 32 + j] ^ t[j];
    }
    this.w = w;
  }

  encrypt(b) {
    const s = Uint8Array.from(b);
    const w = this.w;
    for (let i = 0; i < 16; i++) s[i] ^= w[i];
    for (let r = 1; r <= 14; r++) {
      for (let i = 0; i < 16; i++) s[i] = SBOX[s[i]];
      shiftRows(s);
      if (r < 14) {
        for (let c = 0; c < 16; c += 4) {
          const a0 = s[c], a1 = s[c + 1], a2 = s[c + 2], a3 = s[c + 3];
          const all = a0 ^ a1 ^ a2 ^ a3;
          s[c] ^= all ^ xt(a0 ^ a1);
          s[c + 1] ^= all ^ xt(a1 ^ a2);
          s[c + 2] ^= all ^ xt(a2 ^ a3);
          s[c + 3] ^= all ^ xt(a3 ^ a0);
        }
      }
      for (let i = 0; i < 16; i++) s[i] ^= w[r * 16 + i];
    }
    return s;
  }

  decrypt(b) {
    const s = Uint8Array.from(b);
    const w = this.w;
    for (let i = 0; i < 16; i++) s[i] ^= w[224 + i];
    for (let r = 13; r >= 0; r--) {
      invShiftRows(s);
      for (let i = 0; i < 16; i++) s[i] = INV[s[i]];
      for (let i = 0; i < 16; i++) s[i] ^= w[r * 16 + i];
      if (r > 0) {
        for (let c = 0; c < 16; c += 4) {
          const a0 = s[c], a1 = s[c + 1], a2 = s[c + 2], a3 = s[c + 3];
          s[c] = mul(a0, 14) ^ mul(a1, 11) ^ mul(a2, 13) ^ mul(a3, 9);
          s[c + 1] = mul(a0, 9) ^ mul(a1, 14) ^ mul(a2, 11) ^ mul(a3, 13);
          s[c + 2] = mul(a0, 13) ^ mul(a1, 9) ^ mul(a2, 14) ^ mul(a3, 11);
          s[c + 3] = mul(a0, 11) ^ mul(a1, 13) ^ mul(a2, 9) ^ mul(a3, 14);
        }
      }
    }
    return s;
  }
}
function shiftRows(s) {
  let t = s[1]; s[1] = s[5]; s[5] = s[9]; s[9] = s[13]; s[13] = t;
  t = s[2]; s[2] = s[10]; s[10] = t; t = s[6]; s[6] = s[14]; s[14] = t;
  t = s[15]; s[15] = s[11]; s[11] = s[7]; s[7] = s[3]; s[3] = t;
}
function invShiftRows(s) {
  let t = s[13]; s[13] = s[9]; s[9] = s[5]; s[5] = s[1]; s[1] = t;
  t = s[2]; s[2] = s[10]; s[10] = t; t = s[6]; s[6] = s[14]; s[14] = t;
  t = s[3]; s[3] = s[7]; s[7] = s[11]; s[11] = s[15]; s[15] = t;
}

// AES-CTR que sigue de a trozos (la ofuscación es un solo flujo durante toda la conexión)
class Ctr {
  constructor(key, iv) {
    this.aes = new Aes(key);
    this.ctr = Uint8Array.from(iv);
    this.ks = new Uint8Array(16);
    this.pos = 16;
  }

  apply(data) {
    const out = new Uint8Array(data.length);
    for (let i = 0; i < data.length; i++) {
      if (this.pos === 16) {
        this.ks = this.aes.encrypt(this.ctr);
        for (let j = 15; j >= 0; j--) if (++this.ctr[j] !== 256) break; else this.ctr[j] = 0;
        this.pos = 0;
      }
      out[i] = data[i] ^ this.ks[this.pos++];
    }
    return out;
  }
}

function ige(data, key, iv, enc) {
  const aes = new Aes(key);
  let x = iv.slice(0, 16);
  let y = iv.slice(16, 32);
  const out = new Uint8Array(data.length);
  for (let o = 0; o < data.length; o += 16) {
    const blk = data.slice(o, o + 16);
    const t = new Uint8Array(16);
    if (enc) {
      for (let i = 0; i < 16; i++) t[i] = blk[i] ^ x[i];
      const c = aes.encrypt(t);
      for (let i = 0; i < 16; i++) c[i] ^= y[i];
      out.set(c, o);
      x = c;
      y = blk;
    } else {
      for (let i = 0; i < 16; i++) t[i] = blk[i] ^ y[i];
      const p = aes.decrypt(t);
      for (let i = 0; i < 16; i++) p[i] ^= x[i];
      out.set(p, o);
      x = blk;
      y = p;
    }
  }
  return out;
}

// ---------- Ayudas ----------
const sha = async (alg, ...parts) => new Uint8Array(await crypto.subtle.digest(alg, cat(...parts)));
function cat(...parts) {
  const n = parts.reduce((s, p) => s + p.length, 0);
  const out = new Uint8Array(n);
  let o = 0;
  for (const p of parts) { out.set(p, o); o += p.length; }
  return out;
}
const eq = (a, b) => a.length === b.length && a.every((v, i) => v === b[i]);
function b64(s) {
  const t = String(s).replace(/-/g, '+').replace(/_/g, '/');
  return Uint8Array.from(atob(t + '='.repeat((4 - (t.length % 4)) % 4)), (ch) => ch.charCodeAt(0));
}

// Escritura y lectura de objetos TL (números en little-endian, textos con su largo y relleno a 4)
class W {
  constructor() { this.b = []; }
  int(v) { for (let i = 0; i < 4; i++) this.b.push((v >>> (8 * i)) & 0xff); return this; }
  long(v) { let x = BigInt.asUintN(64, BigInt(v)); for (let i = 0; i < 8; i++) { this.b.push(Number(x & 0xffn)); x >>= 8n; } return this; }
  bytes(u) {
    const d = typeof u === 'string' ? new TextEncoder().encode(u) : u;
    if (d.length < 254) this.b.push(d.length);
    else this.b.push(254, d.length & 0xff, (d.length >> 8) & 0xff, (d.length >> 16) & 0xff);
    for (const x of d) this.b.push(x);
    while (this.b.length % 4) this.b.push(0);
    return this;
  }
  raw(u) { for (const x of u) this.b.push(x); return this; }
  done() { return Uint8Array.from(this.b); }
}
class R {
  constructor(u) { this.u = u; this.o = 0; this.v = new DataView(u.buffer, u.byteOffset, u.byteLength); }
  int() { const x = this.v.getInt32(this.o, true); this.o += 4; return x; }
  uint() { const x = this.v.getUint32(this.o, true); this.o += 4; return x; }
  long() { const x = this.v.getBigUint64(this.o, true); this.o += 8; return x; }
  bytes() {
    let n = this.u[this.o];
    let h = 1;
    if (n === 254) { n = this.u[this.o + 1] | (this.u[this.o + 2] << 8) | (this.u[this.o + 3] << 16); h = 4; }
    const d = this.u.slice(this.o + h, this.o + h + n);
    this.o += h + n;
    while (this.o % 4) this.o++;
    return d;
  }
  str() { return new TextDecoder().decode(this.bytes()); }
  rest() { return this.u.slice(this.o); }
}

// Códigos de los objetos que se usan (capa 198, la de GramJS 2.26)
export const LAYER = 198;
const ID = {
  invokeWithLayer: 0xda9b0d0d,
  initConnection: 0xc1cd5ea9,
  acceptLoginToken: 0xe894ad4d,
  getState: 0xedd4882a, // updates.getState: solo responde con una sesión autorizada
  rpcResult: 0xf35c6d01,
  rpcError: 0x2144ca19,
  container: 0x73f1f8dc,
  gzip: 0x3072cfa1,
  badSalt: 0xedab447b,
  badMsg: 0xa7eff811,
  newSession: 0x9ec20908,
};
// La cabecera de ofuscación no puede empezar como otros protocolos (HEAD, POST, GET, OPTIONS, «PVrG» o la marca intermedia)
const BAD_START = ['HEAD', 'POST', 'GET ', 'OPTI', 'PVrG'].map((t) => [...t].map((ch) => ch.charCodeAt(0))).concat([[0xee, 0xee, 0xee, 0xee], [0xdd, 0xdd, 0xdd, 0xdd]]);
const DC_NAMES = { 1: 'pluto', 2: 'venus', 3: 'aurora', 4: 'vesta', 5: 'flora' };

export class TgError extends Error {
  constructor(code, message) { super(message); this.code = code; this.errorMessage = message; }
}

// Sesión de GramJS (StringSession): "1" + base64(dc[1] + largo[2] + dirección + puerto[2] + clave[256])
export function parseSession(s) {
  const t = String(s || '').trim();
  if (t[0] !== '1') throw new Error('sesión no válida');
  const u = b64(t.slice(1));
  const dc = u[0];
  const n = (u[1] << 8) | u[2];
  const key = u.slice(3 + n + 2);
  if (!DC_NAMES[dc] || key.length !== 256) throw new Error('sesión no válida');
  return { dc, key };
}

// ---------- Conexión ----------
async function openSocket(url) {
  if (typeof WebSocketPair !== 'undefined') {
    // Worker: WebSocket de salida con fetch + Upgrade
    const r = await fetch(url.replace(/^wss:/, 'https:'), { headers: { Upgrade: 'websocket', 'Sec-WebSocket-Protocol': 'binary' } });
    const ws = r.webSocket;
    if (!ws) throw new Error(`Telegram no abrió la conexión (${r.status})`);
    ws.accept();
    return ws;
  }
  const ws = new WebSocket(url, 'binary');
  ws.binaryType = 'arraybuffer';
  await new Promise((ok, ko) => { ws.onopen = ok; ws.onerror = () => ko(new Error('no se pudo conectar con Telegram')); });
  return ws;
}

class Conn {
  constructor(ws) {
    this.ws = ws;
    this.buf = new Uint8Array(0);
    this.waiters = [];
    this.closed = null;
    ws.addEventListener('message', (e) => {
      const d = e.data instanceof ArrayBuffer ? new Uint8Array(e.data) : new Uint8Array(e.data.buffer || e.data);
      this.buf = cat(this.buf, this.dec ? this.dec.apply(d) : d);
      this.wake();
    });
    ws.addEventListener('close', () => { this.closed = new Error('Telegram cerró la conexión'); this.wake(); });
    ws.addEventListener('error', () => { this.closed = new Error('falló la conexión con Telegram'); this.wake(); });
  }

  wake() { const w = this.waiters; this.waiters = []; w.forEach((f) => f()); }

  start() {
    // Cabecera de ofuscación: 64 bytes al azar con la marca del transporte abreviado (efefefef) en 56..60
    let r;
    do r = crypto.getRandomValues(new Uint8Array(64));
    while (r[0] === 0xef || BAD_START.some((k) => k.every((v, i) => r[i] === v)) || new DataView(r.buffer).getUint32(4) === 0);
    r.set([0xef, 0xef, 0xef, 0xef], 56);
    const rev = r.slice(8, 56).reverse();
    this.enc = new Ctr(r.slice(8, 40), r.slice(40, 56));
    this.dec = new Ctr(rev.slice(0, 32), rev.slice(32, 48));
    const e = this.enc.apply(r);
    const head = cat(r.slice(0, 56), e.slice(56, 64));
    this.ws.send(head);
  }

  send(packet) {
    const n = packet.length / 4;
    const len = n < 127 ? Uint8Array.of(n) : Uint8Array.of(0x7f, n & 0xff, (n >> 8) & 0xff, (n >> 16) & 0xff);
    this.ws.send(this.enc.apply(cat(len, packet)));
  }

  async take(n, deadline) {
    while (this.buf.length < n) {
      if (this.closed) throw this.closed;
      const left = deadline - Date.now();
      if (left <= 0) throw new Error('Telegram no respondió a tiempo');
      await new Promise((ok) => { this.waiters.push(ok); setTimeout(ok, left); });
    }
    const out = this.buf.slice(0, n);
    this.buf = this.buf.slice(n);
    return out;
  }

  async recv(deadline) {
    let n = (await this.take(1, deadline))[0];
    if (n === 0x7f) { const b = await this.take(3, deadline); n = b[0] | (b[1] << 8) | (b[2] << 16); }
    return this.take(n * 4, deadline);
  }

  close() { try { this.ws.close(1000); } catch {} }
}

// ---------- Sesión cifrada ----------
export class TgClient {
  constructor({ dc, key, apiId, device = 'API', timeoutMs = 12000 }) {
    this.dc = dc;
    this.key = key;
    this.apiId = apiId;
    this.device = device;
    this.timeoutMs = timeoutMs;
    this.salt = 0n;
    this.session = new DataView(crypto.getRandomValues(new Uint8Array(8)).buffer).getBigUint64(0, true);
    this.seq = 0;
    this.lastId = 0n;
    this.offset = 0; // diferencia de reloj con Telegram (s)
    this.inited = false;
  }

  async keyId() {
    if (!this.kid) this.kid = (await sha('SHA-1', this.key)).slice(12, 20);
    return this.kid;
  }

  async connect() {
    this.conn = new Conn(await openSocket(`wss://${DC_NAMES[this.dc]}.web.telegram.org:443/apiws`));
    this.conn.start();
  }

  close() { this.conn?.close(); }

  msgId() {
    const now = Date.now() / 1000 + this.offset;
    let id = (BigInt(Math.floor(now)) << 32n) | (BigInt(Math.floor((now % 1) * 2 ** 32)) & ~3n);
    if (id <= this.lastId) id = this.lastId + 4n;
    this.lastId = id;
    return id;
  }

  async sendMsg(body, content = true) {
    const id = this.msgId();
    const seq = content ? this.seq++ * 2 + 1 : this.seq * 2;
    const head = new W().long(this.salt).long(this.session).long(id).int(seq).int(body.length).done();
    let pad = 12 + (16 - ((head.length + body.length + 12) % 16)) % 16;
    const plain = cat(head, body, crypto.getRandomValues(new Uint8Array(pad)));
    const large = await sha('SHA-256', this.key.slice(88, 120), plain);
    const msgKey = large.slice(8, 24);
    const { k, iv } = await this.derive(msgKey, 0);
    this.conn.send(cat(await this.keyId(), msgKey, ige(plain, k, iv, true)));
    return id;
  }

  async derive(msgKey, x) {
    const a = await sha('SHA-256', msgKey, this.key.slice(x, x + 36));
    const b = await sha('SHA-256', this.key.slice(40 + x, 76 + x), msgKey);
    return { k: cat(a.slice(0, 8), b.slice(8, 24), a.slice(24, 32)), iv: cat(b.slice(0, 8), a.slice(8, 24), b.slice(24, 32)) };
  }

  async readMsg(deadline) {
    const p = await this.conn.recv(deadline);
    if (p.length === 4) {
      const code = new DataView(p.buffer, p.byteOffset).getInt32(0, true);
      throw new TgError(-code, code === -404 ? 'AUTH_KEY_UNKNOWN' : `TRANSPORT_${-code}`);
    }
    if (!eq(p.slice(0, 8), await this.keyId())) throw new Error('respuesta con otra clave');
    const msgKey = p.slice(8, 24);
    const { k, iv } = await this.derive(msgKey, 8);
    const plain = ige(p.slice(24), k, iv, false);
    const check = (await sha('SHA-256', this.key.slice(96, 128), plain)).slice(8, 24);
    if (!eq(check, msgKey)) throw new Error('respuesta alterada');
    const r = new R(plain);
    r.long(); // sal
    r.long(); // sesión
    const id = r.long();
    r.int();
    const len = r.int();
    return { id, body: plain.slice(32, 32 + len) };
  }

  // Manda una consulta (ya serializada) y devuelve el resultado (bytes del objeto)
  async invoke(query) {
    if (!this.conn) await this.connect();
    let body = query;
    if (!this.inited) {
      const init = new W().int(ID.initConnection).int(0).int(this.apiId)
        .bytes(this.device).bytes('Cloudflare').bytes('1.0').bytes('es').bytes('').bytes('es').raw(query).done();
      body = new W().int(ID.invokeWithLayer).int(LAYER).raw(init).done();
    }
    const deadline = Date.now() + this.timeoutMs;
    let want = await this.sendMsg(body);
    for (let tries = 0; tries < 6;) {
      const m = await this.readMsg(deadline);
      const out = await this.handle(m.id, m.body, want);
      if (out?.resend) {
        tries++;
        want = await this.sendMsg(body);
        continue;
      }
      if (out?.result) {
        this.inited = true;
        return out.result;
      }
    }
    throw new Error('Telegram no aceptó la consulta');
  }

  async handle(msgId, u, want) {
    const r = new R(u);
    const id = r.uint();
    if (id === ID.container) {
      const n = r.int();
      let res = null;
      for (let i = 0; i < n; i++) {
        const mid = r.long();
        r.int();
        const len = r.int();
        const inner = u.slice(r.o, r.o + len);
        r.o += len;
        const out = await this.handle(mid, inner, want);
        if (out && !res) res = out;
      }
      return res;
    }
    if (id === ID.gzip) return this.handle(msgId, await gunzip(r.bytes()), want);
    if (id === ID.newSession) { r.long(); r.long(); this.salt = r.long(); return null; }
    if (id === ID.badSalt) {
      const bad = r.long(); r.int(); r.int(); this.salt = r.long();
      return bad === want ? { resend: true } : null;
    }
    if (id === ID.badMsg) {
      const bad = r.long(); r.int(); const code = r.int();
      if (bad !== want) return null;
      if (code === 16 || code === 17) { this.offset = Number(msgId >> 32n) - Date.now() / 1000; return { resend: true }; }
      if (code === 32 || code === 33) { this.seq += code === 32 ? 16 : 0; return { resend: true }; }
      throw new TgError(code, `BAD_MSG_${code}`);
    }
    if (id === ID.rpcResult) {
      if (r.long() !== want) return null;
      let res = r.rest();
      let rid = new DataView(res.buffer, res.byteOffset).getUint32(0, true);
      if (rid === ID.gzip) { res = await gunzip(new R(res.slice(4)).bytes()); rid = new DataView(res.buffer, res.byteOffset).getUint32(0, true); }
      if (rid === ID.rpcError) { const e = new R(res.slice(4)); const code = e.int(); throw new TgError(code, e.str()); }
      return { result: res };
    }
    return null; // acuses, avisos y novedades: no hacen falta
  }

  // ¿La sesión está autorizada? (updates.getState solo responde con una sesión que inició sesión)
  async check() {
    await this.invoke(new W().int(ID.getState).done());
    return true;
  }

  // Aprueba el inicio de sesión de un equipo nuevo con el código que generó ese equipo (tg://login?token=…)
  async acceptLoginToken(token) {
    const res = await this.invoke(new W().int(ID.acceptLoginToken).bytes(token).done());
    return new DataView(res.buffer, res.byteOffset).getUint32(0, true);
  }
}

async function gunzip(u) {
  const s = new Blob([u]).stream().pipeThrough(new DecompressionStream('gzip'));
  return new Uint8Array(await new Response(s).arrayBuffer());
}

export { b64 as fromBase64 };
