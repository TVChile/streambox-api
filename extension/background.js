// Saca el enlace de video (m3u8) del reproductor de videoapi.la. Solo abre direcciones de su reproductor.
const PLAYER = /^https:\/\/vimeos\.net\/embed-[\w-]+\.html(\?|$)/;

chrome.runtime.onMessage.addListener((msg, _sender, reply) => {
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
