// Guía de un canal con programación propia (09-12, epgman.js): /epg/m/<id>.json. La entrega la API (se edita en /epg);
// aquí se le pone la clave pública de config.js y se guarda 60 s en memoria, así la app la baja como cualquier otra
// guía de /epg (misma dirección base) y un cambio se ve en ~1 min sin publicar nada.
//
// Consumo (REGLA 1): 1 invocación de Pages Functions por guía bajada (con huella: casi siempre 304) y como mucho
// 1 petición a la API por minuto y por instancia. 0 escrituras.

const memo = new Map(); // id → { at, text, etag }

export async function onRequestGet({ request, env, params }) {
  const id = String(params.file || '').replace(/\.json$/, '');
  if (!/^[a-z0-9-]+$/.test(id)) return new Response('No existe', { status: 404 });
  let hit = memo.get(id);
  if (!hit || Date.now() - hit.at > 60_000) {
    try {
      const cfg = await (await env.ASSETS.fetch(new URL('/config.js', request.url))).text();
      const base = /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
      const key = /API_KEY\s*=\s*"([^"]*)"/.exec(cfg)?.[1] || '';
      const res = await fetch(`${base.replace(/\/$/, '')}/v1/epgman/${id}.json${key ? `?key=${encodeURIComponent(key)}` : ''}`);
      if (res.status === 404) return new Response('No existe', { status: 404 });
      if (!res.ok) throw new Error(`API ${res.status}`);
      const text = await res.text();
      hit = { at: Date.now(), text, etag: res.headers.get('ETag') || `"${text.length}"` };
      memo.set(id, hit);
    } catch (e) {
      if (!hit) return new Response(`Sin guía: ${e.message}`, { status: 502 });
    }
  }
  const head = { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'public, max-age=60', 'Access-Control-Allow-Origin': '*', ETag: hit.etag };
  const inm = (request.headers.get('If-None-Match') || '').replace(/^W\//, '');
  if (inm && inm === hit.etag.replace(/^W\//, '')) return new Response(null, { status: 304, headers: head });
  return new Response(hit.text, { headers: head });
}
