// "En vivo" (pedido del usuario, 04-11): canales en directo por m3u8 que se agregan desde la página /tv, como
// /mifuente pero para señales en vivo. REGLA 3: no son IPTV. Cada enlace pasa por isIptv() y se rechazan los de
// tipo IPTV (paneles Xtream, servidores con "iptv", /live/play/…); se prueba que el m3u8 responda antes de
// guardarlo (1 petición, como un enlace de Mi fuente). El Worker no guarda cuentas ni gasta reproducciones.
//
// Consumo (REGLA 1): la lista vive en memoria 60 s (1 lectura de D1 por minuto por instancia, y solo si hay
// canales). Agregar: 1 petición de prueba + 1 escritura. Importar un M3U: 1 petición (la lista) + 1 escritura en
// lote; no se prueba canal por canal (serían cientos de peticiones), se prueba al reproducir.
import { isIptv, lightCheck } from './health.js';

const MEMO_MS = 60 * 1000;
let memo = { at: 0, rows: null };

async function channels(c, fresh = false) {
  if (!fresh && memo.rows && Date.now() - memo.at < MEMO_MS) return memo.rows;
  const { results } = await c.db.prepare('SELECT id, name, category, url, logo, tvg_id FROM live_channels ORDER BY pos, id').all();
  memo = { at: Date.now(), rows: results };
  return results;
}

// GET /v1/live: los canales para la app, agrupados por categoría
export async function liveList(c) {
  const rows = await channels(c);
  const cats = [];
  const byCat = new Map();
  for (const r of rows) {
    const cat = r.category || 'General';
    if (!byCat.has(cat)) { byCat.set(cat, []); cats.push(cat); }
    byCat.get(cat).push({ id: r.id, name: r.name, category: cat, url: r.url, logo: r.logo || null, tvgId: r.tvg_id || null });
  }
  return { categories: cats, channels: rows.map((r) => ({ id: r.id, name: r.name, category: r.category || 'General', url: r.url, logo: r.logo || null, tvgId: r.tvg_id || null })) };
}

const clean = (s, max = 200) => String(s || '').replace(/[\u0000-\u001f]/g, ' ').trim().slice(0, max);

function validUrl(url) {
  let u;
  try { u = new URL(url); } catch { throw new Error('Pega un enlace completo (https://…)'); }
  if (!/^https?:$/.test(u.protocol) || url.length > 2000) throw new Error('El enlace debe empezar con https:// o http://');
  if (isIptv(url)) throw new Error('Ese enlace es de tipo IPTV y no se acepta (REGLA 3): muy inestable');
  return u;
}

async function nextPos(c) {
  const row = await c.db.prepare('SELECT MAX(pos) AS m FROM live_channels').first();
  return (row?.m || 0) + 1;
}

// Una línea #EXTINF de un M3U: #EXTINF:-1 tvg-id="x" tvg-logo="y" group-title="z",Nombre
function parseExtinf(line) {
  const attr = (n) => (new RegExp(`${n}="([^"]*)"`, 'i').exec(line)?.[1] || '').trim();
  const name = (line.split(',').slice(1).join(',') || '').trim();
  return { name, tvgId: attr('tvg-id'), logo: attr('tvg-logo'), category: attr('group-title') };
}

const actions = {
  async state(c) {
    return { channels: await channels(c, true) };
  },

  // Agregar un canal (se prueba que responda como video). 1 petición + 1 escritura
  async add(c, body) {
    const url = clean(body.url, 2000);
    validUrl(url);
    const name = clean(body.name, 120);
    if (!name) throw new Error('Ponle un nombre al canal');
    const check = await lightCheck(c, { url }, { playlists: true });
    if (!check.ok) throw new Error(`El enlace no responde como video: ${check.reason}`);
    const info = await c.db
      .prepare('INSERT INTO live_channels (name, category, url, logo, tvg_id, pos, added) VALUES (?, ?, ?, ?, ?, ?, ?)')
      .bind(name, clean(body.category, 60) || 'General', url, clean(body.logo, 500) || null, clean(body.tvgId, 120) || null, await nextPos(c), Date.now())
      .run();
    memo.at = 0;
    return {
      ok: true,
      id: info.meta?.last_row_id,
      warning: url.startsWith('http:') ? 'Es http: la app lo reproduce directo, pero la web tiene que pasarlo por el proxy (gasta). Si hay versión https, mejor usa esa.' : null,
    };
  },

  // Importar una lista M3U (muchos canales de una vez). No se prueba uno por uno (serían cientos de peticiones):
  // se prueban al reproducir. Se filtran los de tipo IPTV. 1 petición (la lista) + 1 escritura en lote
  async importM3u(c, body) {
    const src = clean(body.url, 2000);
    validUrl(src);
    const res = await fetch(src, { headers: { 'User-Agent': 'VLC/3.0' }, signal: AbortSignal.timeout(15000) }).catch(() => null);
    if (!res || !res.ok) throw new Error('No pude leer la lista M3U (no respondió)');
    const text = await res.text();
    if (!/#EXTM3U|#EXTINF/i.test(text)) throw new Error('Eso no parece una lista M3U');
    const lines = text.split(/\r?\n/);
    const found = [];
    const seenInList = new Set();
    let meta = null;
    let iptv = 0;
    for (const line of lines) {
      const t = line.trim();
      if (t.startsWith('#EXTINF')) meta = parseExtinf(t);
      else if (t && !t.startsWith('#')) {
        if (/^https?:\/\//i.test(t)) {
          if (isIptv(t)) iptv++;
          else if (!seenInList.has(t)) { seenInList.add(t); found.push({ name: meta?.name || t, category: meta?.category || 'General', url: t, logo: meta?.logo || null, tvgId: meta?.tvgId || null }); }
        }
        meta = null;
      }
    }
    if (!found.length) throw new Error('La lista no trae canales válidos (o todos eran de tipo IPTV)');
    // Tope para no pasarse (REGLA 1): hasta 400 canales por importación
    const list = found.slice(0, 400);
    // No duplicar por URL: los que ya están se saltan
    const have = new Set((await channels(c, true)).map((r) => r.url));
    const nuevos = list.filter((ch) => !have.has(ch.url));
    let pos = await nextPos(c);
    const now = Date.now();
    const stmts = nuevos.map((ch) =>
      c.db.prepare('INSERT INTO live_channels (name, category, url, logo, tvg_id, pos, added) VALUES (?, ?, ?, ?, ?, ?, ?)')
        .bind(clean(ch.name, 120) || 'Canal', clean(ch.category, 60) || 'General', ch.url, clean(ch.logo, 500) || null, clean(ch.tvgId, 120) || null, pos++, now),
    );
    for (let i = 0; i < stmts.length; i += 50) await c.db.batch(stmts.slice(i, i + 50));
    memo.at = 0;
    return { ok: true, added: nuevos.length, skipped: list.length - nuevos.length, iptv };
  },

  async remove(c, body) {
    await c.db.prepare('DELETE FROM live_channels WHERE id = ?').bind(Number(body.id)).run();
    memo.at = 0;
    return { ok: true };
  },

  async clear(c) {
    await c.db.prepare('DELETE FROM live_channels').run();
    memo.at = 0;
    return { ok: true };
  },
};

// POST /v1/tv { action, ... }
export async function liveAdmin(c, body) {
  const fn = actions[body?.action];
  if (!fn) return { status: 400, body: { error: { code: 'bad_action', message: 'Acción desconocida' } } };
  try {
    return { status: 200, body: await fn(c, body) };
  } catch (err) {
    return { status: 400, body: { error: { code: 'failed', message: err.name === 'TimeoutError' ? 'El servidor tardó demasiado' : err.message } } };
  }
}
