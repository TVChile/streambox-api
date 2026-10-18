import { getPools } from './accounts.js';
import { checkStream, isDecoyFp } from './health.js';

// ---------- Datos del stream a partir de su texto ----------

function qualityOf(text) {
  if (/2160p|\b4k\b|uhd/i.test(text)) return 2160;
  if (/1440p|\b2k\b/i.test(text)) return 1440;
  if (/1080p|full ?hd|fhd/i.test(text)) return 1080;
  if (/720p|\bhd\b/i.test(text)) return 720;
  if (/480p|\bsd\b/i.test(text)) return 480;
  return 0;
}

const LANGS = { ES: 'es', LAT: 'es', CAST: 'es', EN: 'en', PT: 'pt', FR: 'fr', IT: 'it', DE: 'de', JA: 'ja', KO: 'ko' };

function describe(stream) {
  const text = `${stream.name || ''} ${stream.title || ''} ${stream.description || ''}`;
  return {
    quality: qualityOf(text),
    codec: /\b(h\.?265|hevc|x265)\b/i.test(text) ? 'H265'
      : /\b(h\.?264|avc|x264)\b/i.test(text) ? 'H264'
      : /\bav1\b/i.test(text) ? 'AV1' : null,
    hdr: /dolby ?vision|\bdv\b/i.test(text) ? 'DV'
      : /hdr10\+/i.test(text) ? 'HDR10+'
      : /hdr10/i.test(text) ? 'HDR10'
      : /\bhdr\b/i.test(text) ? 'HDR' : 'SDR',
    languages: [...new Set([...text.matchAll(/\b(ES|LAT|CAST|EN|PT|FR|IT|DE|JA|KO)\b/g)].map((m) => LANGS[m[1]]))],
  };
}

// ---------- Lista de enlaces (una petición a la fuente, cacheada) ----------

async function fetchList(c, type, id) {
  const pools = await getPools(c);
  const path = `/stream/${type}/${encodeURIComponent(id)}.json`;
  const eligible = pools.filter((p) => p.available && p.supports('stream', type, id));
  const perPool = await Promise.allSettled(
    eligible.map(async (pool) => {
      const { data, account } = await pool.request(path);
      return (data.streams || [])
        .filter((s) => s.url) // las apps solo reproducen enlaces HTTP
        .map((stream) => ({ accountId: account.id, stream, info: describe(stream) }));
    }),
  );
  const seen = new Set();
  const list = [];
  for (const r of perPool) {
    if (r.status !== 'fulfilled') continue;
    for (const s of r.value) {
      if (seen.has(s.stream.url)) continue;
      seen.add(s.stream.url);
      list.push(s);
    }
  }
  return list.sort((a, b) => b.info.quality - a.info.quality);
}

// Une la lista guardada con las cuentas vivas de esta petición
async function hydrate(c, list) {
  const pools = await getPools(c);
  const byId = new Map(pools.flatMap((p) => p.accounts.map((a) => [a.id, { account: a, pool: p }])));
  return list.filter((s) => byId.has(s.accountId)).map((s) => ({ ...s, src: byId.get(s.accountId).account, pool: byId.get(s.accountId).pool }));
}

async function listStreams(c, type, id, { refresh = false } = {}) {
  const key = `streams:${type}:${id}`;
  if (!refresh) {
    const cached = await c.cache.get(key);
    if (cached) {
      const list = await hydrate(c, cached.value);
      // Si todos los enlaces son de cuentas en pausa, se piden de nuevo con otra cuenta
      if (!list.length || list.some((s) => s.src.available)) return list;
    }
  }
  const fresh = await fetchList(c, type, id);
  await c.cache.set(key, fresh, fresh.length ? c.cfg.streamCacheTtl : 30000);
  return hydrate(c, fresh);
}

// ---------- Verificación ----------

async function verify(c, s, titleKey, force = false) {
  const check = await checkStream(c, s.stream, { force, titleKey, shouldRun: () => s.src.available });
  if (check.limited) s.src.limit(check.resetAt, check.reason);
  if (!check.skipped) s.check = check;
  return check;
}

// Carga las verificaciones ya guardadas (sin gastar reproducciones)
async function attachChecks(c, list) {
  await Promise.all(
    list.map(async (s) => {
      const cached = await checkStream(c, s.stream, { shouldRun: () => false });
      if (!cached.skipped) s.check = cached;
    }),
  );
}

// Cada verificación cuenta como reproducción: solo los mejores N por addon y solo si no están verificados
function verifyTop(c, list, titleKey) {
  const perPool = new Map();
  const jobs = [];
  for (const s of list) {
    const n = (perPool.get(s.pool) || 0) + 1;
    perPool.set(s.pool, n);
    if (n > c.cfg.maxVerifyPerSource || s.check) continue;
    jobs.push(verify(c, s, titleKey));
  }
  return Promise.all(jobs);
}

const isUsable = (s) => s.src.available && (!s.check || s.check.ok);

async function pick(c, candidates, titleKey) {
  for (const s of candidates) {
    if (!isUsable(s)) continue;
    const fresh = s.check?.ok && Date.now() - s.check.checkedAt < c.cfg.playReuseMs;
    const check = fresh ? s.check : await verify(c, s, titleKey, true);
    if (check.ok && !(await isDecoyFp(c.db, check.fingerprint))) return s;
  }
  return null;
}

// Pista de audio recomendada: español primero; entre varias en español, la marcada por defecto
const SPANISH = /^(spa|es|esp|lat|spa-419|es-419|es-mx|es-la)$/i;
function preferredAudio(tracks) {
  if (!tracks?.length) return null;
  let best = 0;
  let bestScore = -1;
  tracks.forEach((t, i) => {
    const score = (SPANISH.test(t.lang) ? 4 : 0) + (/latino|latam/i.test(t.name || '') ? 2 : 0) + (t.default ? 1 : 0);
    if (score > bestScore) (bestScore = score), (best = i);
  });
  return best;
}

// Primero lo que el dispositivo puede reproducir, sin pasar de su calidad máxima (maxq),
// luego mejor calidad, luego verificado y rápido
// kbps: velocidad medida por el cliente. Se prefiere lo que su red puede reproducir sin trabarse
// (tasa de bits conocida por la verificación, con 25 % de margen).
// uhd: códecs que el dispositivo reproduce fluidos en 4K. Sin eso, nunca se elige 4K (máximo 1080p).
function rank(list, codecs, maxq, kbps, uhd) {
  const supported = codecs?.length ? new Set(codecs.map((x) => x.toUpperCase())) : null;
  const playable = (s) => (!supported ? 1 : !s.info.codec ? 0.5 : supported.has(s.info.codec) ? 1 : 0);
  const uhdOk = new Set((uhd || []).map((x) => x.toUpperCase()));
  const limit = (s) => (s.info.quality > 1080 ? (uhdOk.has(s.info.codec) ? maxq || 2160 : 1080) : maxq || 1080);
  const fits = (s) => (s.info.quality <= limit(s) ? 1 : 0);
  const bitrate = (s) => s.check?.media?.bitrateKbps;
  const flows = (s) => (!kbps || !bitrate(s) || bitrate(s) <= kbps * 0.75 ? 1 : 0);
  return [...list].sort(
    (a, b) =>
      playable(b) - playable(a) ||
      fits(b) - fits(a) ||
      flows(b) - flows(a) ||
      b.info.quality - a.info.quality ||
      Number(Boolean(b.check?.ok)) - Number(Boolean(a.check?.ok)) ||
      (a.check?.latencyMs ?? 1e9) - (b.check?.latencyMs ?? 1e9),
  );
}

// ---------- API pública ----------

// Precarga: responde al instante y verifica en segundo plano (para que el play sea inmediato)
export async function prepareStreams(c, type, id) {
  const list = await listStreams(c, type, id);
  await attachChecks(c, list);
  c.ctx.waitUntil(verifyTop(c, list, `${type}:${id}`).catch(() => {}));
  return {
    available: list.filter(isUsable).length,
    verified: list.filter((s) => s.check?.ok).length,
  };
}

// Elige el mejor enlace que funcione ahora para este dispositivo.
// attempt=N salta los N primeros (la app lo usa si el anterior no se pudo reproducir).
export async function autoPlay(c, type, id, { codecs, maxq, kbps, uhd, attempt = 0 } = {}) {
  const titleKey = `${type}:${id}`;
  // Una ronda por cuenta: si la cuenta usada entra en límite, la siguiente ronda pide los enlaces con otra.
  // Termina en cuanto no queden cuentas disponibles (no se insiste contra cuentas en pausa).
  const pools = await getPools(c);
  const rounds = 1 + pools.reduce((n, p) => n + p.accounts.length, 0);
  for (let round = 0; round < rounds; round++) {
    if (round > 0 && !pools.some((p) => p.available)) break;
    const list = await listStreams(c, type, id, { refresh: round > 0 });
    await attachChecks(c, list);
    const usable = rank(list, codecs, maxq, kbps, uhd).filter(isUsable);
    const chosen = await pick(c, usable.slice(attempt), titleKey);
    if (chosen) {
      const media = chosen.check.media || null;
      return {
        url: chosen.check.finalUrl || chosen.stream.url,
        headers: chosen.stream.behaviorHints?.proxyHeaders?.request || null,
        quality: chosen.info.quality ? `${chosen.info.quality}p` : null,
        codec: media?.video?.codec || chosen.info.codec,
        hdr: chosen.info.hdr,
        languages: chosen.info.languages,
        contentType: chosen.check.contentType || null,
        sizeBytes: chosen.check.size ?? null,
        // Del encabezado del archivo (sin descargas extra): duración, tasa de bits y pistas
        durationSec: media?.durationSec ?? null,
        bitrateKbps: media?.bitrateKbps ?? null,
        video: media?.video ?? null,
        audioTracks: media?.audio ?? [],
        subtitles: media?.subtitles ?? [],
        preferredAudio: preferredAudio(media?.audio),
        attempt,
        remaining: Math.max(0, usable.length - attempt - 1),
        // Las demás opciones, en orden: el cliente cambia al instante (attempt=N) si una falla o si
        // la red no alcanza para su tasa de bits, sin tener que adivinar
        alternatives: usable.slice(attempt + 1).map((s, i) => ({
          attempt: attempt + 1 + i,
          quality: s.info.quality ? `${s.info.quality}p` : null,
          codec: s.check?.media?.video?.codec || s.info.codec,
          bitrateKbps: s.check?.media?.bitrateKbps ?? null,
          verified: Boolean(s.check?.ok),
        })),
      };
    }
    if (attempt > 0) return null; // ya no quedan alternativas
  }
  return null;
}
