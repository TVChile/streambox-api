// ¿Cuál «Spanish» es la latina? (07-12, el usuario con Shrek Tercero: «en NetMirror no es español latino, sino España»)
//
// NetMirror trae a veces DOS pistas «Spanish» (LANGUAGE="spa", nombres «24. Spanish» y «25. Spanish») y nada en la
// lista dice cuál es de España: en Shrek Tercero la 1.ª es de España y en Shrek 2 la 1.ª es la latina. La única forma
// confiable es escucharlas. La primera vez que un equipo abre un título así, manda ~1 min de audio de cada una (AAC
// ADTS, tal cual viene en los trozos); aquí se pasa a texto con Workers AI (whisper, gratis: el mismo binding de
// translate.js) y se cuentan las palabras de España («vosotros», «os», «queréis», «vale», «coche»…) frente a las
// latinas («ustedes», «les», «papás», «carro»…). Lo decidido se guarda PARA SIEMPRE y vale para todos los equipos.
//
// Consumo: GET = 1 lectura de kv (memoria después). POST = una vez en la vida por título (~2–3 min de audio ≈ 100–150
// neuronas de las 10.000 diarias gratis) + 1 escritura. Si no se pudo decidir, se guarda «no se sabe» 7 días.

const MODEL = '@cf/openai/whisper-large-v3-turbo';
const FOREVER = 100 * 365 * 24 * 3600 * 1000;
const UNSURE_MS = 7 * 24 * 3600 * 1000;
const MAX_TRACK_B64 = 1_600_000; // ~1,2 MB de audio por pista como mucho
const busy = new Map(); // misma clave pedida dos veces a la vez: una sola transcripción

// Palabras que solo se dicen así en España (cada aparición suma)
const SPAIN = [
  /\bvosotr[oa]s\b/g, /\bvuestr[oa]s?\b/g, /\bos\b/g,
  /\b(quer|ten|sab|pod|deb|hab|hac|com|vol|cre|le|met|pon|tra)éis\b/g,
  /\b(est|and|jug|mir|esper|habl|vay|teng|pens|necesit|dej|lleg|busc|tom|cuid|sig|tir|calm)áis\b/g,
  /\b(sois|vais|estáis|habéis|queréis|tenéis|sabéis|podéis|decís|venís|oís|veis|seáis)\b/g,
  /\b(venid|id|mirad|escuchad|esperad|callad|corred|tened|dejad)\b/g,
  /\bvale\b/g, /\btío\b/g, /\btía\b/g, /\bcoger\b/g, /\bcoge\b/g, /\bcoche\b/g, /\bordenador\b/g,
  /\bmóvil\b/g, /\bgafas\b/g, /\bchaval/g, /\bguay\b/g, /\bmola\b/g, /\bescopeteados?\b/g, /\bgilipollas\b/g,
  /\bcabr[oó]n/g, /\bjoder\b/g, /\bhostia/g, /\bostras\b/g, /\bvaya tela\b/g, /\bcurro\b/g,
  /\bha sido\b/g, /\bhe visto\b/g, /\bme he\b/g, /\bhemos\b/g, /\bnos hemos\b/g, /\bconducir\b/g,
];
// Palabras que en España casi no se oyen
const LATIN = [
  /\bustedes\b/g, /\bles (presento|digo|dije|pido|juro|prometo|aseguro)\b/g, /\bpap[aá]s\b/g, /\bcarro\b/g,
  /\bestacionar\b/g, /\bcelular\b/g, /\blentes\b/g, /\bcomputadora\b/g, /\bahorita\b/g, /\bplatic/g, /\bórale\b/g,
  /\bchido\b/g, /\bchamac/g, /\bmanejar\b/g, /\bgüey\b/g, /\bwey\b/g, /\bneta\b/g, /\bapúrense\b/g,
  /\b(vengan|miren|escuchen|esperen|cállense|corran|oigan|váyanse|siéntense|adelántense)\b/g,
  /\b(están|tienen|quieren|saben|pueden|van) ustedes\b/g, /\bdurazno\b/g, /\bjugo\b/g,
  /\bnomás\b/g, /\bmalvavisco/g,
];

function count(text, list) {
  let n = 0;
  for (const rx of list) n += (text.match(rx) || []).length;
  return n;
}

export function score(text) {
  const t = ` ${String(text || '').toLowerCase()} `;
  return { spain: count(t, SPAIN), latin: count(t, LATIN), words: t.split(/\s+/).filter(Boolean).length };
}

// Elige la latina entre varias pistas ya puntuadas. Gana la que tiene menos de España (con margen); si empatan,
// la que tiene más latinas. Sin diferencia clara: null («no se sabe»)
export function decide(scores) {
  const ks = Object.keys(scores).filter((k) => scores[k] && scores[k].words >= 30);
  if (ks.length < 2) return null;
  const val = (s) => s.latin * 2 - s.spain * 3;
  ks.sort((a, b) => val(scores[b]) - val(scores[a]));
  const best = scores[ks[0]];
  const next = scores[ks[1]];
  const gap = val(best) - val(next);
  if (gap < 3) return null;
  // La elegida no puede ser claramente de España
  if (best.spain > best.latin + 2) return null;
  return ks[0];
}

const okKey = (k) => typeof k === 'string' && /^[a-z]{2}:[A-Za-z0-9_-]{1,40}$/.test(k);

export async function spapickGet(c, q) {
  const k = q.get('k');
  if (!okKey(k)) return { error: true };
  const e = await c.cache.get(`spapick:${k}`).catch(() => null);
  return { k, known: !!e, lat: e?.value?.lat ?? null };
}

function b64bytes(s) {
  const bin = atob(s);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

async function transcribe(c, b64) {
  const r = await c.env.AI.run(MODEL, { audio: b64, language: 'es', task: 'transcribe', vad_filter: true });
  return String(r?.text || '');
}

// body: { k: "nf:70047102", tracks: { "23": "<base64 AAC>", "24": "<base64 AAC>" } }
export async function spapickPost(c, body) {
  const k = body?.k;
  const tracks = body?.tracks;
  if (!okKey(k) || !tracks || typeof tracks !== 'object') return { ok: false, error: 'bad_request' };
  const ids = Object.keys(tracks).filter((t) => /^[A-Za-z0-9_.-]{1,20}$/.test(t) && typeof tracks[t] === 'string');
  if (ids.length < 2 || ids.length > 4) return { ok: false, error: 'bad_request' };
  if (ids.some((t) => tracks[t].length > MAX_TRACK_B64 || tracks[t].length < 2000)) return { ok: false, error: 'size' };
  const key = `spapick:${k}`;
  const prev = await c.cache.get(key).catch(() => null);
  if (prev?.value?.lat) return { ok: true, k, lat: prev.value.lat, cached: true };
  if (!c.env.AI) return { ok: false, error: 'sin_ai' };
  if (busy.has(key)) return busy.get(key);
  const p = (async () => {
    const scores = {};
    const texts = {};
    try {
      // De a una: el plan gratis de Workers AI no gana nada en paralelo y así el CPU no se junta
      for (const t of ids) {
        b64bytes(tracks[t].slice(0, 8)); // comprueba que sea base64 (barato)
        const text = await transcribe(c, tracks[t]);
        texts[t] = text.slice(0, 300);
        scores[t] = score(text);
      }
    } catch (e) {
      return { ok: false, error: String(e?.message || e).slice(0, 200) };
    }
    const lat = decide(scores);
    const value = { lat, scores, at: Date.now() };
    await c.cache.set(key, value, lat ? FOREVER : UNSURE_MS).catch(() => {});
    return { ok: true, k, lat, scores, sample: texts };
  })().finally(() => busy.delete(key));
  busy.set(key, p);
  return p;
}
