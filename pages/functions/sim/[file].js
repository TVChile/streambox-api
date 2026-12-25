// Grilla de un canal simulado 24/7 (sim:<id>): /sim/<id>.json.
// Primero consulta la API (/v1/sim/<id>.json, editable desde /tv); si no está en D1 (404), sirve el archivo
// estático de siempre (heidi.json, candy.json, mundo-natural.json). Así los canales editados o nuevos llegan
// a Android (SimChannel.kt) y LG/Samsung (webos/js/resolve.js) sin republicar la web ni las apps.
//
// Consumo (REGLA 1): 60 s en memoria por instancia (incluidos los 404 para canales estáticos sin editar).
// Cuando el canal vive en la API, usa ETag / 304.

const memo = new Map(); // id → { at, static?, text?, etag? }

export async function onRequestGet({ request, env, params }) {
  const file = String(params.file || '');
  if (!/^[a-z0-9-]{1,40}\.json$/i.test(file)) return new Response('No existe', { status: 404 });
  const id = file.replace(/\.json$/i, '').toLowerCase();
  const now = Date.now();
  let hit = memo.get(id);

  if (!hit || now - hit.at > 60_000) {
    try {
      const cfg = await (await env.ASSETS.fetch(new URL('/config.js', request.url))).text();
      const base = /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
      const key = /API_KEY\s*=\s*"([^"]*)"/.exec(cfg)?.[1] || '';
      if (!base) throw new Error('sin API_BASE');
      const res = await fetch(`${base.replace(/\/$/, '')}/v1/sim/${id}.json${key ? `?key=${encodeURIComponent(key)}` : ''}`);
      if (res.status === 404) {
        hit = { at: now, static: true };
        if (memo.size >= 40) memo.delete(memo.keys().next().value);
        memo.set(id, hit);
      } else if (res.ok) {
        const text = await res.text();
        hit = { at: now, static: false, text, etag: res.headers.get('ETag') || `"s${text.length}"` };
        if (memo.size >= 40) memo.delete(memo.keys().next().value);
        memo.set(id, hit);
      } else {
        throw new Error(`API ${res.status}`);
      }
    } catch {
      // Si la API falla: usar copia previa si hay; si no, probar el archivo estático
      if (!hit) return env.ASSETS.fetch(request);
    }
  }

  if (hit.static) {
    const res = await env.ASSETS.fetch(request);
    const h = new Headers(res.headers);
    h.set('Access-Control-Allow-Origin', '*');
    if (!h.has('Cache-Control')) h.set('Cache-Control', 'public, max-age=60');
    return new Response(res.body, { status: res.status, headers: h });
  }

  const head = {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'public, max-age=60',
    'Access-Control-Allow-Origin': '*',
    ETag: hit.etag,
  };
  const inm = (request.headers.get('If-None-Match') || '').replace(/^W\//, '');
  if (inm && inm === hit.etag.replace(/^W\//, '')) return new Response(null, { status: 304, headers: head });
  return new Response(hit.text, { headers: head });
}
