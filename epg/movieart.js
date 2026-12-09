// Fotos de películas que la guía no trae (09-12, pedido del usuario con foto: en Studio Universal la mitad de las
// películas salía con la imagen genérica del canal). Solo en los canales marcados con "movieArt": true en
// channels.json (canales de películas: el nombre del programa es el de una película). A cada programa sin imagen se
// le busca la foto en TMDB por la API (/v1/epgart: nombre + sinopsis, acepta solo si calza de verdad). Lo averiguado
// se guarda en /epg/movieart2-state.json (se publica con la web y se relee en la vuelta siguiente): cada título se
// pregunta UNA vez (los no encontrados, de nuevo a los 7 días). Las fotos pasan después por mirror.js (copia en Pages).
// Consumo (REGLA 1): corre en GitHub; por vuelta, 1 petición a la API por cada 12 títulos NUEVOS (casi siempre 0);
// en la API 1–2 subpeticiones a TMDB por título nuevo. La app: 0.

import { readFileSync, writeFileSync, existsSync } from 'node:fs';
import { join } from 'node:path';

const STATE = 'movieart2-state.json'; // 2: la 1.ª vuelta anotó como «no está» lo que TMDB no alcanzó a responder
const WEB_URL = process.env.WEB_URL || 'https://tvchile.pages.dev';
const MISS_MS = 7 * 24 * 3600 * 1000;
const MAX_NEW = 96;

async function apiConfig() {
  let base = process.env.WEB_API_BASE; let key = process.env.WEB_API_KEY;
  if (!base) {
    const cfg = await (await fetch(`${WEB_URL}/config.js`)).text();
    base = /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
    key ||= /API_KEY\s*=\s*"([^"]*)"/.exec(cfg)?.[1];
  }
  return base ? { base: base.replace(/\/$/, ''), key: key || '' } : null;
}

async function loadState(outDir) {
  const local = join(outDir, STATE);
  try { if (existsSync(local)) return JSON.parse(readFileSync(local, 'utf8')); } catch { /* sigue */ }
  try { const r = await fetch(`${WEB_URL}/epg/${STATE}`); if (r.ok) return await r.json(); } catch { /* primera vez */ }
  return {};
}

const keyOf = (p, kind) => `${kind === 'tv' ? 'tv\u0001' : ''}${p.title}\u0001${String(p.desc || '').slice(0, 80)}`;

// chans: [{ name, grid, kind? }] (kind "tv" = series y teleseries: se busca en las series de TMDB). Pone image a los programas sin imagen cuya película se encontró. Devuelve cuántos.
export async function fillMovieArt(chans, outDir) {
  if (!chans.length) return 0;
  const state = await loadState(outDir);
  const now = Date.now();
  const want = new Map();
  for (const ch of chans) {
    const chName = String(ch.name || '').toLowerCase();
    for (const day of Object.values(ch.grid || {})) for (const p of day) {
      if (p.image || !p.title || p.title.toLowerCase() === chName || String(p.desc || '').length < 40) continue;
      const k = keyOf(p, ch.kind); const s = state[k];
      if (s && (s.u || now - s.at < MISS_MS)) continue;
      if (!want.has(k)) want.set(k, { title: p.title, desc: p.desc, kind: ch.kind === 'tv' ? 'tv' : undefined });
    }
  }
  const todo = [...want].slice(0, MAX_NEW);
  if (todo.length) {
    const api = await apiConfig().catch(() => null);
    if (api) {
      for (let i = 0; i < todo.length; i += 12) {
        const part = todo.slice(i, i + 12);
        try {
          const r = await fetch(`${api.base}/v1/epgart${api.key ? `?key=${encodeURIComponent(api.key)}` : ''}`, {
            method: 'POST', headers: { 'content-type': 'application/json', origin: 'https://tvchile.pages.dev' },
            body: JSON.stringify({ items: part.map(([, v]) => v) }), signal: AbortSignal.timeout(30000),
          });
          if (!r.ok) { console.error(`[epg] fotos de películas: HTTP ${r.status}`); break; }
          const res = (await r.json()).results || [];
          part.forEach(([k], j) => { if (res[j] !== false && res[j] !== undefined) state[k] = { u: res[j] || null, at: now }; });
        } catch (e) { console.error(`[epg] fotos de películas: ${e.message}`); break; }
      }
    }
  }
  let n = 0;
  for (const ch of chans) for (const day of Object.values(ch.grid || {})) for (const p of day) {
    if (p.image) continue;
    const u = state[keyOf(p, ch.kind)]?.u;
    if (u) { p.image = u; n++; }
  }
  // Solo se guarda lo de los títulos que siguen en la guía o tienen menos de 60 días (no crece sin fin)
  for (const [k, s] of Object.entries(state)) if (now - s.at > 60 * 24 * 3600 * 1000) delete state[k];
  writeFileSync(join(outDir, STATE), JSON.stringify(state));
  console.log(`[epg] fotos de películas: ${n} programas con foto de TMDB (${todo.length} títulos consultados)`);
  return n;
}
