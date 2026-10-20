// Motor de reproducción de MKV en el navegador (común a PC, celular y TV), sin servidor.
// Muchos navegadores no abren MKV con H265 ni decodifican audio EAC3/AC3/DTS. Este motor:
//   1. lee el MKV por partes con peticiones Range, con lectura anticipada (libav.js en un worker),
//   2. reempaqueta el video a MP4 fragmentado (sin recodificar) y lo pasa al <video> con Media Source,
//   3. decodifica la pista de audio elegida (ffmpeg.wasm para EAC3/AC3/DTS, WebCodecs para AAC/Opus)
//      y la reproduce con Web Audio, sincronizada con el video.
// Todo el archivo se descarga una sola vez. Los controles (PC / celular / TV) están en player-ui.js.

import { initSegment, mediaSegment, avcCodec, hevcCodec, av1Codec } from './fmp4.js';

const LIBAV_BASE = new URL('./vendor/libav', import.meta.url).href; // propio: permite usar un worker
const CORE_BASE = 'https://unpkg.com/@ffmpeg/core@0.12.10/dist/esm';

const RAW_FORMAT = { eac3: 'eac3', ac3: 'ac3', dts: 'dts', truehd: 'truehd', mlp: 'mlp', mp2: 'mp3', mp1: 'mp3' }; // ffmpeg.wasm
// Si el navegador no decodifica estos con WebCodecs, ffmpeg.wasm (AAC envuelto en ADTS, MP3 tal cual)
const RAW_FALLBACK = { aac: 'aac', mp3: 'mp3' };
const WEBCODECS_AUDIO = { aac: 'mp4a.40.2', opus: 'opus', mp3: 'mp3', flac: 'flac', vorbis: 'vorbis' };
const SPANISH = /^(spa|es|esp|lat|spa-419|es-419|es-mx|es-la)$/i;
const LANG_NAMES = { spa: 'Español', es: 'Español', lat: 'Español latino', eng: 'Inglés', en: 'Inglés', por: 'Portugués', pt: 'Portugués', fre: 'Francés', fra: 'Francés', ita: 'Italiano', ger: 'Alemán', deu: 'Alemán', jpn: 'Japonés', kor: 'Coreano' };

const CHUNK = 1024 * 1024; // bytes por petición Range (1 MB: poca espera por bloque incluso con red lenta)
const READ_AHEAD = 6; // bloques que se piden por adelantado (descargas en paralelo)
// Por el proxy de la API (http o sin CORS) cada bloque es 1 petición al Worker: bloques de 4 MB y menos
// lectura anticipada (4× menos peticiones; ~40 MB en memoria, aguanta celulares y TVs)
const PROXY_CHUNK = 4 * 1024 * 1024;
const PROXY_READ_AHEAD = 4;
const VIDEO_AHEAD = 90; // segundos de video en búfer por delante (colchón contra bajones de red)
const BEHIND = 30; // segundos de video que se conservan por detrás
const AUDIO_AHEAD = 30; // segundos de audio decodificado por delante
const BATCH = 8; // segundos de audio por decodificación (menos llamadas a ffmpeg = menos memoria)
const START_CUSHION = 1; // segundos listos para empezar (el resto del colchón se llena mientras se ve)
// Mientras se lee el inicio del archivo, casi sin lectura anticipada: el primer bloque llega antes si no
// comparte la red con otros 6 (en 4G, 7 MB en paralelo tardan ~2 s). Al empezar a reproducir sube a la normal.
const INIT_READ_AHEAD = 2;
const BLOCK_TIMEOUT_MS = 20000; // un bloque que no termina en este tiempo se vuelve a pedir
const READ_AHEAD_PARALLEL = 2; // bloques por adelantado bajando a la vez (más se reparten la red)
const PRELOAD_SECONDS = 6; // lo que se precarga al abrir la ficha (pocos MB)
const PARTIAL_MIN = 12; // cuadros mínimos para escribir un trozo de grupo (menos = demasiados fragmentos)
const REORDER = 8; // cuadros de margen al escribir por partes (los B llegan antes que su orden de imagen)
const AUDIO_LOW = 4; // con menos audio listo que esto, se decodifica sin esperar la tanda completa
const REBUFFER_CUSHION = 3;
const LOW_BUFFER = 5; // segundos de video por delante bajo los que se prioriza lo inmediato
const SNAP_MAX = 12; // tras un salto se empieza en el keyframe anterior si está a menos de esto (s) // segundos que se recargan tras quedarse sin datos de verdad
const DRIFT = 0.2; // desfase tolerado (s); se corrige solo si se repite
const AV_NOPTS = -9223372036854775808;

// ---------- Elegir pista de audio (motor, HLS y <video> nativo usan la misma regla) ----------
// Idioma normalizado: "spa", "es", "esp", "es-419", "lat"… son todos español
export function normLang(l) {
  const x = String(l || '').toLowerCase();
  if (/^(es|spa|esp|lat|es-\w+|spa-\w+)$/.test(x)) return 'es';
  if (/^(en|eng|en-\w+)$/.test(x)) return 'en';
  if (/^(pt|por|pt-\w+)$/.test(x)) return 'pt';
  if (/^(und|unk|mis|zxx)?$/.test(x)) return '';
  return x.slice(0, 2);
}
// Variante del español: latino o castellano (por el código o el nombre de la pista)
function variant(t) {
  // Sin lo que va entre corchetes: es la etiqueta de la fuente ("[LatinoStreams]" en TODAS sus pistas, también
  // en las de inglés o España), no el idioma
  const text = `${t.lang || ''} ${t.title || t.name || ''}`.replace(/\[[^\]]*\]|latino ?streams?/gi, ' ').toLowerCase();
  if (/latin|latam|\blat\b|m[eé]x|419|es-(mx|la|us|ar|cl|co)/.test(text)) return 'lat';
  if (/castell|espa[nñ]a|\bcast\b|es-es|spain|europe/.test(text)) return 'cast';
  return '';
}
// Puntaje de una pista: con una elegida antes (want), la más parecida (idioma, variante, nombre); sin ella,
// español latino primero, luego español
// Sin código de idioma en el archivo: se deduce del nombre de la pista (sin la etiqueta de la fuente entre corchetes)
function langOf(t) {
  const code = normLang(t.lang);
  if (code) return code;
  const name = String(t.title || t.name || '').replace(/\[[^\]]*\]|latino ?streams?/gi, ' ').toLowerCase();
  if (/espa[nñ]ol|spanish|latino|castellano/.test(name)) return 'es';
  if (/english|ingl[eé]s/.test(name)) return 'en';
  return '';
}

export function audioScore(t, want) {
  const pref = (langOf(t) === 'es' ? 2 : 0) + (variant(t) === 'lat' ? 1 : 0);
  if (!want) return pref;
  const same = (langOf(t) && langOf(t) === langOf(want) ? 4 : 0)
    + (variant(t) && variant(t) === variant(want) ? 2 : 0)
    + ((t.title || t.name) && (t.title || t.name) === (want.title || want.name) ? 1 : 0);
  return same * 10 + pref;
}
const audioMatch = (t, want) => audioScore(t, want);

// Cabecera ADTS de 7 bytes para cada paquete AAC (ffmpeg.wasm lee AAC "suelto" solo así), sacada de su
// AudioSpecificConfig (extradata del contenedor)
function adtsHeaderMaker(asc) {
  const object = Math.min(4, Math.max(1, asc[0] >> 3)) - 1; // ADTS solo tiene perfiles 1-4 (HE-AAC: LC + SBR implícito)
  const freq = ((asc[0] & 7) << 1) | (asc[1] >> 7);
  const ch = (asc[1] >> 3) & 15;
  return (len) => {
    const n = len + 7;
    return new Uint8Array([0xff, 0xf1, (object << 6) | (freq << 2) | (ch >> 2), ((ch & 3) << 6) | ((n >> 11) & 3), (n >> 3) & 0xff, ((n & 7) << 5) | 0x1f, 0xfc]);
  };
}

// ---------- Librerías compartidas (carga perezosa) ----------

const readers = new Map();
let libavP = null;
const getLibav = () =>
  (libavP ??= import(`${LIBAV_BASE}/libav-webcodecs.mjs`)
    .then((m) => (m.default || globalThis.LibAV).LibAV({ base: LIBAV_BASE, nothreads: true }))
    .then((libav) => {
      libav.onblockread = (name, pos, len) => readers.get(name)?.(pos, len);
      return libav;
    })
    .catch((e) => {
      libavP = null;
      throw e;
    }));

async function fetchBlob(url, type, onProgress) {
  const res = await fetch(url);
  if (!res.ok) throw new Error(`No se pudo descargar ${url.split('/').pop()}`);
  const total = Number(res.headers.get('content-length')) || 0;
  const reader = res.body.getReader();
  const parts = [];
  let got = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    parts.push(value);
    got += value.length;
    if (total) onProgress?.(got / total);
  }
  return URL.createObjectURL(new Blob(parts, { type }));
}

// Archivos de ffmpeg.wasm: se descargan una vez y quedan en memoria para poder reiniciarlo sin bajarlos de nuevo
let coreFilesP = null;
const getCoreFiles = (onProgress) =>
  (coreFilesP ??= Promise.all([
    fetchBlob(`${CORE_BASE}/ffmpeg-core.js`, 'text/javascript'),
    fetchBlob(`${CORE_BASE}/ffmpeg-core.wasm`, 'application/wasm', onProgress),
  ]).then((files) => {
    try {
      localStorage.setItem('ffmpeg', '1'); // ya está en la caché del navegador: precargarlo no gasta datos
    } catch { /* sin almacenamiento */ }
    return files;
  }).catch((e) => {
    coreFilesP = null;
    throw e;
  }));

let ffmpegP = null;
let ffExecs = 0;
const getFFmpeg = (onProgress) =>
  (ffmpegP ??= (async () => {
    const { FFmpeg } = await import('./vendor/ffmpeg/index.js');
    const [coreURL, wasmURL] = await getCoreFiles(onProgress);
    const ff = new FFmpeg();
    await ff.load({ coreURL, wasmURL });
    ffExecs = 0;
    return ff;
  })().catch((e) => {
    ffmpegP = null;
    throw e;
  }));

// Reinicia ffmpeg.wasm (si se colgó o acumuló memoria). Tarda ~1 s; los archivos ya están en memoria.
async function resetFFmpeg() {
  const old = ffmpegP;
  ffmpegP = null;
  try {
    (await old)?.terminate();
  } catch { /* ya estaba caído */ }
}

let ffQueue = Promise.resolve();
const serial = (fn) => (ffQueue = ffQueue.then(fn, fn));

const EXEC_TIMEOUT = 15000;
const EXECS_BEFORE_RESTART = 250; // ffmpeg.wasm pierde memoria con muchas ejecuciones: se reinicia antes

// Decodifica audio "crudo" a PCM estéreo. Si ffmpeg falla o se cuelga, se reinicia y se reintenta una vez.
// isStale(): si devuelve true al llegar su turno, el trabajo se descarta (p. ej. tras un salto)
function decodeRaw(format, bytes, rate, isStale) {
  return serial(async () => {
    if (isStale?.()) return null;
    for (let attempt = 0; attempt < 2; attempt++) {
      if (ffExecs >= EXECS_BEFORE_RESTART) await resetFFmpeg();
      const ff = await getFFmpeg();
      try {
        const run = (async () => {
          await ff.writeFile('in.raw', bytes);
          await ff.exec(['-hide_banner', '-loglevel', 'error', '-f', format, '-i', 'in.raw', '-ac', '2', '-ar', String(rate), '-f', 'f32le', 'out.pcm']);
          const out = await ff.readFile('out.pcm');
          await ff.deleteFile('out.pcm').catch(() => {});
          return out;
        })();
        const out = await Promise.race([run, sleep(EXEC_TIMEOUT).then(() => Promise.reject(new Error('ffmpeg no responde')))]);
        ffExecs++;
        return new Float32Array(out.buffer, out.byteOffset, out.byteLength / 4);
      } catch (err) {
        console.warn('[audio] reiniciando el decodificador:', err.message);
        await resetFFmpeg();
        if (attempt === 1) throw err;
      }
    }
  });
}

// Los celulares y TVs solo dejan sonar Web Audio si se activa durante una acción del usuario
let sharedCtx = null;
export function unlockAudio() {
  sharedCtx ??= new AudioContext({ latencyHint: 'playback' });
  if (sharedCtx.state !== 'running') sharedCtx.resume().catch(() => {});
}

// Precarga en segundo plano (al abrir una ficha). No gasta límites de la API.
// audio: también el motor de audio (ffmpeg.wasm, ~31 MB) para EAC3/AC3/DTS. En celulares no conviene: se
// baja solo cuando una película lo necesita.
export function warmupPlayer({ audio = true } = {}) {
  if (!canUseMkvPlayer()) return;
  getLibav().catch(() => {});
  if (audio) getFFmpeg().catch(() => {});
}

// Velocidad de descarga medida (kbps), recordada entre sesiones. La app la envía a la API
// para que elija una calidad que la red pueda reproducir sin trabarse.
let speedKbps = (() => {
  try {
    return Number(localStorage.getItem('kbps')) || 0;
  } catch {
    return 0;
  }
})();
let sessionKbps = 0; // medida en esta sesión (la guardada puede ser de otra red, ej. wifi)
function recordSpeed(bytes, ms) {
  if (bytes < 256 * 1024 || ms < 50) return; // muestras pequeñas no son fiables
  const kbps = (bytes * 8) / ms;
  speedKbps = speedKbps ? speedKbps * 0.8 + kbps * 0.2 : kbps;
  sessionKbps = sessionKbps ? sessionKbps * 0.7 + kbps * 0.3 : kbps;
  try {
    localStorage.setItem('kbps', String(Math.round(speedKbps)));
  } catch { /* sin almacenamiento */ }
}
export const measuredKbps = () => Math.round(speedKbps);

// Lo que entrega la red en total: bytes recibidos / tiempo con alguna descarga activa (varias descargas a la
// vez se reparten la misma red: medir cada una y multiplicar sobrestimaba la velocidad)
const net = { busy: 0, since: 0, bytes: 0 };
function netStart() {
  if (net.busy++ === 0) (net.since = performance.now()), (net.bytes = 0);
}
function netEnd(bytes) {
  net.bytes += bytes;
  net.busy--;
  const ms = performance.now() - net.since;
  if (net.busy === 0 || ms > 1000) {
    recordSpeed(net.bytes, ms);
    net.since = performance.now();
    net.bytes = 0;
  }
}

export const canUseMkvPlayer = () => 'MediaSource' in window || 'ManagedMediaSource' in window;
const MS = () => window.ManagedMediaSource || window.MediaSource; // ManagedMediaSource: iPhone

const ts = (lo, hi) => {
  const v = (hi || 0) * 4294967296 + (lo >>> 0);
  return v === AV_NOPTS || hi === -2147483648 ? null : v;
};
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let deviceSeq = 0;

// Nombre limpio, como la app: "Español (Latinoamérica)", "Inglés · CC", "… · 5.1". Del código de idioma (o, si no lo
// trae, del nombre) y solo lo que el nombre dice de verdad; nunca las etiquetas de la fuente ("[LatinoStreams]"…)
const SOURCE_TAGS = /\[[^\]]*\]|latino ?streams?/gi;
function trackLabel(t, all) {
  const raw = String(t.title || t.name || '');
  const clean = raw.replace(SOURCE_TAGS, ' ').toLowerCase();
  const code = langOf(t);
  let base = LANG_NAMES[code] || (code ? code.toUpperCase() : `Audio ${all.indexOf(t) + 1}`);
  if (code === 'es') {
    const v = variant(t);
    if (v === 'lat') base = 'Español (Latinoamérica)';
    else if (v === 'cast') base = 'Español (España)';
  }
  const extras = [/\b(cc|sdh)\b/i.test(raw) && 'CC', /comentario|commentary/.test(clean) && 'Comentarios'].filter(Boolean);
  const ch = t.channels >= 8 ? '7.1' : t.channels >= 6 ? '5.1' : '';
  return [base, ...extras, ch].filter(Boolean).join(' · ');
}

// ---------- Motor ----------

export class MkvPlayer {
  static async open(video, url, opts = {}) {
    const p = new MkvPlayer(video, url, opts);
    try {
      await p.init();
      return p;
    } catch (err) {
      p.destroy();
      throw err;
    }
  }

  // preload: true = solo precarga los primeros segundos (al abrir la ficha) hasta que se reproduzca
  constructor(video, url, { onStatus, onError, proxyUrl, preload, preferAudio, maxConnections } = {}) {
    this.video = video;
    this.url = url;
    this.proxyUrl = proxyUrl;
    // IPTV (Xtream): la cuenta admite 1 conexión a la vez; con más responde 509 y corta el video
    this.maxConn = maxConnections || 0;
    this.conns = 0;
    this.waiters = [];
    this.preferAudio = preferAudio || null; // { lang, title }: la pista elegida antes (otra calidad u otro servidor)
    this.onStatus = onStatus || (() => {});
    this.onError = onError || (() => {});
    this.abort = new AbortController();
    this.readErrors = 0; // lecturas fallidas seguidas (red); se reinicia al leer bien
    this.blocks = new Map(); // índice de bloque -> Promise<Uint8Array> (lectura anticipada)
    this.buffers = []; // audio decodificado: { start, end, buffer }
    this.sources = new Set();
    this.generation = 0;
    this.audioUntil = 0;
    this.audioQueued = 0; // fin del último lote de audio enviado a decodificar (s)
    this.decoding = 0; // decodificaciones en curso
    this.audioFrom = -Infinity; // tras un salto, se ignora el audio anterior a este instante
    this.fastBatch = true; // primer trozo de audio corto para arrancar antes
    this.autoPaused = false; // pausa puesta por el motor para recargar (no por el usuario)
    this.cushion = START_CUSHION;
    this.suspendedTicks = 0;
    this.onBuffering = () => {};
    this.onNeedsGesture = () => {};
    this.gop = []; // grupo de video en curso (hasta el próximo keyframe)
    this.gopWritten = 0; // paquetes del grupo en curso ya escritos (con poco búfer se escribe por partes)
    this.pendingGop = null; // grupo completo que espera al siguiente para conocer su duración exacta
    this.appendQueue = [];
    this.seq = 1;
    this.volume = 1;
    this.muted = false;
    this.stalled = false;
    this.driftHits = 0;
    this.audioTracks = [];
    this.subtitleTracks = [];
    this.subtitle = null;
    this.preloadLimit = preload ? PRELOAD_SECONDS : null;
    this.destroyed = false;
    this.chunk = CHUNK;
    this.readAhead = READ_AHEAD;
  }

  // ---------- Red: bloques de 1 MB (4 MB por el proxy) con lectura anticipada ----------

  // Un fallo pasajero (corte, 5xx) o una conexión colgada (sin terminar en BLOCK_TIMEOUT_MS) se reintenta
  // hasta 3 veces con espera creciente, en vez de dejar el video trabado para siempre.
  async range(start, end, signal = this.abort.signal) {
    for (let attempt = 0; ; attempt++) {
      try {
        return await this.rangeOnce(start, end, signal);
      } catch (err) {
        // 509: el IPTV todavía cuenta la conexión anterior (recién cerrada, o la verificación de la API): se
        // reintenta con más paciencia (0,7 s, 1,4 s, 2,8 s)
        // Hasta ~13 s en total: lo que tarda un IPTV en soltar la conexión de quien recién salió
        const busy = err.message === 'HTTP 509';
        if (signal.aborted || this.destroyed || attempt >= (busy ? 5 : 2)) throw err;
        if (busy && attempt >= 1) this.onStatus('Esperando al servidor…');
        await sleep(busy ? Math.min(4000, 700 * 2 ** attempt) : 400 * 2 ** attempt);
      }
    }
  }

  // Turno para descargar: con maxConn, solo esa cantidad de conexiones abiertas a la vez (las demás esperan)
  slot(signal) {
    if (!this.maxConn) return Promise.resolve(() => {});
    return new Promise((ok, fail) => {
      const grant = () => {
        this.conns++;
        let done = false;
        ok(() => {
          if (done) return;
          done = true;
          this.conns--;
          this.waiters.shift()?.();
        });
      };
      if (this.conns < this.maxConn) return grant();
      const onAbort = () => {
        const i = this.waiters.indexOf(wait);
        if (i >= 0) this.waiters.splice(i, 1);
        fail(new DOMException('Cancelado', 'AbortError'));
      };
      const wait = () => {
        signal.removeEventListener('abort', onAbort);
        grant();
      };
      signal.addEventListener('abort', onAbort, { once: true });
      this.waiters.push(wait);
    });
  }

  async rangeOnce(start, end, signal) {
    const release = await this.slot(signal);
    try {
      return await this.rangeFetch(start, end, signal);
    } finally {
      release();
    }
  }

  async rangeFetch(start, end, signal) {
    const limit = AbortSignal.any ? AbortSignal.any([signal, AbortSignal.timeout(BLOCK_TIMEOUT_MS)]) : signal;
    const get = (u) => fetch(u, { headers: { Range: `bytes=${start}-${end}` }, signal: limit });
    let res;
    try {
      res = await get(this.url);
    } catch (err) {
      if (err.name === 'AbortError' || err.name === 'TimeoutError' || !this.proxyUrl) throw err;
      this.url = this.proxyUrl; // el CDN no permite CORS: se usa el proxy firmado de la API
      this.proxyUrl = null;
      res = await get(this.url);
    }
    if (res.status !== 206 && res.status !== 200) throw new Error(`HTTP ${res.status}`);
    netStart();
    let data;
    try {
      data = new Uint8Array(await res.arrayBuffer());
    } finally {
      netEnd(data?.length || 0);
    }
    if (res.status === 200 && data.length > end - start + 1) data = data.subarray(start, end + 1);
    return data;
  }

  block(i) {
    if (!this.blocks.has(i)) {
      const start = i * this.chunk;
      const ctrl = new AbortController();
      this.abort.signal.addEventListener('abort', () => ctrl.abort(), { once: true });
      const p = this.range(start, Math.min(this.size, start + this.chunk) - 1, ctrl.signal);
      const entry = { p, ctrl, done: false };
      p.then(() => (entry.done = true)).catch(() => this.blocks.get(i)?.p === p && this.blocks.delete(i));
      this.blocks.set(i, entry);
    }
    return this.blocks.get(i).p;
  }

  // Conserva solo los bloques alrededor del que se está leyendo. Tras un salto, cancela al
  // instante las descargas de la posición anterior (si no, competirían por la red).
  trimBlocks(current) {
    // Al iniciar, el demuxer salta al final del archivo (índice) y vuelve: no se descarta lo ya bajado
    if (this.initializing) return;
    for (const [k, b] of this.blocks) {
      if (k === this.lastBlock) continue; // índice del MKV (Cues): el demuxer lo usa en cada salto
      if (k < current - 2 || k > current + this.readAhead + 2) {
        b.ctrl.abort();
        this.blocks.delete(k);
      }
    }
  }

  prefetch(last) {
    const ahead = this.initializing ? INIT_READ_AHEAD : this.readAhead;
    const inFlight = [...this.blocks.values()].filter((b) => !b.done).length;
    // Con poco búfer (al empezar, tras un salto) de a uno: el bloque que el demuxer pedirá enseguida baja con
    // toda la red en vez de repartirla con el siguiente
    const parallel = this.maxConn || (!this.initializing && this.sb && this.videoAhead() < LOW_BUFFER ? 1 : READ_AHEAD_PARALLEL);
    let room = Math.max(0, parallel - inFlight);
    for (let i = last + 1; room > 0 && i <= last + ahead && i * this.chunk < this.size; i++) {
      if (this.blocks.has(i)) continue;
      room--;
      this.block(i)
        .then(() => this.prefetch(last))
        .catch(() => {});
    }
  }

  // libav.js guarda el último error del lector y lo repite en cada lectura sin volver a pedir datos (el
  // video quedaría trabado para siempre). Un búfer vacío lo borra: la próxima lectura vuelve a pedir el bloque.
  clearReadError() {
    return this.libav.ff_block_reader_dev_send(this.device, 0, new Uint8Array(0)).catch(() => {});
  }

  async readBlock(pos, len) {
    try {
      const first = Math.floor(pos / this.chunk);
      const last = Math.floor((Math.min(this.size, pos + Math.max(len, 1)) - 1) / this.chunk);
      this.trimBlocks(first);
      const needed = Array.from({ length: last - first + 1 }, (_, k) => this.block(first + k));
      // Primero lo que el demuxer necesita YA (sin repartir la red con la lectura anticipada); después se
      // adelantan los siguientes, pocos a la vez: llegan en orden y el próximo casi siempre ya está.
      const parts = await Promise.all(needed);
      this.prefetch(last);
      const all = parts.length === 1 ? parts[0] : new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
      if (parts.length > 1) parts.reduce((o, p) => (all.set(p, o), o + p.length), 0);
      await this.libav.ff_block_reader_dev_send(this.device, pos, all.subarray(pos - first * this.chunk));
    } catch (err) {
      if (!this.destroyed) await this.libav.ff_block_reader_dev_send(this.device, pos, null, { error: err }).catch(() => {});
    }
  }

  // ---------- Inicio ----------

  async init() {
    this.onStatus('Cargando…');
    this.initializing = true; // sin descartar bloques ni leer mucho por adelantado hasta reproducir
    const libavP = getLibav();
    // Sin consulta previa de 1 byte: el primer bloque ya trae el tamaño total (Content-Range) y queda
    // guardado como bloque 0. Se pide mientras carga el motor (en paralelo).
    const first = (url) =>
      fetch(url, { headers: { Range: `bytes=0-${this.chunk - 1}` }, signal: this.abort.signal }).then(async (res) => {
        if (res.status !== 206 && res.status !== 200) throw new Error(`HTTP ${res.status}`);
        const size = Number(res.headers.get('content-range')?.split('/')[1]) || (res.status === 200 ? Number(res.headers.get('content-length')) : 0);
        return { size, data: new Uint8Array(await res.arrayBuffer()) };
      });
    let head = await first(this.url).catch(() => null);
    if (!head?.size && this.proxyUrl) {
      this.url = this.proxyUrl; // el CDN no deja leer el video desde la web (CORS o http): proxy de la API
      this.proxyUrl = null;
      this.chunk = PROXY_CHUNK; // aún no hay bloques pedidos: se puede cambiar el tamaño
      this.readAhead = PROXY_READ_AHEAD;
      head = await first(this.url);
    }
    if (!head?.size) throw new Error('No se pudo leer el video');
    this.size = head.size;
    const block0 = head.data.length > this.chunk ? head.data.subarray(0, this.chunk) : head.data;
    this.blocks.set(0, { p: Promise.resolve(block0), ctrl: new AbortController() });
    // El índice (Cues) de un MKV suele ir al final y el demuxer lo lee al abrir: se pide ya, en paralelo,
    // en vez de esperar a que lo pida (ahorra una ida y vuelta entera al arrancar)
    const lastBlock = (this.lastBlock = Math.floor((this.size - 1) / this.chunk));
    if (lastBlock > 1) this.block(lastBlock).catch(() => {});
    this.block(1).catch(() => {});
    const libav = (this.libav = await libavP);

    this.device = `in${++deviceSeq}.mkv`;
    readers.set(this.device, (pos, len) => this.readBlock(pos, len));
    await libav.mkblockreaderdev(this.device, this.size);
    // Análisis corto al abrir (1 MB / 1 s en vez de 5 MB / 5 s): un MKV ya trae sus pistas en el encabezado,
    // así no hay que bajar varios MB antes de mostrar nada
    let opts = 0;
    try {
      opts = await libav.av_dict_set_js(opts, 'probesize', '1000000', 0);
      opts = await libav.av_dict_set_js(opts, 'analyzeduration', '1000000', 0);
    } catch {
      opts = 0;
    }
    const [fmt, streams] = await libav.ff_init_demuxer_file(this.device, opts ? { open_input_options: opts } : undefined);
    this.fmt = fmt;
    this.pkt = await libav.av_packet_alloc();

    await this.setupVideo(streams.find((s) => s.codec_type === libav.AVMEDIA_TYPE_VIDEO));
    await this.loadAudioTracks(streams.filter((s) => s.codec_type === libav.AVMEDIA_TYPE_AUDIO));
    // La pista elegida antes (mismo idioma y nombre) o la primera (español); si una no se puede decodificar
    // aquí, la siguiente. Sin ninguna, el error sube (la app usa el <video> del navegador)
    const want = this.preferAudio;
    const order = want
      ? [...this.audioTracks].sort((a, b) => audioMatch(b, want) - audioMatch(a, want))
      : this.audioTracks;
    let audioErr = null;
    for (const t of order) {
      try {
        await this.useAudioTrack(t);
        audioErr = null;
        break;
      } catch (err) {
        audioErr ||= err;
      }
    }
    if (audioErr) throw audioErr;
    await this.loadSubtitleTracks(streams.filter((s) => s.codec_type === libav.AVMEDIA_TYPE_SUBTITLE));
    this.bindVideo();
    this.initializing = false;
    this.pumping = this.pump().catch((err) => {
      if (!this.destroyed) this.onError(err);
    });
  }

  // ---------- Video: MKV → MP4 fragmentado → Media Source ----------

  async setupVideo(vs) {
    const libav = this.libav;
    if (!vs) throw new Error('El archivo no tiene video');
    const codec = await libav.avcodec_get_name(vs.codec_id);
    const exLen = await libav.AVCodecParameters_extradata_size(vs.codecpar);
    const extradata = exLen ? await libav.copyout_u8(await libav.AVCodecParameters_extradata(vs.codecpar), exLen) : new Uint8Array();
    const width = await libav.AVCodecParameters_width(vs.codecpar);
    const height = await libav.AVCodecParameters_height(vs.codecpar);

    let entry, configBox, mime, config = extradata;
    if (codec === 'h264') [entry, configBox, mime] = ['avc1', 'avcC', avcCodec(extradata)];
    else if (codec === 'hevc') [entry, configBox, mime] = ['hvc1', 'hvcC', hevcCodec(extradata)];
    else if (codec === 'av1') {
      if (!(config[0] & 0x80)) config = new Uint8Array([0x81, 0x08, 0x0c, 0x00, ...extradata]);
      [entry, configBox, mime] = ['av01', 'av1C', av1Codec(config)];
    } else throw new Error(`Video ${codec} no soportado`);

    const Source = MS();
    const type = `video/mp4; codecs="${mime}"`;
    if (!Source.isTypeSupported(type)) throw new Error(`Este dispositivo no reproduce video ${codec.toUpperCase()}`);

    this.vs = vs;
    this.vtb = vs.time_base_num / vs.time_base_den;
    this.timescale = Math.round(vs.time_base_den / vs.time_base_num);
    this.videoInfo = { codec, width, height };

    this.ms = new Source();
    this.video.disableRemotePlayback = true; // necesario para ManagedMediaSource
    this.objectUrl = URL.createObjectURL(this.ms);
    this.video.src = this.objectUrl;
    await new Promise((ok) => this.ms.addEventListener('sourceopen', ok, { once: true }));
    this.sb = this.ms.addSourceBuffer(type);
    this.sb.addEventListener('updateend', () => {
      this.flushAppends();
      this.maybeRelease();
    });
    this.sb.addEventListener('error', () => this.onError(new Error('El navegador rechazó el video')));
    const dur = ts(await libav.AVFormatContext_duration(this.fmt), await libav.AVFormatContext_durationhi(this.fmt));
    if (dur > 0) this.ms.duration = dur / 1e6;
    this.append(initSegment({ entry, configBox, config, width, height, timescale: this.timescale }));
  }

  append(data) {
    this.appendQueue.push(data);
    this.flushAppends();
  }

  flushAppends() {
    if (!this.sb || this.sb.updating || this.ms.readyState !== 'open') return;
    // Libera lo que quedó muy atrás para no agotar la memoria (importante en celulares y TVs)
    const t = this.video.currentTime;
    const b = this.sb.buffered;
    if (b.length && b.start(0) < t - BEHIND - 10) {
      this.sb.remove(0, t - BEHIND);
      return;
    }
    const next = this.appendQueue.shift();
    if (!next) {
      if (this.eof && this.ms.readyState === 'open') this.ms.endOfStream();
      return;
    }
    if (next.remove) return this.sb.remove(...next.remove);
    try {
      this.sb.appendBuffer(next);
    } catch (err) {
      if (err.name !== 'QuotaExceededError') return this.onError(err);
      this.appendQueue.unshift(next); // se reintenta cuando se libere espacio
      setTimeout(() => this.flushAppends(), 1000);
    }
  }

  videoAhead() {
    const t = this.video.currentTime;
    const b = this.sb.buffered;
    for (let i = 0; i < b.length; i++) if (b.start(i) <= t + 0.5 && b.end(i) > t) return b.end(i) - t;
    return 0;
  }

  // Un grupo (keyframe → keyframe) se convierte en un fragmento MP4. Se escribe cuando ya se
  // conoce el inicio del grupo siguiente, así las duraciones encajan sin huecos (los huecos
  // provocan micro pausas).
  writeGop(gop, nextStart) {
    if (!gop?.length) return;
    const dts = gop.map((p) => p.pts).sort((a, b) => a - b); // MKV no guarda DTS: se reconstruye
    const avg = dts.length > 1 ? (dts.at(-1) - dts[0]) / (dts.length - 1) : 40;
    const end = nextStart ?? dts.at(-1) + avg;
    const samples = gop.map((p, i) => ({
      data: p.data,
      key: p.key,
      duration: Math.max(1, Math.round((i + 1 < dts.length ? dts[i + 1] : end) - dts[i])),
      cts: p.pts - dts[i],
    }));
    this.append(mediaSegment(this.seq++, Math.max(0, dts[0]), samples));
  }

  // nextKey: pts del keyframe que abre el grupo siguiente (si se conoce)
  closeGop(nextKey) {
    if (!this.gop.length) return;
    const done = this.gop.slice(this.gopWritten); // lo ya escrito por partes no se repite
    this.gop = [];
    this.gopWritten = 0;
    if (!done.length) return;
    const start = Math.min(...done.map((p) => p.pts));
    if (this.pendingGop) this.writeGop(this.pendingGop, start);
    this.pendingGop = null;
    // Poco búfer (al empezar o tras un salto): se escribe ya, para mostrar imagen cuanto antes.
    // Búfer holgado: se espera al grupo siguiente para que las duraciones encajen exactas.
    if (nextKey !== undefined && this.videoAhead() < 10) this.writeGop(done, nextKey);
    else this.pendingGop = done;
  }

  // Con poco búfer no se espera al keyframe siguiente (en algunas películas los grupos duran 10 s o más):
  // se escribe ya la parte del grupo que está completa, es decir, el tramo tras el cual todo lo leído tiene
  // un tiempo mayor (los cuadros B llegan desordenados; se dejan REORDER paquetes de margen).
  flushPartialGop() {
    const g = this.gop;
    const from = this.gopWritten;
    if (g.length - from < PARTIAL_MIN + REORDER || this.videoAhead() >= 10) return;
    // Encima de video ya cargado (salto dentro del búfer) se escribe el grupo entero: un trozo sin keyframe
    // haría al navegador borrar lo que sigue hasta el próximo keyframe
    const at = g[from].pts * this.vtb;
    const b = this.sb.buffered;
    if (!(at >= this.rewriteFrom)) for (let i = 0; i < b.length; i++) if (b.start(i) <= at + 0.05 && b.end(i) > at) return;
    const sufMin = new Array(g.length + 1).fill(Infinity);
    for (let i = g.length - 1; i >= from; i--) sufMin[i] = Math.min(g[i].pts, sufMin[i + 1]);
    let max = -Infinity;
    let cut = from;
    for (let i = from; i < g.length - REORDER; i++) {
      max = Math.max(max, g[i].pts);
      if (max < sufMin[i + 1]) cut = i + 1;
    }
    if (cut - from < PARTIAL_MIN) return;
    // El grupo anterior va primero (un salto hacia atrás en el tiempo haría al navegador descartar este tramo)
    if (this.pendingGop) {
      this.writeGop(this.pendingGop, sufMin[from]);
      this.pendingGop = null;
    }
    this.writeGop(g.slice(from, cut), sufMin[cut]);
    this.gopWritten = cut;
  }

  // Tras un salto, el video empieza en el keyframe anterior al punto pedido (como hacen muchos reproductores):
  // para mostrar el punto exacto habría que bajar y decodificar todo el tramo entre ambos (hasta 10 s de video
  // en algunas películas) solo para descartarlo. Lo primero que se ve es un poco antes de lo pedido.
  snapToKey(k) {
    const target = this.snapFrom;
    this.snapFrom = undefined;
    // Se vuelve a leer desde aquí: el video que ya estaba cargado desde este keyframe se borra (se reemplaza
    // igual), así lo nuevo se escribe por partes sin esperar el grupo entero
    const b = this.sb.buffered;
    for (let i = 0; i < b.length; i++) {
      if (b.start(i) <= k + 0.05 && b.end(i) > k) {
        this.appendQueue.push({ remove: [k, b.end(i)] });
        this.rewriteFrom = k;
      }
    }
    if (!(target - k > 0.3 && target - k < SNAP_MAX) || Math.abs(this.video.currentTime - target) > 0.5) return;
    this.audioFrom = k - 0.3;
    this.audioUntil = k;
    this.audioQueued = k;
    this.snapping = true; // este cambio de posición no es un salto nuevo
    this.video.currentTime = k;
  }

  addVideoPacket(p) {
    const pts = ts(p.pts, p.ptshi) ?? ts(p.dts, p.dtshi);
    if (pts === null) return;
    const key = Boolean(p.flags & this.libav.AV_PKT_FLAG_KEY);
    if (key && this.snapFrom !== undefined) this.snapToKey(pts * this.vtb);
    if (key) this.closeGop(pts);
    if (!key && !this.gop.length) return; // tras un salto, se espera al primer keyframe
    this.gop.push({ data: p.data, pts, key });
  }

  // ---------- Audio ----------

  // ---------- Subtítulos (texto: SRT, ASS/SSA, WebVTT) ----------

  async loadSubtitleTracks(streams) {
    const libav = this.libav;
    const list = [];
    for (const s of streams) {
      const codec = await libav.avcodec_get_name(s.codec_id);
      if (!['subrip', 'srt', 'ass', 'ssa', 'webvtt', 'text', 'mov_text'].includes(codec)) continue; // PGS/VobSub son imágenes
      const tags = {};
      const dict = await libav.AVStream_metadata(s.ptr);
      for (let e = await libav.av_dict_iterate(dict, 0); e; e = await libav.av_dict_iterate(dict, e)) {
        tags[(await libav.AVDictionaryEntry_key(e)).toLowerCase()] = await libav.AVDictionaryEntry_value(e);
      }
      const lang = tags.language || '';
      const forced = /forz|forced/i.test(tags.title || '');
      list.push({
        index: s.index, codec, lang, forced,
        label: tags.title && !/^(track|sub)\s*\d*$/i.test(tags.title) ? tags.title : LANG_NAMES[lang.toLowerCase()] || lang.toUpperCase() || 'Subtítulos',
        tb: s.time_base_num / s.time_base_den,
        cues: [], // { start, end, text } ordenados por inicio
        seen: new Set(),
      });
    }
    this.subtitleTracks = list;
    this.subtitle = null;
    // Como Netflix: si el audio no está en español, se activan solos los subtítulos en español
    const audioSpanish = !this.as || SPANISH.test(this.as.lang);
    const saved = (() => { try { return localStorage.getItem('subs'); } catch { return null; } })();
    if (saved === 'off') return;
    const es = list.filter((t) => SPANISH.test(t.lang));
    const pick = saved && saved !== 'auto' ? list.find((t) => t.lang === saved) : !audioSpanish ? es.find((t) => !t.forced) || es[0] : es.find((t) => t.forced);
    if (pick) this.subtitle = pick;
  }

  addSubtitlePacket(sub, p) {
    const pts = ts(p.pts, p.ptshi);
    if (pts === null || !p.data?.length) return;
    const start = pts * sub.tb;
    const dur = ts(p.duration ?? 0, p.durationhi ?? 0) || 0;
    const key = `${Math.round(start * 100)}`;
    if (sub.seen.has(key)) return; // tras un salto se vuelven a leer: no se duplican
    sub.seen.add(key);
    let text = new TextDecoder().decode(p.data);
    if (sub.codec === 'ass' || sub.codec === 'ssa') text = text.split(',').slice(8).join(','); // campos de ASS antes del texto
    text = text
      .replace(/\{[^}]*\}/g, '') // etiquetas de estilo ASS
      .replace(/\\N|\\n/g, '\n')
      .replace(/<[^>]+>/g, '') // etiquetas HTML de SRT
      .trim();
    if (!text) return;
    const cue = { start, end: start + (dur ? dur * sub.tb : 3), text };
    const cues = sub.cues;
    let i = cues.length;
    while (i > 0 && cues[i - 1].start > start) i--;
    cues.splice(i, 0, cue);
  }

  // Elige subtítulos (null = desactivados). Se recuerda la preferencia.
  setSubtitle(index) {
    this.subtitle = this.subtitleTracks.find((t) => t.index === index) || null;
    try {
      localStorage.setItem('subs', this.subtitle ? this.subtitle.lang || 'auto' : 'off');
    } catch { /* sin almacenamiento */ }
  }

  // Texto a mostrar en el instante t
  subtitleAt(t) {
    const cues = this.subtitle?.cues;
    if (!cues?.length) return '';
    let lo = 0;
    let hi = cues.length - 1;
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1;
      if (cues[mid].start <= t) lo = mid;
      else hi = mid - 1;
    }
    const out = [];
    for (let i = lo; i >= 0 && i > lo - 4; i--) if (cues[i].start <= t && cues[i].end > t) out.unshift(cues[i].text);
    return out.join('\n');
  }

  async loadAudioTracks(streams) {
    const libav = this.libav;
    const list = [];
    for (const s of streams) {
      const codec = await libav.avcodec_get_name(s.codec_id);
      if (!RAW_FORMAT[codec] && !WEBCODECS_AUDIO[codec]) continue;
      const channels = await libav.AVCodecParameters_ch_layout_nb_channels(s.codecpar);
      const sampleRate = await libav.AVCodecParameters_sample_rate(s.codecpar);
      const tags = {};
      const dict = await libav.AVStream_metadata(s.ptr);
      for (let e = await libav.av_dict_iterate(dict, 0); e; e = await libav.av_dict_iterate(dict, e)) {
        tags[(await libav.AVDictionaryEntry_key(e)).toLowerCase()] = await libav.AVDictionaryEntry_value(e);
      }
      list.push({ stream: s, index: s.index, codec, channels, sampleRate, lang: tags.language || '', title: tags.title || '' });
    }
    // Español primero; dentro del mismo idioma, estéreo primero (más liviano de decodificar)
    list.sort((a, b) => audioScore(b) - audioScore(a) || a.channels - b.channels);
    list.forEach((t) => (t.label = trackLabel(t, list)));
    this.audioTracks = list;
  }

  // Cambia de pista (idioma). Se vuelve a leer desde el punto actual; el video ya cargado se conserva.
  async setAudioTrack(index) {
    const track = this.audioTracks.find((t) => t.index === index);
    if (!track || track === this.as) return;
    await this.useAudioTrack(track);
    this.stopAll();
    this.generation++;
    this.buffers = [];
    this.seekTo = this.video.currentTime;
  }

  async useAudioTrack(track) {
    this.atb = track.stream.time_base_num / track.stream.time_base_den;
    this.ctx = sharedCtx ??= new AudioContext({ latencyHint: 'playback' });
    if (!this.gain) {
      this.gain = this.ctx.createGain();
      this.gain.connect(this.ctx.destination);
      this.applyVolume();
    }
    let raw = RAW_FORMAT[track.codec] || null;
    let cfg = null;
    if (!raw) {
      const exLen = await this.libav.AVCodecParameters_extradata_size(track.stream.codecpar);
      const description = exLen ? await this.libav.copyout_u8(await this.libav.AVCodecParameters_extradata(track.stream.codecpar), exLen) : undefined;
      cfg = { codec: WEBCODECS_AUDIO[track.codec], sampleRate: track.sampleRate, numberOfChannels: track.channels, ...(description ? { description } : {}) };
      const ok = typeof AudioDecoder !== 'undefined' && (await AudioDecoder.isConfigSupported(cfg).catch(() => ({}))).supported;
      if (!ok) {
        // Sin WebCodecs para este audio: ffmpeg.wasm (al AAC se le pone su cabecera ADTS por paquete)
        if (!RAW_FALLBACK[track.codec] || (track.codec === 'aac' && !description)) throw new Error(`Audio ${track.codec} no soportado`);
        raw = RAW_FALLBACK[track.codec];
        track.adts = track.codec === 'aac' ? adtsHeaderMaker(description) : null;
        cfg = null;
      }
    }
    track.raw = raw;
    if (raw) {
      if (!this.ff) {
        this.onStatus('Preparando audio (solo la primera vez)…');
        this.ff = await getFFmpeg((p) => this.onStatus(`Preparando audio (solo la primera vez)… ${Math.round(p * 100)}%`));
        this.onStatus('Cargando…');
      }
      this.wcConfig = null;
    } else {
      this.wcConfig = cfg;
    }
    this.as = track;
    this.audioBatch = [];
  }

  async decodeAudio(packets, gen, track) {
    const start = ts(packets[0].pts, packets[0].ptshi) * this.atb;
    const rate = this.ctx.sampleRate;
    let left, right, srcRate = rate;
    if (track.raw) {
      const parts = track.adts ? packets.flatMap((p) => [track.adts(p.data.length), p.data]) : packets.map((p) => p.data);
      const bytes = new Uint8Array(parts.reduce((n, d) => n + d.length, 0));
      parts.reduce((o, d) => (bytes.set(d, o), o + d.length), 0);
      const pcm = await decodeRaw(track.raw, bytes, rate, () => this.destroyed || gen !== this.generation || track !== this.as);
      if (!pcm) return; // descartado: era de antes de un salto o de otra pista
      const frames = pcm.length / 2;
      left = new Float32Array(frames);
      right = new Float32Array(frames);
      for (let i = 0; i < frames; i++) {
        left[i] = pcm[2 * i];
        right[i] = pcm[2 * i + 1];
      }
    } else {
      [left, right] = await this.webcodecsDecode(packets);
      srcRate = track.sampleRate;
    }
    if (this.destroyed || gen !== this.generation || track !== this.as || !left.length) return;
    const buffer = this.ctx.createBuffer(2, left.length, srcRate);
    buffer.copyToChannel(left, 0);
    buffer.copyToChannel(right, 1);
    const entry = { start, end: start + buffer.duration, buffer };
    this.buffers.push(entry);
    this.buffers.sort((a, b) => a.start - b.start);
    this.audioUntil = Math.max(this.audioUntil, entry.end);
    const now = this.video.currentTime;
    this.buffers = this.buffers.filter((b) => b.end > now - BEHIND); // como el video: retroceder es instantáneo
    if (this.isPlaying() && this.anchor) this.schedule(entry);
    this.onReady?.();
    this.maybeRelease();
  }

  async webcodecsDecode(packets) {
    const chunks = [];
    const dec = new AudioDecoder({
      output: (data) => {
        const n = data.numberOfFrames;
        const planes = [];
        for (let c = 0; c < Math.min(data.numberOfChannels, 2); c++) {
          const arr = new Float32Array(n);
          data.copyTo(arr, { planeIndex: c, format: 'f32-planar' });
          planes.push(arr);
        }
        chunks.push(planes.length === 1 ? [planes[0], planes[0]] : planes);
        data.close();
      },
      error: () => {},
    });
    dec.configure(this.wcConfig);
    for (const p of packets) {
      dec.decode(new EncodedAudioChunk({ type: 'key', timestamp: Math.round(ts(p.pts, p.ptshi) * this.atb * 1e6), data: p.data }));
    }
    await dec.flush();
    dec.close();
    const total = chunks.reduce((n, c) => n + c[0].length, 0);
    const L = new Float32Array(total);
    const R = new Float32Array(total);
    chunks.reduce((o, [l, r]) => (L.set(l, o), R.set(r, o), o + l.length), 0);
    return [L, R];
  }

  // ---------- Bucle principal: lee el MKV y reparte video y audio ----------

  async pump() {
    const libav = this.libav;
    let gen = this.generation;
    while (!this.destroyed) {
      if (this.seekTo !== undefined) {
        const target = this.seekTo;
        this.seekTo = undefined;
        gen = this.generation;
        this.gop = [];
        this.gopWritten = 0;
        this.pendingGop = null;
        this.audioBatch = [];
        this.appendQueue = this.appendQueue.slice(0, 0);
        this.eof = false;
        const t = Math.max(0, Math.floor(target / this.vtb));
        try {
          await libav.av_seek_frame(this.fmt, this.vs.index, t % 4294967296, Math.floor(t / 4294967296), libav.AVSEEK_FLAG_BACKWARD);
        } catch (err) {
          // Cortado por otro salto: se atiende ese. Si fue la red, se reintenta este salto (con tope).
          if (this.destroyed) return;
          await this.clearReadError();
          if (this.seekTo === undefined && gen === this.generation) {
            if (++this.readErrors > 3) throw err;
            await sleep(500);
            this.seekTo = target;
          }
          continue;
        }
        this.rewriteFrom = undefined;
        this.snapFrom = target; // el primer keyframe decide dónde empieza de verdad (ver addVideoPacket)
        this.audioUntil = target;
        this.audioQueued = target;
        this.audioFrom = target - 0.3; // el audio anterior al punto elegido no se decodifica
        this.fastBatch = true; // primeros trozos de audio cortos: suena antes
        this.batchStep = 0;
        if (gen !== this.generation) continue; // llegó otro salto mientras tanto: solo cuenta el último
      }
      const t = this.video.currentTime;
      // Audio ya enviado a decodificar (aunque no haya terminado): evita leer de más mientras decodifica
      const audioFull = !this.as || this.audioQueued - t > (this.preloadLimit ?? AUDIO_AHEAD);
      const videoFull = this.videoAhead() > (this.preloadLimit ?? VIDEO_AHEAD);
      if (this.eof || (videoFull && audioFull) || this.appendQueue.length > 4 || this.decoding > 2) {
        // Espera corta en pasos de 20 ms: un salto se atiende al instante
        for (let i = 0; i < 10 && this.seekTo === undefined && !this.destroyed; i++) await sleep(20);
        continue;
      }
      let res, packets;
      try {
        // Con poco búfer, lecturas cortas: la imagen llega al navegador en cuanto se baja, sin juntar 1 MB
        const limit = this.videoAhead() < LOW_BUFFER ? 256 * 1024 : 1024 * 1024;
        [res, packets] = await libav.ff_read_frame_multi(this.fmt, this.pkt, { limit });
        this.readErrors = 0;
      } catch (err) {
        // Un salto corta la descarga que el demuxer esperaba: no es un fallo, se sigue en el punto nuevo.
        // Un error de red (ya reintentado en range) se vuelve a intentar unas veces antes de rendirse.
        if (this.destroyed) return;
        await this.clearReadError();
        const bySeek = err?.name === 'AbortError' || this.seekTo !== undefined || gen !== this.generation;
        if (!bySeek && ++this.readErrors > 3) throw err;
        if (!bySeek) await sleep(1000);
        continue;
      }
      if (this.destroyed) return;
      if (gen !== this.generation) continue;

      for (const p of packets[this.vs.index] || []) this.addVideoPacket(p);
      this.flushPartialGop();
      // Subtítulos: vienen en el mismo archivo; se guardan todas las pistas (cambiar es instantáneo)
      for (const sub of this.subtitleTracks) for (const p of packets[sub.index] || []) this.addSubtitlePacket(sub, p);
      if (this.as) {
        const track = this.as;
        for (const p of packets[track.index] || []) {
          const pts = ts(p.pts, p.ptshi);
          if (pts !== null && pts * this.atb >= this.audioFrom) this.audioBatch.push(p);
        }
        const b = this.audioBatch;
        const span = b.length ? (ts(b.at(-1).pts, b.at(-1).ptshi) - ts(b[0].pts, b[0].ptshi)) * this.atb : 0;
        // Tras empezar o saltar: tandas de 1, 2, 4 y luego 8 s (el audio no se queda sin datos al principio)
        const target = this.fastBatch ? Math.min(BATCH, 2 ** (this.batchStep || 0)) : BATCH;
        // Si el audio listo se acaba, se decodifica lo que haya (≥ 1 s) sin esperar a juntar la tanda entera
        const low = span >= 1 && !this.decoding && this.audioAhead(t) < AUDIO_LOW;
        if (b.length && (span >= target || low || res === libav.AVERROR_EOF)) {
          if (this.fastBatch) this.batchStep = (this.batchStep || 0) + 1;
          if (target >= BATCH) this.fastBatch = false;
          this.audioBatch = [];
          this.audioQueued = ts(b.at(-1).pts, b.at(-1).ptshi) * this.atb;
          this.decoding++;
          this.decodeAudio(b, gen, track)
            .catch((err) => console.warn('[audio]', err))
            .finally(() => this.decoding--);
        }
      }
      if (res === libav.AVERROR_EOF) {
        this.closeGop();
        this.writeGop(this.pendingGop);
        this.pendingGop = null;
        this.eof = true;
        this.flushAppends();
      } else if (res < 0 && res !== -libav.EAGAIN && res !== libav.EAGAIN && this.seekTo === undefined) {
        await sleep(1000); // error de red: reintentar sin saturar (tras un salto se sigue al instante)
      }
    }
  }

  // ---------- Sincronización del audio con el video ----------

  // Reproduciendo de verdad: ni en pausa, ni saltando, ni esperando datos
  isPlaying() {
    const v = this.video;
    return !v.paused && !v.seeking && !this.stalled && v.readyState >= 3;
  }

  setAnchor() {
    this.anchor = { ctx: this.ctx.currentTime + 0.05, video: this.video.currentTime + 0.05 * this.video.playbackRate, rate: this.video.playbackRate };
  }

  schedule(entry) {
    const { ctx, anchor } = this;
    const latency = (ctx.outputLatency || 0) + (ctx.baseLatency || 0); // mucho mayor con Bluetooth
    const when = anchor.ctx + (entry.start - anchor.video) / anchor.rate - latency;
    const now = ctx.currentTime + 0.01;
    const offset = when < now ? (now - when) * anchor.rate : 0;
    if (offset >= entry.buffer.duration) return;
    const src = ctx.createBufferSource();
    src.buffer = entry.buffer;
    src.playbackRate.value = anchor.rate;
    src.connect(this.gain);
    src.start(Math.max(when, now), offset);
    src.onended = () => this.sources.delete(src);
    this.sources.add(src);
  }

  stopAll() {
    for (const s of this.sources) {
      try {
        s.stop();
      } catch {
        /* ya terminó */
      }
    }
    this.sources.clear();
    this.anchor = null;
  }

  resync() {
    if (!this.ctx) return;
    this.stopAll();
    this.driftHits = 0;
    if (!this.isPlaying()) return;
    this.ctx.resume();
    this.setAnchor();
    for (const b of this.buffers) if (b.end > this.video.currentTime) this.schedule(b);
  }

  hasAudioAt(t) {
    return !this.as || this.buffers.some((b) => b.start <= t + 0.1 && b.end > t);
  }

  // Volumen propio: el <video> no tiene audio (lo pone Web Audio)
  setVolume(v) {
    this.volume = Math.min(1, Math.max(0, v));
    this.applyVolume();
  }

  setMuted(m) {
    this.muted = m;
    this.applyVolume();
  }

  applyVolume() {
    if (this.gain) this.gain.gain.setTargetAtTime(this.muted ? 0 : this.volume, this.ctx.currentTime, 0.02);
  }

  // Salta huecos pequeños del búfer (evitan que el video se quede trabado)
  jumpGap() {
    const v = this.video;
    if (v.paused || v.seeking || v.readyState >= 3) return;
    const t = v.currentTime;
    const b = this.sb.buffered;
    for (let i = 0; i < b.length; i++) {
      if (b.start(i) > t && b.start(i) - t < 1) {
        v.currentTime = b.start(i) + 0.01;
        return;
      }
    }
  }

  // Segundos de audio decodificado continuos desde t
  audioAhead(t) {
    if (!this.as) return Infinity;
    let end = t;
    for (const b of this.buffers) if (b.start <= end + 0.1 && b.end > end) end = b.end;
    return end - t;
  }

  // ¿Hay al menos "need" segundos listos de video y audio desde la posición actual?
  readyFor(need) {
    const t = this.video.currentTime;
    const dur = this.video.duration;
    const left = Number.isFinite(dur) ? Math.max(0.5, dur - t - 0.2) : need;
    const n = Math.min(need, left); // cerca del final no se exige más de lo que queda
    return this.videoAhead() >= n && this.audioAhead(t) >= Math.min(n, 1.5);
  }

  // Colchón según la red: si apenas alcanza para este video, conviene esperar unos segundos más al empezar
  // que trabarse a los pocos segundos (la velocidad se mide con los primeros bloques)
  cushionFor(min) {
    const dur = this.video.duration;
    const kbps = sessionKbps || speedKbps;
    if (!Number.isFinite(dur) || !dur || !this.size) return min;
    if (!kbps) return Math.max(min, 2); // red aún sin medir: un poco de margen
    const ratio = kbps / ((this.size * 8) / dur / 1000);
    const need = ratio >= 2 ? 1 : ratio >= 1.5 ? 2 : ratio >= 1.25 ? 3 : ratio >= 1 ? 5 : Math.min(15, 5 + 30 * (1 - ratio));
    return Math.max(min, need);
  }

  // Espera a tener "need" segundos listos (para el primer play; sin "need", según la red)
  ready(need) {
    return new Promise((ok) => {
      const check = () => (this.destroyed || this.readyFor(need ?? this.cushionFor(START_CUSHION)) ? ok() : setTimeout(check, 100));
      check();
    });
  }

  // Sin datos suficientes: pausa propia hasta tener un colchón, y sigue de corrido
  // (evita el "reproduce medio segundo, se traba, reproduce medio segundo…")
  hold(cushion) {
    if (this.autoPaused || this.video.paused) return;
    this.autoPaused = true;
    this.cushion = cushion;
    this.holdTicks = 0;
    this.stopAll();
    this.video.pause();
    this.onBuffering(true);
  }

  // Reanuda en cuanto hay colchón suficiente (se llama al llegar video o audio nuevo)
  maybeRelease() {
    if (this.autoPaused && this.readyFor(this.cushion)) this.releaseHold();
  }

  releaseHold() {
    if (!this.autoPaused) return;
    this.autoPaused = false;
    this.onBuffering(false);
    this.video.play().catch(() => {});
  }

  // El usuario pausó durante una recarga: ya no se reanuda solo
  cancelHold() {
    if (!this.autoPaused) return false;
    this.autoPaused = false;
    this.onBuffering(false);
    return true;
  }

  bindVideo() {
    const v = this.video;
    const on = (ev, fn) => {
      v.addEventListener(ev, fn);
      (this.unbind ||= []).push(() => v.removeEventListener(ev, fn));
    };
    on('playing', () => {
      this.stalled = false;
      this.resync();
    });
    on('ratechange', () => this.resync());
    on('play', () => (this.preloadLimit = null)); // empezó a reproducirse: búfer completo
    on('pause', () => this.stopAll());
    // El video se quedó sin datos: el audio se detiene y se espera un colchón antes de seguir
    on('waiting', () => {
      if (v.seeking) return;
      // Aviso falso (hay video y audio de sobra por delante): el navegador sigue solo, no se pausa
      if (this.videoAhead() >= 1 && this.audioAhead(v.currentTime) >= 1) return;
      this.stalled = true;
      this.stopAll();
      this.hold(this.cushionFor(REBUFFER_CUSHION));
      this.onRebuffer?.(); // la app cuenta las recargas para bajar de calidad si la red no alcanza
    });
    on('seeking', () => {
      this.stopAll();
      if (this.snapping) return void (this.snapping = false);
      const t = v.currentTime;
      if (this.videoAhead() > 0 && this.hasAudioAt(t)) return; // ya está cargado: salto instantáneo
      this.generation++;
      this.buffers = [];
      this.seekTo = t;
      // Las descargas en curso son de la posición vieja: se cortan (las terminadas se conservan), así la
      // red queda libre para el punto nuevo y el demuxer no espera a que terminen
      for (const [k, b] of this.blocks) if (!b.done && k !== this.lastBlock) (b.ctrl.abort(), this.blocks.delete(k));
      if (this.autoPaused) this.cushion = 1;
      else if (!v.paused) this.hold(Math.min(2, this.cushionFor(1))); // tras un salto: 1 s (2 si la red va justa)
    });

    this.timer = setInterval(() => {
      this.flushAppends();
      this.jumpGap();

      // Recarga en curso: se reanuda en cuanto hay colchón
      if (this.autoPaused) {
        if (this.readyFor(this.cushion)) return this.releaseHold();
        // Audio perdido de verdad (no es red lenta): hay video, no hay nada decodificándose y el
        // audio no avanzó en 8 s. Solo entonces se vuelve a leer desde aquí.
        const t = v.currentTime;
        const audioProgress = this.audioQueued;
        if (audioProgress !== this.lastAudioProgress) {
          this.lastAudioProgress = audioProgress;
          this.holdTicks = 0;
        } else if (++this.holdTicks >= 16 && this.as && this.videoAhead() >= 1 && !this.decoding && !this.hasAudioAt(t)) {
          console.warn('[audio] el audio no llega: se vuelve a leer desde', t.toFixed(1));
          this.holdTicks = 0;
          this.generation++;
          this.buffers = [];
          this.seekTo = t;
        }
        return;
      }
      if (v.paused || v.seeking) return;

      // Se acabó el audio (o el video) cargado: se espera un colchón antes de seguir (no se ve mudo)
      if (this.as && !this.hasAudioAt(v.currentTime) && v.readyState >= 3) {
        const starved = this.videoAhead() < 1; // también falta video: es la red
        this.hold(starved ? REBUFFER_CUSHION : 1);
        if (starved) this.onRebuffer?.(); // cuenta para bajar de calidad si la red no alcanza
        return;
      }

      // El sistema suspendió el audio (llamada, otra app, ahorro de energía): se reactiva
      if (this.ctx && this.ctx.state !== 'running') {
        this.ctx.resume().then(() => this.resync()).catch(() => {});
        if (++this.suspendedTicks === 4) this.onNeedsGesture(); // no se pudo: hace falta un toque
        return;
      }
      this.suspendedTicks = 0;

      if (!this.ctx || !this.anchor || !this.isPlaying()) return;
      const expected = this.anchor.video + (this.ctx.currentTime - this.anchor.ctx) * this.anchor.rate;
      // Solo se corrige si el desfase se repite (evita cortes por una medición aislada)
      if (Math.abs(expected - v.currentTime) > DRIFT) {
        if (++this.driftHits >= 2) this.resync();
      } else this.driftHits = 0;
    }, 500);
  }

  destroy() {
    if (this.destroyed) return;
    this.destroyed = true;
    this.abort.abort();
    clearInterval(this.timer);
    this.unbind?.forEach((f) => f());
    this.stopAll();
    this.gain?.disconnect(); // el AudioContext es compartido: no se cierra
    readers.delete(this.device);
    this.blocks.clear();
    if (this.objectUrl) URL.revokeObjectURL(this.objectUrl);
    if (this.libav && this.fmt) this.libav.avformat_close_input_js(this.fmt).catch(() => {});
    if (this.libav && this.device) this.libav.unlink(this.device).catch(() => {});
  }
}
