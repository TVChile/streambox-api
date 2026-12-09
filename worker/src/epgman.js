// Programación propia (09-12, pedido del usuario: «para ese tipo de canales poder editar su programación en /epg y
// poder subir sus fotos»). Guías SEMANALES fijas (cada semana lo mismo, como Diferencia Radio TV) que se editan en la
// página /epg. Tablas epg_manual y epg_manual_imgs (migración 0032).
//
// POST /v1/epgman  { action }:
//   list                                  → las guías propias (sin la programación)
//   get    { id }                         → una guía con su programación
//   save   { id?, liveId, name, grid }    → guarda (crea si no hay id); borra las fotos que ya no se usan
//   remove { id }                         → borra la guía y sus fotos
//   image  { id, data }                   → guarda una foto (data:image/jpeg|webp|png;base64, la achica el navegador)
// GET /v1/epgman              → lista corta para /epg/index.json (Pages Function), 60 s en memoria
// GET /v1/epgman?full=1       → todas con su programación (respaldo fijo de la guía, epg/sources/manual.js)
// GET /v1/epgman/<id>.json    → el archivo de la guía en el formato de /epg/<id>.json, con huella (304)
// GET /v1/epgman/img/<n>?v=   → una foto (un año en caché: lleva versión). Sin clave: es una imagen pública
//
// Consumo (REGLA 1): la app baja la guía por Pages (/epg/m/<id>.json, 60 s en memoria allá) → como mucho 1 petición
// por minuto por instancia de Pages; aquí 1 lectura de 1 fila (0 si está en memoria 60 s). Guardar: 1–2 escrituras.
// Fotos: 1 lectura la primera vez por instancia; los equipos las guardan un año.

const DAYS = ['1', '2', '3', '4', '5', '6', '7'];
const TZ = 'America/Santiago';
let memo = { at: 0, list: null };
const fileMemo = new Map(); // id → { at, text, etag }
const imgMemo = new Map();

function slug(s) {
  return String(s || '').normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '').slice(0, 40);
}

// Limpia la programación que manda la página: horas HH:MM, en orden, sin repetir la hora; textos con tope
function cleanGrid(g) {
  const out = {};
  for (const d of DAYS) {
    const seen = new Set();
    const list = Array.isArray(g?.[d]) ? g[d] : [];
    out[d] = list.map((p) => {
      const m = /^(\d{1,2}):(\d{2})$/.exec(String(p?.s || '').trim());
      if (!m || Number(m[1]) > 23 || Number(m[2]) > 59) return null;
      const t = String(p.t || '').trim().slice(0, 120);
      if (!t) return null;
      const i = String(p.i || '').trim().slice(0, 600);
      return { s: `${m[1].padStart(2, '0')}:${m[2]}`, t, d: String(p.d || '').trim().slice(0, 600), i: /^(https?:\/\/|\/v1\/epgman\/img\/)/.test(i) ? i : '' };
    }).filter((p) => p && !seen.has(p.s) && seen.add(p.s)).sort((a, b) => a.s.localeCompare(b.s)).slice(0, 96);
  }
  if (!DAYS.some((d) => out[d].length)) throw new Error('La programación está vacía');
  return out;
}

// Al formato de la guía: cada programa dura hasta el siguiente (el último, hasta el primero del día siguiente con
// programas). Un stop menor que el start cruza la medianoche (como en build.js)
function toGuide(grid, origin) {
  const abs = (u) => (u && u.startsWith('/') ? origin + u : u || null);
  const out = {};
  for (let k = 0; k < 7; k++) {
    const list = grid[DAYS[k]] || [];
    let next = null;
    for (let j = 1; j <= 7 && !next; j++) next = (grid[DAYS[(k + j) % 7]] || [])[0] || null;
    out[DAYS[k]] = list.map((p, i) => ({ start: p.s, stop: (list[i + 1] || next || p).s, title: p.t, desc: p.d || null, image: abs(p.i) }));
  }
  return out;
}

async function listRows(c) {
  const { results } = await c.db.prepare('SELECT id, live_id, name, updated FROM epg_manual ORDER BY name').all();
  return results.map((r) => ({ id: r.id, liveId: r.live_id, name: r.name, updated: r.updated }));
}

export async function epgmanList(c, full) {
  if (full) {
    const { results } = await c.db.prepare('SELECT id, live_id, name, grid, updated FROM epg_manual').all();
    return { tz: TZ, channels: results.map((r) => ({ id: r.id, liveId: r.live_id, name: r.name, updated: r.updated, grid: toGuide(JSON.parse(r.grid), c.origin) })) };
  }
  if (!memo.list || Date.now() - memo.at > 60_000) memo = { at: Date.now(), list: await listRows(c) };
  return { tz: TZ, channels: memo.list };
}

export async function epgmanFile(c, id) {
  const hit = fileMemo.get(id);
  if (hit && Date.now() - hit.at < 60_000) return hit;
  const r = await c.db.prepare('SELECT id, name, grid, updated FROM epg_manual WHERE id = ?').bind(id).first();
  if (!r) return null;
  const text = JSON.stringify({ id: r.id, name: r.name, source: 'manual', sources: ['manual'], tz: TZ, updated: new Date(r.updated).toISOString(), grid: toGuide(JSON.parse(r.grid), c.origin) });
  const v = { at: Date.now(), text, etag: `"m${r.updated}"` };
  fileMemo.set(id, v);
  return v;
}

export async function epgmanImage(c, n, ver) {
  let img = imgMemo.get(n);
  if (!img || (ver && img.updated !== ver)) {
    const row = await c.db.prepare('SELECT type, data, updated FROM epg_manual_imgs WHERE id = ?').bind(n).first();
    if (!row) return new Response('Sin imagen', { status: 404, headers: { 'Cache-Control': 'no-store' } });
    img = { type: row.type, bin: Uint8Array.from(atob(row.data), (ch) => ch.charCodeAt(0)), updated: Number(row.updated) };
    if (imgMemo.size >= 30) imgMemo.delete(imgMemo.keys().next().value);
    imgMemo.set(n, img);
  }
  const exact = ver && img.updated === ver;
  return new Response(img.bin, { headers: { 'Content-Type': img.type, 'Cache-Control': exact ? 'public, max-age=31536000, immutable' : 'no-cache', 'Access-Control-Allow-Origin': '*' } });
}

function forget(id) { memo.list = null; fileMemo.delete(id); imgMemo.clear(); }

export async function epgmanAdmin(c, body) {
  const ok = (b) => ({ status: 200, body: b });
  const bad = (msg) => ({ status: 400, body: { error: 'bad_request', message: msg } });
  if (!body || typeof body !== 'object') return bad('Falta el cuerpo');
  try {
    switch (body.action) {
      case 'list':
        return ok({ channels: await listRows(c) });
      case 'get': {
        const r = await c.db.prepare('SELECT id, live_id, name, grid, updated FROM epg_manual WHERE id = ?').bind(String(body.id || '')).first();
        if (!r) return { status: 404, body: { error: 'not_found', message: 'No existe esa guía' } };
        return ok({ id: r.id, liveId: r.live_id, name: r.name, grid: JSON.parse(r.grid), updated: r.updated });
      }
      case 'save': {
        const name = String(body.name || '').trim().slice(0, 80);
        if (!name) return bad('Falta el nombre');
        const grid = cleanGrid(body.grid);
        const liveId = Number(body.liveId) || null;
        let id = slug(body.id);
        if (!id) {
          id = slug(name) || `canal-${liveId || Date.now()}`;
          if (await c.db.prepare('SELECT 1 FROM epg_manual WHERE id = ?').bind(id).first()) id = `${id}-${Date.now().toString(36)}`;
        }
        const now = Date.now();
        // Fotos de esta guía que ya no usa ningún programa: se borran (en el mismo lote)
        const used = new Set(DAYS.flatMap((d) => grid[d].map((p) => /^\/v1\/epgman\/img\/(\d+)/.exec(p.i)?.[1]).filter(Boolean)));
        const keep = [...used].map(Number);
        await c.db.batch([
          c.db.prepare('INSERT INTO epg_manual (id, live_id, name, grid, updated) VALUES (?, ?, ?, ?, ?) ON CONFLICT(id) DO UPDATE SET live_id = excluded.live_id, name = excluded.name, grid = excluded.grid, updated = excluded.updated')
            .bind(id, liveId, name, JSON.stringify(grid), now),
          ...(keep.length ? [c.db.prepare(`UPDATE epg_manual_imgs SET chan = ? WHERE id IN (${keep.map(() => '?').join(',')})`).bind(id, ...keep)] : []),
          c.db.prepare(`DELETE FROM epg_manual_imgs WHERE chan = ? AND id NOT IN (${keep.length ? keep.map(() => '?').join(',') : 'NULL'})`).bind(id, ...keep),
        ]);
        forget(id);
        return ok({ id, updated: now });
      }
      case 'remove': {
        const id = String(body.id || '');
        await c.db.batch([
          c.db.prepare('DELETE FROM epg_manual WHERE id = ?').bind(id),
          c.db.prepare('DELETE FROM epg_manual_imgs WHERE chan = ?').bind(id),
        ]);
        forget(id);
        return ok({ removed: id });
      }
      case 'image': {
        const id = slug(body.id) || 'nueva';
        const m = /^data:(image\/(?:jpeg|webp|png));base64,([A-Za-z0-9+/=]+)$/.exec(String(body.data || ''));
        if (!m) return bad('La imagen debe ser JPEG, WebP o PNG');
        if (m[2].length > 400_000) return bad('La imagen es muy grande (máximo ~300 KB)');
        const now = Date.now();
        const r = await c.db.prepare('INSERT INTO epg_manual_imgs (chan, type, data, updated) VALUES (?, ?, ?, ?) RETURNING id').bind(id, m[1], m[2], now).first();
        return ok({ url: `/v1/epgman/img/${r.id}?v=${now}`, full: `${c.origin}/v1/epgman/img/${r.id}?v=${now}` });
      }
      default:
        return bad('Acción desconocida');
    }
  } catch (e) {
    return bad(e.message || String(e));
  }
}
