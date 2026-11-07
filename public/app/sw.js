// Service worker: la web abre al instante y no repite peticiones a la API.
// - Archivos de la web (Pages, gratis e ilimitado): se sirven desde el navegador y se actualizan en segundo plano.
// - API (inicio, catálogos, fichas, búsqueda): se sirven desde el navegador mientras valga su Cache-Control.
//   Vencidas, se muestran igual al instante y se refrescan en segundo plano (1 petición, como sin service worker).
// - Nunca pasan por aquí prepare/play/status ni el video: deben ser siempre frescos.
const SHELL = 'shell-v37'; // v37: /tv y /epg fuera de la caché (07-11: el usuario veía /tv sin la sección nueva); se borra la copia vieja
const API = 'api-v2'; // v2: búsquedas con todo videoapi.la (las viejas no se muestran)
const API_PATHS = /\/v1\/(home|catalogs(\/[^/]+)?|search|(movies|series)\/[^/]+)$/;
const API_MAX_ENTRIES = 300; // fichas y búsquedas guardadas como máximo (se borran las más viejas)
const STALE_MAX_MS = 7 * 24 * 3600 * 1000; // más viejo que esto no se muestra: se espera a la API

self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (e) => {
  e.waitUntil(
    (async () => {
      for (const name of await caches.keys()) if (name !== SHELL && name !== API) await caches.delete(name);
      await self.clients.claim();
    })(),
  );
});

self.addEventListener('fetch', (e) => {
  const req = e.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);
  if (API_PATHS.test(url.pathname)) return e.respondWith(api(e, req));
  // La APK, la extensión, /mifuente, /tv y /epg siempre frescas (nunca una versión vieja desde la caché). /mifuente: con una
  // copia vieja se guardaban todos los enlaces de una serie en el mismo capítulo (30-10)
  if (/^\/(apk|extension|mifuente|tv|epg)(\/|$)/.test(url.pathname)) return;
  if (url.origin === location.origin && !url.pathname.includes('/v1/')) e.respondWith(shell(e, req));
});

// Web: lo guardado al instante; la versión nueva queda lista para la próxima vez
async function shell(e, req) {
  const cache = await caches.open(SHELL);
  const nav = req.mode === 'navigate';
  const hit = await cache.match(req, { ignoreSearch: nav }); // ?key=… no cambia la página
  const update = fetch(req)
    .then((res) => {
      if (res.ok && res.status === 200) cache.put(nav ? new URL(req.url).pathname : req, res.clone());
      return res;
    })
    .catch(() => null);
  if (hit) {
    e.waitUntil(update);
    return hit;
  }
  return (await update) || Response.error();
}

async function api(e, req) {
  const cache = await caches.open(API);
  const hit = await cache.match(req);
  const age = hit ? Date.now() - Number(hit.headers.get('x-sw-at')) : Infinity;
  const maxAge = hit ? Number(/max-age=(\d+)/.exec(hit.headers.get('cache-control') || '')?.[1] || 0) * 1000 : 0;
  if (hit && age < maxAge) return hit; // vigente: no se pregunta a la API
  const refresh = fetch(req)
    .then((res) => {
      // Se entrega al instante (la búsqueda llega en partes) y se guarda una copia en segundo plano
      if (res.ok && /max-age=[1-9]/.test(res.headers.get('cache-control') || '')) {
        const copy = res.clone();
        e.waitUntil(
          (async () => {
            const headers = new Headers(copy.headers);
            headers.set('x-sw-at', String(Date.now()));
            await cache.put(req, new Response(await copy.blob(), { status: copy.status, headers }));
            await trim(cache);
          })().catch(() => {}),
        );
      }
      return res;
    })
    .catch(() => null);
  if (hit && age < STALE_MAX_MS) {
    e.waitUntil(refresh);
    return hit;
  }
  return (await refresh) || hit || Response.error();
}

async function trim(cache) {
  const keys = await cache.keys();
  for (const k of keys.slice(0, Math.max(0, keys.length - API_MAX_ENTRIES))) await cache.delete(k);
}
