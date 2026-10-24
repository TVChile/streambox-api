// Saca el enlace de video (m3u8) del reproductor de videoapi.la. Solo abre direcciones de su reproductor.
const PLAYER = /^https:\/\/vimeos\.net\/embed-[\w-]+\.html(\?|$)/;

chrome.runtime.onMessage.addListener((msg, _sender, reply) => {
  if (msg?.type === 'headers') {
    setHeaders(msg.headers).then(() => reply({ ok: true }), (err) => reply({ error: err.message }));
    return true;
  }
  if (msg?.type !== 'extract') return;
  if (!PLAYER.test(msg.player || '')) {
    reply({ error: 'dirección no permitida' });
    return;
  }
  extract(msg.player).then(
    (url) => reply(url ? { url } : { error: 'sin video' }),
    (err) => reply({ error: err.message }),
  );
  return true; // la respuesta llega después
});

// Servidores de su CDN con el certificado vencido: el navegador los rechaza. Si toca uno, se pide otro enlace
const BAD_HOSTS = /^p3\.vimeos\.zip$/;
const TRIES = 4;

async function extract(player) {
  let last = null;
  for (let i = 0; i < TRIES; i++) {
    const res = await fetch(player, { credentials: 'omit', cache: 'no-store' });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const html = (await res.text()).replace(/\\\//g, '/');
    const url = html.match(/https?:\/\/[^\s"']+\.m3u8[^\s"']*/)?.[0];
    if (!url) return null;
    if (!BAD_HOSTS.test(new URL(url).host)) return url;
    last = url;
  }
  return last; // solo ese servidor: se intenta igual
}

// NetMirror: su servidor de video exige un Referer (y hd=on para el 1080p) que una página no puede poner. La API
// dice cuáles en el play; aquí quedan en una regla que solo vale para las peticiones de la web a sus servidores
// (los nombres cambian: net52.cc, freecdn1.top, nm-cdn30.top…, por eso la expresión regular).
const NM_HOSTS = '^https://([a-z0-9-]+\\.)*(net\\d+\\.cc|freecdn\\d*\\.top|nm-cdn\\d*\\.top)/';
const WEB = ['tvchile.pages.dev', 'localhost', '127.0.0.1'];

async function setHeaders(headers = {}) {
  const referer = String(headers.Referer || '');
  if (!/^https:\/\/[a-z0-9.-]+\/$/i.test(referer)) throw new Error('Referer no permitido');
  const set = [{ header: 'referer', operation: 'set', value: referer }];
  if (/^hd=on$/.test(headers.Cookie || '')) set.push({ header: 'cookie', operation: 'set', value: 'hd=on' });
  await chrome.declarativeNetRequest.updateDynamicRules({
    removeRuleIds: [1],
    addRules: [{
      id: 1,
      priority: 1,
      action: { type: 'modifyHeaders', requestHeaders: set },
      condition: { regexFilter: NM_HOSTS, initiatorDomains: WEB, resourceTypes: ['xmlhttprequest', 'media', 'other'] },
    }],
  });
}
