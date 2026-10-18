import { getConfig } from './config.js';
import { createCache } from './cache.js';
import { getPools } from './accounts.js';
import { catalogList, getCatalogPage, getHome, getDetails, crawlStep, readState, indexStatus } from './catalog.js';
import { search } from './search.js';
import { liveSearch, LIVE_MIN_RESULTS, rankByTitle } from './live.js';
import { enrichStep } from './enrich.js';
import { harvestStep } from './harvest.js';
import { discoverStep } from './discover.js';
import { autoPlay, prepareLinks } from './streams.js';
import { mediaPath, proxyMedia } from './media.js';
import { alive } from './dead.js';

// Access-Control-Allow-Origin se añade al final, según la web que pide (ver fetch)
const CORS = {
  'Access-Control-Allow-Headers': 'Content-Type, X-Api-Key, Range',
  'Access-Control-Allow-Methods': 'GET, OPTIONS',
  'Access-Control-Max-Age': '7200', // el navegador no repite la consulta previa (ahorra peticiones)
};

// Webs que pueden usar la API desde el navegador (ALLOWED_ORIGINS). Vacío = cualquiera.
// Las apps (Android/TV) no envían Origin y no se ven afectadas; la propia API siempre puede.
function originAllowed(cfg, origin, reqUrl) {
  return !cfg.allowedOrigins.length || cfg.allowedOrigins.includes(origin) || new URL(reqUrl).origin === origin;
}

// maxAge > 0 permite que el navegador/app reutilice la respuesta sin volver a pedirla (ahorra peticiones)
const json = (body, status = 200, maxAge = 0) =>
  new Response(JSON.stringify(body), {
    status,
    headers: {
      ...CORS,
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': maxAge ? `public, max-age=${maxAge}` : 'no-store',
    },
  });

const fail = (status, code, message) => json({ error: { code, message } }, status);

function context(env, ctx) {
  const cfg = getConfig(env);
  return { env, ctx, cfg, db: env.DB, cache: createCache(env.DB, ctx) };
}

async function route(req, c) {
  const url = new URL(req.url);
  const path = url.pathname;
  const q = url.searchParams;
  let m;

  if (req.method === 'OPTIONS') return new Response(null, { status: 204, headers: CORS });
  if (path === '/' || path === '/app') return Response.redirect(new URL('/app/', url), 302);
  if (!path.startsWith('/v1/')) return fail(404, 'not_found', 'Ruta no encontrada');

  // Proxy de video firmado (ver media.js). Va antes de la API_KEY: la firma ya lo protege
  if ((m = /^\/v1\/media\/([\w-]+)\/([\w-]+)$/.exec(path))) {
    return proxyMedia(c.env, req, m[1], m[2], CORS);
  }

  // Clave opcional: cabecera X-Api-Key o ?key=
  if (c.cfg.apiKey && req.headers.get('x-api-key') !== c.cfg.apiKey && q.get('key') !== c.cfg.apiKey) {
    return fail(401, 'unauthorized', 'API key inválida');
  }

  if (path === '/v1/status') {
    const [pools, index] = await Promise.all([getPools(c), indexStatus(c)]);
    return json({ ok: true, index, sources: pools.map((p) => p.status()) });
  }

  if (path === '/v1/home') {
    const rows = await getHome(c, Math.min(50, Number(q.get('limit')) || 20));
    // Sin los títulos cuyos enlaces están todos caídos (dead.js)
    const live = await Promise.all(rows.map(async (r) => ({ ...r, items: await alive(c, r.items) })));
    return json({ rows: live.filter((r) => r.items.length) }, 200, 300);
  }

  if (path === '/v1/catalogs') return json({ catalogs: await catalogList(c) }, 200, 3600);

  if ((m = /^\/v1\/catalogs\/([^/]+)$/.exec(path))) {
    const page = await getCatalogPage(c, decodeURIComponent(m[1]), Number(q.get('page')) || 1);
    return page ? json({ ...page, items: await alive(c, page.items) }, 200, 600) : fail(404, 'not_found', 'Catálogo no encontrado');
  }

  if (path === '/v1/search') {
    const type = { movies: 'movie', movie: 'movie', series: 'series' }[q.get('type')] || undefined;
    const limit = Math.min(100, Number(q.get('limit')) || 30);
    const query = q.get('q') || '';
    const found = await search(c, query, { type, limit });
    const local = { ...found, results: await alive(c, found.results) }; // sin los que no tienen enlaces que funcionen
    // Poco en el índice, o solo coincidencias flojas: se busca en vivo en Cinemeta, TMDB y las fuentes (como
    // Stremio)
    const needsLive = local.results.length < LIVE_MIN_RESULTS || local.partial;
    const liveExtra = async () => {
      const seen = new Set(local.results.map((r) => `${r.type}:${r.id}`));
      return alive(c, (await liveSearch(c, query, type)).filter((r) => !seen.has(`${r.type}:${r.id}`)));
    };
    // stream=1 (la web): en la misma petición, primero lo del índice (al instante) y luego, en otra línea, lo
    // de la búsqueda en vivo. Sin stream=1 (apps): todo junto en un JSON, como siempre.
    if (q.get('stream') === '1') {
      const { readable, writable } = new TransformStream();
      const out = writable.getWriter();
      const line = (obj) => out.write(new TextEncoder().encode(`${JSON.stringify(obj)}\n`));
      c.ctx.waitUntil(
        (async () => {
          await line({ query, corrected: local.corrected, results: local.results, more: needsLive });
          // Segunda parte: TODOS los resultados ya ordenados por parecido (lo de la búsqueda en vivo puede
          // parecerse más que lo del índice); la web reemplaza la lista
          if (needsLive) {
            const live = await liveExtra().catch(() => []);
            await line({ more: false, replace: true, results: rankByTitle(local.corrected || query, [...local.results, ...live]).slice(0, limit) });
          }
          await out.close();
        })().catch(() => out.abort()),
      );
      return new Response(readable, {
        headers: { ...CORS, 'Content-Type': 'application/x-ndjson; charset=utf-8', 'Cache-Control': 'public, max-age=300' },
      });
    }
    let results = local.results;
    if (needsLive) results = rankByTitle(local.corrected || query, [...results, ...(await liveExtra())]).slice(0, limit);
    return json({ query, corrected: local.corrected, results }, 200, 300);
  }

  // Ficha
  if ((m = /^\/v1\/(movies|series)\/([^/]+)$/.exec(path))) {
    const details = await getDetails(c, m[1] === 'movies' ? 'movie' : 'series', m[2]);
    return details ? json(details, 200, 3600) : fail(404, 'not_found', 'Título no encontrado');
  }

  // Cada verificación de un enlace es una reproducción de la cuenta: solo play verifica.
  //   prepare: opcional, al quedarse en la ficha. Solo pide la lista de enlaces (no gasta reproducciones).
  //   play:    al tocar Reproducir. Verifica el mejor enlace (1 reproducción) y lo entrega listo;
  //            con attempt=N pasa a la alternativa N (se verifica solo entonces).
  if (
    (m = /^\/v1\/(movies)\/([^/]+)\/(prepare|play)$/.exec(path)) ||
    (m = /^\/v1\/(series)\/([^/]+)\/(prepare|play)\/(\d+)\/(\d+)$/.exec(path))
  ) {
    const [, kind, titleId, action, season, episode] = m;
    const type = kind === 'series' ? 'series' : 'movie';
    const id = type === 'series' ? `${titleId}:${season}:${episode}` : titleId;
    const list = (k) => (q.get(k) || '').split(',').map((x) => x.trim()).filter(Boolean);
    const device = { codecs: list('codecs'), maxq: Number(q.get('maxq')) || 0, kbps: Number(q.get('kbps')) || 0, uhd: list('uhd') };
    if (action === 'prepare') return json(await prepareLinks(c, type, id));
    // Navegador (envía Origin o Sec-Fetch-Site): se prefiere https, que no necesita el proxy
    const web = Boolean(req.headers.get('origin') || req.headers.get('sec-fetch-site'));
    const r = await autoPlay(c, type, id, { ...device, web, attempt: Number(q.get('attempt')) || 0 });
    if (!r) {
      // Todas las cuentas en pausa: se dice cuándo vuelven (sin gastar nada más)
      const accounts = (await getPools(c)).flatMap((p) => p.accounts);
      if (accounts.length && accounts.every((a) => !a.available)) {
        const min = Math.ceil((Math.min(...accounts.map((a) => a.pausedUntil)) - Date.now()) / 60000);
        return fail(503, 'limited', `Las cuentas llegaron a su límite de reproducciones. Vuelve a intentarlo en ${min} min.`);
      }
      return fail(503, 'unavailable', 'No hay ningún enlace funcionando ahora mismo');
    }
    if (q.get('redirect') === '1') return new Response(null, { status: 302, headers: { ...CORS, Location: r.url, 'Cache-Control': 'no-store' } });
    // proxyUrl: alternativa para la web, solo si el CDN no permite CORS (no se usa en Android)
    return json({ ...r, validForSec: Math.round(c.cfg.playReuseMs / 1000), proxyUrl: await mediaPath(c.env, r.url) });
  }



  return fail(404, 'not_found', 'Ruta no encontrada');
}

export default {
  async fetch(req, env, ctx) {
    const c = context(env, ctx);
    const origin = req.headers.get('origin');
    // Otra web usando la API: se rechaza antes de hacer nada (no gasta fuentes ni D1)
    if (origin && !originAllowed(c.cfg, origin, req.url)) return fail(403, 'forbidden_origin', 'Origen no permitido');
    let res;
    try {
      res = await route(req, c);
    } catch (err) {
      console.error('[error]', err.stack || err);
      res = fail(500, 'internal', 'Error interno');
    }
    res = new Response(res.body, res); // cabeceras editables (también en redirecciones)
    res.headers.set('Access-Control-Allow-Origin', origin || '*');
    res.headers.append('Vary', 'Origin');
    return res;
  },

  // Cron: avanza el índice de búsqueda, lo enriquece (enrich.js) y limpia la caché vencida.
  // Si el índice está al día y no hay títulos en cola, termina tras una lectura (regla de consumo mínimo).
  async scheduled(event, env, ctx) {
    const c = context(env, ctx);
    const state = await readState(env.DB);
    const result = await crawlStep(c, state).catch((err) => ({ error: err.message }));
    if (!result.skipped) console.log('[índice]', JSON.stringify(result));
    if (result.added || state.enrich) {
      const enriched = await enrichStep(c, state).catch((err) => ({ error: err.message }));
      console.log('[búsqueda]', JSON.stringify(enriched));
    }
    // Descubrimiento y cosecha se turnan entre vueltas y no corren mientras se indexa el catálogo:
    // así una vuelta del cron nunca se acerca a las 50 subpeticiones
    if (!result.pages) {
      // discover.js: títulos populares de Cinemeta que tiene alguna fuente sin límite entran al catálogo.
      // harvest.js: enlaces fijos de a poco, aunque nadie los haya reproducido.
      // Va primero el que lleva más tiempo sin correr; si no le toca, el otro.
      const at = (k) => (state[k] ? JSON.parse(state[k]).at || 0 : 0);
      const steps = [
        ['[descubrimiento]', discoverStep, at('discover')],
        ['[enlaces fijos]', harvestStep, at('harvest')],
      ].sort((a, b) => a[2] - b[2]);
      for (const [label, step] of steps) {
        const r = await step(c, state).catch((err) => ({ error: err.message }));
        if (r.skipped) continue;
        console.log(label, JSON.stringify(r));
        break;
      }
    }
    // Limpieza una vez por hora (usa el índice kv_expires), sea cual sea la frecuencia del cron
    if (new Date(event.scheduledTime).getMinutes() === 0) {
      await env.DB.prepare('DELETE FROM kv WHERE expires < ?').bind(Date.now()).run();
    }
  },
};
