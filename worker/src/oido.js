// «Oído» para calzar subtítulos (28-12, el usuario: «¿y qué pasará con títulos aún más pesados? Debes mejorar la forma»)
//
// Un subtítulo de afuera se calza mirando cuándo hablan en el video, y eso pide ~4 min de sonido: con un video pesado son
// cientos de MB. Entendiendo LO QUE DICEN bastan 2 o 3 pedazos de ~25 s: la app manda el sonido (WAV chico, 16 kHz, ~200 KB),
// aquí se pasa a texto con Workers AI (whisper, el de spapick.js) y la app busca esas palabras en el subtítulo.
// Lo calzado queda guardado para TODOS los equipos (misma copia del video = mismo calce): la 2.ª vez no se escucha nada.
//
// Consumo: ~20 neuronas por pedazo (de 10.000 diarias gratis), 2–3 por copia de video UNA vez en la vida; 1 lectura al elegir
// el idioma y 1 escritura al calzar. 0 pedidos a los servidores de video.
const MODEL = '@cf/openai/whisper-large-v3-turbo';
const FOREVER = 100 * 365 * 24 * 3600 * 1000;
const MAX_B64 = 420_000;
const PER_HOUR = 90; // por instancia: la clave de la API es pública
let hour = 0; let used = 0;

const okKey = (k) => typeof k === 'string' && /^(movie\/tt\d+|series\/tt\d+:\d+:\d+)\|[^|]{0,80}\|\d{2,6}$/.test(k);
const num = (x, a, b) => typeof x === 'number' && x >= a && x <= b;

// ?k=<título>|<copia>|<segundos> → { fits: { es: [url, velocidad, desfase], en: … } }
export async function oidoGet(c, q) {
  const k = q.get('k');
  if (!okKey(k)) return { error: true };
  const e = await c.cache.get(`subfit:${k}`).catch(() => null);
  return { fits: e?.value || {} };
}

// { audio: "<base64 WAV>" , lang? } → { words: [[desde, hasta, "palabra"], …] } · { k, lang, u, r, o } guarda un calce
export async function oidoPost(c, b) {
  if (typeof b?.audio === 'string') {
    if (b.audio.length < 4000 || b.audio.length > MAX_B64) return { ok: false, error: 'size' };
    if (!c.env.AI) return { ok: false, error: 'sin_ai' };
    const h = Math.floor(Date.now() / 3600000);
    if (h !== hour) { hour = h; used = 0; }
    if (++used > PER_HOUR) return { ok: false, error: 'mucho' };
    try {
      const r = await c.env.AI.run(MODEL, { audio: b.audio, task: 'transcribe', ...(b.lang === 'es' || b.lang === 'en' ? { language: b.lang } : {}) });
      const words = [];
      for (const s of r?.segments || []) {
        if (s.words?.length) for (const w of s.words) words.push([+w.start.toFixed(2), +w.end.toFixed(2), w.word.trim()]);
        else { const t = String(s.text || '').trim().split(/\s+/); t.forEach((w, i) => words.push([+(s.start + (s.end - s.start) * i / t.length).toFixed(2), +(s.start + (s.end - s.start) * (i + 1) / t.length).toFixed(2), w])); }
      }
      return { ok: true, lang: r?.transcription_info?.language || null, words };
    } catch (e) { return { ok: false, error: String(e?.message || e).slice(0, 200) }; }
  }
  if (!okKey(b?.k) || !['es', 'en'].includes(b.lang) || !/^https:\/\/[a-z0-9.]+\.strem\.io\//.test(b.u || '') || b.u.length > 300 || !num(b.r, 0.9, 1.1) || !num(b.o, -120, 120)) return { ok: false, error: 'bad_request' };
  const key = `subfit:${b.k}`;
  const was = (await c.cache.get(key).catch(() => null))?.value || {};
  const p = was[b.lang];
  if (p && p[0] === b.u && Math.abs(p[2] - b.o) < 0.5) return { ok: true, same: true };
  await c.cache.set(key, { ...was, [b.lang]: [b.u, b.r, b.o] }, FOREVER);
  return { ok: true };
}
