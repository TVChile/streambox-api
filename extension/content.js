// Puente entre la web (tvchile.pages.dev) y la extensión: la web no puede leer el reproductor de videoapi.la
// (otro sitio, sin CORS); la extensión sí, y lo hace desde este navegador (con la IP del usuario, que es a la
// que queda atado su enlace de video).
const VERSION = chrome.runtime.getManifest().version;
const send = (data) => window.postMessage({ source: 'tvchile-ext', ...data }, location.origin);
send({ type: 'ready', version: VERSION });

window.addEventListener('message', (e) => {
  if (e.source !== window || e.data?.source !== 'tvchile') return;
  if (e.data.type === 'ping') return send({ type: 'ready', version: VERSION });
  if (e.data.type === 'nm-headers') {
    chrome.runtime.sendMessage({ type: 'headers', headers: e.data.headers }, (res) => {
      send({ type: 'nm-result', id: e.data.id, ...(res || { error: chrome.runtime.lastError?.message || 'sin respuesta' }) });
    });
  }
  if (e.data.type === 'va-extract') {
    chrome.runtime.sendMessage({ type: 'extract', player: e.data.player }, (res) => {
      send({ type: 'va-result', id: e.data.id, ...(res || { error: chrome.runtime.lastError?.message || 'sin respuesta' }) });
    });
  }
});
