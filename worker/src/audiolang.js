// Idioma real del audio de un enlace (07-12, el usuario: «Los diez mandamientos de NoTorrent está en portugués»).
// NoTorrent marca como «latino» videos que no lo son (ese era portugués: «Ela ficará donde está…»), así que de las
// fuentes marcadas «+latino» (health.js) no basta la etiqueta: se escucha el audio UNA vez por video.
//
// Cómo: la lista HLS → 2 trozos (al 35 % y al 65 %) → el audio AAC sacado del .ts (ADTS, sin recomprimir) → Workers AI
// (whisper, el mismo de spapick.js) SIN fijar idioma, que dice qué idioma oyó. Se guarda para siempre por video
// (dirección sin el token y también la final tras la redirección, kv `alang:`): un video no cambia de idioma.
// Consumo: por video, una vez en la vida: 2–3 subpeticiones a su CDN (~1 MB) + 1 llamada a Workers AI (~20 s de audio,
// ~10–15 neuronas de 10.000 diarias) + 1–2 escrituras. Si el enlace de la fuente cambia y el video ya se escuchó: 1
// subpetición (la redirección) + 1 escritura, sin Workers AI. Después, 1 lectura (todas las del play juntas, 1 consulta).

const MODEL = '@cf/openai/whisper-large-v3-turbo';
const UNSURE_MS = 3 * 24 * 3600 * 1000;
const FOREVER = 10 * 365 * 24 * 3600 * 1000;
const busy = new Map();
let lastError = null;
export const audiolangLastError = () => lastError;

// Clave del video: la dirección sin los parámetros de token (cambian en cada pedido, el video no). Los demás
// parámetros se quedan: en algunas fuentes el video va en la consulta (?id=…)
const TOKEN_RE = /^(hdnts|hdntl|token|tok|exp|expires|e|st|sig|signature|hash|h|t|ts|time|key|auth|md5|validfrom|validto|ip)$/i;
export function videoKey(url) {
  try {
    const u = new URL(url);
    const keep = [...u.searchParams].filter(([k]) => !TOKEN_RE.test(k)).sort(([a], [b]) => (a < b ? -1 : 1));
    const q = keep.length ? `?${keep.map(([k, v]) => `${k}=${v}`).join('&')}` : '';
    return `alang:${u.host}${u.pathname}${q}`.slice(0, 300);
  } catch {
    return null;
  }
}

// Idiomas ya sabidos de varias direcciones (1 consulta). Devuelve Map(url → 'es' | 'pt' | … | null)
export async function knownLangs(c, urls) {
  const keys = new Map(urls.map((u) => [u, videoKey(u)]).filter(([, k]) => k));
  if (!keys.size) return new Map();
  const got = await c.cache.getMany([...new Set(keys.values())]).catch(() => new Map());
  const out = new Map();
  for (const [u, k] of keys) out.set(u, got.get(k)?.value?.lang ?? null);
  return out;
}

const okLang = (lang) => !lang || lang === 'es';

// Saca el audio AAC (ADTS) de un trozo MPEG-TS: PAT → PMT → la pista de tipo 0x0F, sin las cabeceras PES
export function tsToAdts(buf) {
  const b = buf instanceof Uint8Array ? buf : new Uint8Array(buf);
  let pmtPid = -1;
  let aPid = -1;
  const parts = [];
  let size = 0;
  for (let i = 0; i + 188 <= b.length; i += 188) {
    if (b[i] !== 0x47) {
      // Desfasado: buscar la próxima sincronización
      const n = b.indexOf(0x47, i + 1);
      if (n < 0) break;
      i = n - 188;
      continue;
    }
    const pusi = b[i + 1] & 0x40;
    const pid = ((b[i + 1] & 0x1f) << 8) | b[i + 2];
    const afc = (b[i + 3] >> 4) & 3;
    let p = i + 4;
    if (afc === 2) continue;
    if (afc === 3) p += 1 + b[p];
    if (p >= i + 188) continue;
    if (pid === 0 && pmtPid < 0) {
      if (pusi) p += 1 + b[p];
      // PAT: la primera entrada con programa ≠ 0
      const end = Math.min(i + 188, p + 3 + (((b[p + 1] & 0x0f) << 8) | b[p + 2]) - 4);
      for (let q = p + 8; q + 4 <= end; q += 4) {
        const prog = (b[q] << 8) | b[q + 1];
        if (prog) { pmtPid = ((b[q + 2] & 0x1f) << 8) | b[q + 3]; break; }
      }
      continue;
    }
    if (pid === pmtPid && aPid < 0) {
      if (pusi) p += 1 + b[p];
      const secLen = ((b[p + 1] & 0x0f) << 8) | b[p + 2];
      const end = Math.min(i + 188, p + 3 + secLen - 4);
      let q = p + 12 + (((b[p + 10] & 0x0f) << 8) | b[p + 11]);
      while (q + 5 <= end) {
        const type = b[q];
        const epid = ((b[q + 1] & 0x1f) << 8) | b[q + 2];
        if (type === 0x0f) { aPid = epid; break; }
        q += 5 + (((b[q + 3] & 0x0f) << 8) | b[q + 4]);
      }
      continue;
    }
    if (pid !== aPid || aPid < 0) continue;
    if (pusi) {
      if (b[p] !== 0 || b[p + 1] !== 0 || b[p + 2] !== 1) continue;
      p += 9 + b[p + 8];
    }
    if (p < i + 188) { parts.push(b.subarray(p, i + 188)); size += i + 188 - p; }
  }
  const out = new Uint8Array(size);
  let o = 0;
  for (const x of parts) { out.set(x, o); o += x.length; }
  return out;
}

function toB64(u8) {
  let s = '';
  for (let i = 0; i < u8.length; i += 0x8000) s += String.fromCharCode.apply(null, u8.subarray(i, i + 0x8000));
  return btoa(s);
}

async function getText(url, headers, ms = 6000) {
  const r = await fetch(url, { headers, signal: AbortSignal.timeout(ms) });
  if (!r.ok) throw new Error(`HTTP ${r.status}`);
  return { text: await r.text(), url: r.url || url };
}

// Lo que dice whisper; si no trae el idioma, unas palabras que solo son del portugués
function pickLang(r) {
  const lang = r?.transcription_info?.language;
  const prob = Number(r?.transcription_info?.language_probability ?? 1);
  const text = ` ${String(r?.text || '').toLowerCase()} `;
  if ((text.match(/\S+/g) || []).length < 6) return null; // casi sin voz: no se sabe
  if (lang && prob >= 0.6) return lang;
  const pt = (text.match(/\b(você|não|ficará|obrigad[oa]|também|então|está bem|nós|vocês|muito|aqui está|ele|ela|isso|fazer|agora)\b/g) || []).length;
  const es = (text.match(/\b(usted|ustedes|también|entonces|nosotros|mucho|ahora|hacer|eso|aquí|señor|no sé)\b/g) || []).length;
  if (pt >= 3 && pt > es * 2) return 'pt';
  if (es >= 3 && es > pt * 2) return 'es';
  return null;
}

async function detect(c, url, headers, raw, first) {
  let { text, url: base } = first || (await getText(url, headers));
  if (!/^\s*#EXTM3U/.test(text)) return raw ? { why: 'no es HLS' } : null; // MP4/MKV directo: no se revisa
  if (/#EXT-X-STREAM-INF/.test(text)) {
    // Maestra: la calidad más baja (el audio es el mismo)
    const lines = text.split('\n');
    let best = null;
    for (let i = 0; i < lines.length; i++) {
      const m = /BANDWIDTH=(\d+)/.exec(lines[i]);
      if (m && lines[i + 1] && !lines[i + 1].startsWith('#')) {
        const bw = +m[1];
        if (!best || bw < best.bw) best = { bw, uri: lines[i + 1].trim() };
      }
    }
    if (/#EXT-X-MEDIA:TYPE=AUDIO[^\n]*URI=/.test(text)) return raw ? { why: 'audio aparte' } : null; // no se revisa aquí
    if (!best) return raw ? { why: 'maestra sin calidades' } : null;
    ({ text, url: base } = await getText(new URL(best.uri, base).toString(), headers));
  }
  const segs = text.split('\n').map((l) => l.trim()).filter((l) => l && !l.startsWith('#'));
  if (segs.length < 4 || /#EXT-X-KEY:METHOD=(AES|SAMPLE)/.test(text)) return raw ? { why: `trozos ${segs.length} o cifrado` } : null;
  const picks = [Math.floor(segs.length * 0.35), Math.floor(segs.length * 0.65)];
  const audio = [];
  for (const n of picks) {
    const r = await fetch(new URL(segs[n], base).toString(), { headers, signal: AbortSignal.timeout(10000) });
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    const a = tsToAdts(await r.arrayBuffer());
    if (a.length > 2000) audio.push(a);
  }
  if (!audio.length) return raw ? { why: 'sin audio AAC' } : null;
  const all = new Uint8Array(audio.reduce((n, a) => n + a.length, 0));
  let o = 0;
  for (const a of audio) { all.set(a, o); o += a.length; }
  const r = await c.env.AI.run(MODEL, { audio: toB64(all), task: 'transcribe', vad_filter: true });
  if (raw) return { lang: pickLang(r), info: r?.transcription_info || null, text: String(r?.text || '').slice(0, 400), kb: Math.round(all.length / 1024) };
  return pickLang(r);
}

// Diagnóstico (GET /v1/audiolang?url=…): lo guardado y, con probar=1, lo que oye ahora (sin guardar)
export async function audiolangDiag(c, url, probe) {
  const key = videoKey(url);
  if (!key) return { error: 'url' };
  const prev = await c.cache.get(key).catch(() => null);
  const out = { key, saved: prev?.value ?? null };
  if (probe && c.env.AI) {
    try { out.now = await detect(c, url, undefined, true); } catch (e) { out.now = { error: String(e?.message || e).slice(0, 200) }; }
  }
  return out;
}

// Revisa (y guarda) el idioma de un video. Devuelve 'es', otro código, o null si no se pudo saber
export async function checkLang(c, url, headers) {
  const key = videoKey(url);
  if (!key || !c.env.AI || !/^https?:/i.test(url)) return null;
  const prev = await c.cache.get(key).catch(() => null);
  if (prev) return prev.value?.lang ?? null;
  if (busy.has(key)) return busy.get(key);
  const p = (async () => {
    let lang = null;
    let finalKey = null;
    try {
      // El enlace de la fuente puede ser una redirección con código que cambia (NoTorrent: /redirect?p=…): se
      // guarda también por la dirección final del video; si esa ya se escuchó, no se vuelve a escuchar
      const first = await getText(url, headers || undefined);
      finalKey = videoKey(first.url);
      const known = finalKey && finalKey !== key ? await c.cache.get(finalKey).catch(() => null) : null;
      if (known) {
        lang = known.value?.lang ?? null;
        await c.cache.set(key, { lang, at: Date.now() }, lang ? FOREVER : UNSURE_MS).catch(() => {});
        return lang;
      }
      lang = await detect(c, url, headers || undefined, false, first);
    } catch (e) {
      lastError = `${String(e?.message || e).slice(0, 160)} · ${key}`;
      return null; // falla de red: no se guarda nada, se reintenta en otro play
    }
    const ttl = lang ? FOREVER : UNSURE_MS;
    await c.cache.set(key, { lang, at: Date.now() }, ttl).catch(() => {});
    if (finalKey && finalKey !== key) await c.cache.set(finalKey, { lang, at: Date.now() }, ttl).catch(() => {});
    return lang;
  })().finally(() => busy.delete(key));
  busy.set(key, p);
  return p;
}

// Para el play: quita los enlaces de fuentes «+latino» cuyo audio ya se sabe que no es español, y deja revisando de
// fondo hasta 2 que todavía no se saben (el próximo play ya los filtra)
export async function langFilter(c, list) {
  const doubt = list.filter((s) => s.pool?.latinoOnly && s.stream?.url);
  if (!doubt.length) return list;
  const known = await knownLangs(c, doubt.map((s) => s.stream.url));
  let queued = 0;
  for (const s of doubt) {
    if (known.get(s.stream.url) == null && queued < 2 && !/\.(mp4|mkv|avi|webm)(\?|$)/i.test(s.stream.url)) {
      queued++;
      c.ctx.waitUntil(checkLang(c, s.stream.url, s.stream.behaviorHints?.proxyHeaders?.request).catch(() => {}));
    }
  }
  return list.filter((s) => !s.pool?.latinoOnly || okLang(known.get(s.stream.url)));
}

// ¿Es otra película? (29-12, el usuario: «Fantasía de NoTorrent no corresponde a la película»: era otra del mismo nombre, de
// 100 min; la de Disney dura 124.) De las fuentes «+latino» se compara el largo del video (la suma de su lista HLS) con el de
// la ficha: con menos del 85 % o más del 130 % no se ofrece (caben el PAL y las versiones extendidas). Solo películas; una
// que dure parecido no se nota. El largo queda guardado para siempre por video (kv `vmin:`).
// Consumo: 1–2 lecturas por play con NoTorrent; la 1.ª vez por video, 1–2 subpeticiones a su lista y 1 escritura.
const listMin = (t) => [...t.matchAll(/#EXTINF:([\d.]+)/g)].reduce((n, m) => n + +m[1], 0) / 60;
async function measure(url, headers) {
  let { text, url: base } = await getText(url, headers);
  if (/#EXT-X-STREAM-INF/.test(text)) {
    const u = text.split('\n').map((l) => l.trim()).find((l) => l && !l.startsWith('#'));
    if (!u) return 0;
    ({ text, url: base } = await getText(new URL(u, base).toString(), headers));
  }
  return /#EXT-X-ENDLIST/.test(text) ? Math.round(listMin(text)) : 0;
}
export const sameLength = (min, want) => !min || !want || (min >= want * 0.85 && min <= want * 1.3);

export async function filmFilter(c, type, id, list, waitMs = 1500) {
  const doubt = type === 'movie' ? list.filter((s) => s.pool?.latinoOnly && /^https?:/.test(s.stream?.url || '') && !/\.(mp4|mkv|avi|webm)(\?|$)/i.test(s.stream.url)) : [];
  if (!doubt.length) return list;
  const rt = String((await c.cache.get(`meta:es5:movie:${id}`).catch(() => null))?.value?.runtime || '').toLowerCase();
  const want = Number(/(\d+)\s*h/.exec(rt)?.[1] || 0) * 60 + Number(/(\d+)\s*m/.exec(rt)?.[1] || 0);
  if (want < 40) return list;
  const keyOf = (s) => videoKey(s.stream.url)?.replace('alang:', 'vmin:');
  const known = await c.cache.getMany([...new Set(doubt.map(keyOf).filter(Boolean))]).catch(() => new Map());
  const bad = new Set();
  await Promise.all(doubt.map(async (s, i) => {
    const key = keyOf(s);
    let min = known.get(key)?.value;
    if (min == null && key && i < 3) {
      const job = measure(s.stream.url, s.stream.behaviorHints?.proxyHeaders?.request).then(async (m) => {
        await c.cache.set(key, m, m ? FOREVER : UNSURE_MS).catch(() => {});
        return m;
      }).catch(() => null);
      c.ctx?.waitUntil?.(job);
      min = await Promise.race([job, new Promise((r) => setTimeout(() => r(null), waitMs))]);
    }
    if (!sameLength(min, want)) bad.add(s);
  }));
  return bad.size ? list.filter((s) => !bad.has(s)) : list;
}

export { okLang };
