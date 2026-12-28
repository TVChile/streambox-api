// Subtítulos que una fuente entrega APARTE del video (28-12, pedido del usuario: «haz que todas las fuentes entreguen todos
// sus subtítulos»). Los addons de Stremio los mandan en `stream.subtitles` ([{ id, url, lang }]) y la API nunca los pasaba.
// Van en el play y en la carrera como `sideSubs`: [{ url, lang, label }] junto al enlace de ESA fuente (no del título: los
// tiempos solo calzan con su propio video). 0 subpeticiones: salen de la misma respuesta.
const EXT = /\.(vtt|srt|ass|ssa)(\?|#|$)/i;
const NOT_SUB = /\/empty\.(srt|vtt)|_sli\.vtt|_search\.vtt|thumb|sprite|storyboard/i;

export function sideSubs(list) {
  if (!Array.isArray(list)) return [];
  const out = [];
  const seen = new Set();
  for (const s of list) {
    const url = typeof s === 'string' ? s : s?.url || s?.file || s?.src;
    if (typeof url !== 'string' || !/^https?:\/\//.test(url) || NOT_SUB.test(url) || seen.has(url)) continue;
    if (typeof s === 'string' && !EXT.test(url)) continue;
    seen.add(url);
    out.push({ url, lang: String(s.lang || s.language || s.srclang || '').slice(0, 20) || null, label: String(s.label || s.name || s.title || '').slice(0, 60) || null });
    if (out.length >= 60) break;
  }
  return out;
}
