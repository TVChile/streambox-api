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
    (url) => reply(url ? { url, subs } : { error: 'sin video' }),
    (err) => reply({ error: err.message }),
  );
  return true; // la respuesta llega después
});

// Servidores de su CDN con el certificado vencido: el navegador los rechaza. Si toca uno, se pide otro enlace
const BAD_HOSTS = /^p3\.vimeos\.zip$/;
const TRIES = 4;

// 06-12: Vimeos cambió su página. Antes el m3u8 venía en el HTML; ahora la página del reproductor es un FORMULARIO que
// se reenvía por POST con un token de desafío (pg_challenge…) y la respuesta trae el m3u8. El POST solo se acepta con la
// cabecera `Origin: https://vimeos.net`, que fetch no deja poner (cabecera prohibida): se pone con una regla
// declarativeNetRequest (id 2). El enlace que sale queda atado a la IP del navegador, así que la web lo reproduce con
// la misma conexión. Ya no hay enlaces «libres/atados» (i=0.0/i=0.3): todos se sacan con GET→POST.
let originRuleReady = null;
function ensureVimeosOrigin() {
  if (!originRuleReady) {
    originRuleReady = chrome.declarativeNetRequest.updateDynamicRules({
      removeRuleIds: [2],
      addRules: [{
        id: 2,
        priority: 1,
        action: { type: 'modifyHeaders', requestHeaders: [{ header: 'origin', operation: 'set', value: 'https://vimeos.net' }] },
        condition: { regexFilter: '^https://vimeos\\.net/embed-', requestMethods: ['post'], resourceTypes: ['xmlhttprequest', 'other'] },
      }],
    });
  }
  return originRuleReady;
}

const m3u8In = (html) => html.replace(/\\\//g, '/').match(/https?:\/\/[^\s"']+\.m3u8[^\s"']*/)?.[0] || null;

// 28-12: los subtítulos vienen en la misma página, aparte del video, dentro de su script empaquetado (se decodifica como
// texto, nunca se ejecuta): tracks:[{file:"…_spa.vtt",label:"Spanish",kind:"captions"}]
let subs = [];
function unpack(html) {
  const m = /\}\('([\s\S]*)',(\d+),(\d+),'([\s\S]*?)'\.split\('\|'\)/.exec(html);
  if (!m) return '';
  const [a, n, k] = [+m[2], +m[3], m[4].split('|')];
  if (a < 2 || a > 62 || n > 20000) return '';
  const D = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ';
  const b = (x) => (x >= a ? b(Math.floor(x / a)) : '') + D[x % a];
  const dic = new Map();
  for (let i = 0; i < n; i++) dic.set(b(i), k[i] || b(i));
  return m[1].replace(/\b\w+\b/g, (w) => dic.get(w) ?? w);
}
function subsIn(html) {
  return [...`${html}\n${unpack(html)}`.matchAll(/\{file:"(https:[^"]+\.(?:vtt|srt)[^"]*)",label:"([^"]*)",kind:"captions"/g)]
    .map((m) => ({ url: m[1], label: m[2], lang: { spanish: 'es', english: 'en' }[m[2].toLowerCase()] || null }));
}

// Un intento: GET el reproductor → (m3u8 directo, formato viejo | formulario de desafío → POST con Origin) → m3u8
async function solveOnce(player) {
  const res = await fetch(player, { credentials: 'omit', cache: 'no-store' });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const page = (await res.text()).replace(/\\\//g, '/');
  const direct = m3u8In(page);
  if (direct) return direct; // por si vuelve el formato viejo
  const action = page.match(/<form[^>]*\baction="([^"]+)"/i)?.[1];
  if (!action) return null; // ni m3u8 ni formulario: «se está procesando» o no está
  const body = new URLSearchParams();
  for (const tag of page.match(/<input\b[^>]*>/gi) || []) {
    const name = tag.match(/\bname="([^"]*)"/i)?.[1];
    if (name) body.set(name, tag.match(/\bvalue="([^"]*)"/i)?.[1] || '');
  }
  await ensureVimeosOrigin();
  const res2 = await fetch(new URL(action, player).href, { method: 'POST', credentials: 'omit', cache: 'no-store', body });
  if (!res2.ok) throw new Error(`HTTP ${res2.status}`);
  const html = await res2.text();
  const url = m3u8In(html);
  if (url) {
    await setPlaybackGrant(url, html);
    subs = subsIn(html);
  }
  return url;
}

// 06-12 (2.º cambio de Vimeos): cada pedido del video (lista y trozos, `/hls2/pg/…?pg=<id>`) debe llevar la cabecera
// `X-XVS-Playback` con la `credential` que trae la respuesta del POST; sin ella, 403. El reproductor de la web no puede
// ponerla: la pone esta regla (id 3), solo para ese video (por su `pg`). Se reemplaza con cada video nuevo.
async function setPlaybackGrant(url, html) {
  const pg = url.match(/[?&]pg=([0-9a-f]{32})/)?.[1];
  const cred = html.match(/"credential"\s*:\s*"([0-9a-f]{64})"/)?.[1];
  if (!pg || !cred) return;
  await chrome.declarativeNetRequest.updateDynamicRules({
    removeRuleIds: [3],
    addRules: [{
      id: 3,
      priority: 1,
      action: { type: 'modifyHeaders', requestHeaders: [{ header: 'x-xvs-playback', operation: 'set', value: cred }] },
      condition: { regexFilter: `^https://[a-z0-9.-]+/hls2/pg/[^?]*\\?(.*&)?pg=${pg}(&|$)`, resourceTypes: ['xmlhttprequest', 'media', 'other'] },
    }],
  });
}

async function extract(player) {
  let last = null;
  for (let i = 0; i < TRIES; i++) {
    const url = await solveOnce(player);
    if (!url) return last;
    if (!BAD_HOSTS.test(new URL(url).host)) return url;
    last = url; // p3 (certificado vencido): se pide otro servidor
  }
  return last;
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
