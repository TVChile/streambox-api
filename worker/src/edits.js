// Cambios a mano de un título (pedido del usuario, 19-11): desde /mifuente se busca una película o serie y se le
// cambia el nombre, la sinopsis, el póster, el fondo o el logo (subiendo una imagen o pegando su dirección). La API los
// pone encima de los datos originales en la ficha, las filas y la búsqueda.
//
// Consumo (REGLA 1): son pocos títulos, así que TODOS los cambios viven en memoria 5 min por instancia (1 lectura de
// la tabla chica, sin imágenes). Un título sin cambios: 0 lecturas. Guardar: 1–2 escrituras. Las imágenes subidas se
// entregan con versión (?v=) y caché de un año: cada equipo las baja una vez.

import { getDetails } from './catalog.js';

const TTL_MS = 5 * 60 * 1000;
const KINDS = ['poster', 'background', 'logo'];
let memo = null; // { at, map: Map<"type:id", fila> }
const imgMemo = new Map(); // "type:id:kind" → { mime, bin, updated }

async function all(c) {
  if (memo && Date.now() - memo.at < TTL_MS) return memo.map;
  const { results } = await c.db.prepare('SELECT type, id, name, overview, poster, background, logo, updated FROM title_edits').all().catch(() => ({ results: [] }));
  memo = { at: Date.now(), map: new Map(results.map((r) => [r.id, r])) };
  return memo.map;
}

// Al guardar se lee la fila directo de D1 (1 lectura): la memoria de esta instancia puede estar atrasada (otra
// instancia guardó hace poco) y con eso se intentaba crear de nuevo una fila que ya existía (error UNIQUE, 19-11)
const rowOf = (c, type, id) =>
  c.db.prepare('SELECT type, id, name, overview, poster, background, logo, updated FROM title_edits WHERE type = ? AND id = ?').bind(type, id).first();
// El tipo real del título: el pedido o, si su ficha no existe así, el otro (ej. «Chespirito, El niño que somos»: el
// buscador de Cinemeta la lista como serie pero su ficha es de película). 0–1 fichas más (en caché)
async function realType(c, type, id) {
  const d = await getDetails(c, type, id);
  if (d) return { type, d };
  const other = type === 'series' ? 'movie' : 'series';
  const d2 = await getDetails(c, other, id);
  return d2 ? { type: other, d: d2 } : null;
}

// Dirección completa de una imagen subida, con la clave pública (la de config.js): la app la carga como cualquier imagen
function imgUrl(c, r, kind) {
  const key = c.cfg?.apiKey ? `&key=${encodeURIComponent(c.cfg.apiKey)}` : '';
  return `${c.origin || ''}/v1/edit/img/${r.type}/${r.id}/${kind}?v=${r.updated}${key}`;
}
const pic = (c, r, kind) => (r[kind] === 'up' ? imgUrl(c, r, kind) : r[kind] || null);

/** Lo cambiado de un título (o null): { name, overview, poster, background, logo } con direcciones listas. */
export async function editOf(c, type, id) {
  const r = (await all(c)).get(id); // por id: el tipo puede no coincidir (Cinemeta lista algunas películas como series)
  if (!r) return null;
  return { name: r.name || null, overview: r.overview || null, poster: pic(c, r, 'poster'), background: pic(c, r, 'background'), logo: pic(c, r, 'logo') };
}

/** La ficha con los cambios encima (copia: la original vive en la caché). */
export async function withEdit(c, d) {
  if (!d) return d;
  const e = await editOf(c, d.type, d.id);
  if (!e) return d;
  const out = { ...d, edited: true };
  if (e.name) out.title = e.name;
  if (e.overview) out.overview = e.overview;
  if (e.poster) out.poster = e.poster;
  if (e.logo) out.logo = e.logo;
  // El fondo elegido a mano manda sobre todo: backPick (la app lo usa y no elige otro) y sin otros candidatos
  if (e.background) { out.backdrop = e.background; out.backPick = e.background; out.backdrops = []; }
  return out;
}

/** Filas, catálogos y búsqueda: nombre y póster cambiados. 0 lecturas si no hay cambios (memoria). */
export async function withEdits(c, items) {
  if (!items?.length) return items || [];
  const map = await all(c);
  if (!map.size) return items;
  return items.map((i) => {
    const r = map.get(i.id);
    if (!r) return i;
    const out = { ...i };
    if (r.name) { out.title = r.name; if ('name' in i) out.name = r.name; }
    const p = pic(c, r, 'poster');
    if (p) out.poster = p;
    return out;
  });
}

// GET /v1/edit/img/:type/:id/:kind?v=…: la imagen subida (en memoria hasta 30). Con la versión exacta, caché de un año
export async function editImage(c, type, id, kind, ver = 0) {
  if (!KINDS.includes(kind)) return new Response('No', { status: 404 });
  const key = `${type}:${id}:${kind}`;
  let img = imgMemo.get(key);
  if (!img || (ver && img.updated !== ver)) {
    const row = await c.db.prepare('SELECT mime, data, updated FROM title_edit_imgs WHERE type = ? AND id = ? AND kind = ?').bind(type, id, kind).first();
    if (!row) { imgMemo.delete(key); return new Response('Sin imagen', { status: 404, headers: { 'Cache-Control': 'no-store' } }); }
    img = { mime: row.mime, bin: Uint8Array.from(atob(row.data), (ch) => ch.charCodeAt(0)), updated: Number(row.updated) };
    imgMemo.delete(key);
    if (imgMemo.size >= 30) imgMemo.delete(imgMemo.keys().next().value);
    imgMemo.set(key, img);
  }
  const exact = ver && img.updated === ver;
  return new Response(img.bin, { headers: { 'Content-Type': img.mime, 'Cache-Control': exact ? 'public, max-age=31536000, immutable' : 'no-cache', 'Access-Control-Allow-Origin': '*' } });
}

// ---------- Acciones de /mifuente ----------

const titleKey = (body) => {
  const type = body.type === 'series' ? 'series' : 'movie';
  const id = String(body.id || '');
  if (!/^tt\d{5,}$/.test(id)) throw new Error('Elige el título');
  return { type, id };
};
const text = (s, max) => String(s ?? '').replace(/[\u0000-\u0008\u000b-\u001f]/g, ' ').trim().slice(0, max) || null;
const httpUrl = (s) => {
  const u = String(s ?? '').trim();
  if (!u) return null;
  if (u === 'up') return 'up';
  if (!/^https:\/\/[^\s]+$/i.test(u) || u.length > 600) throw new Error('La dirección de la imagen debe empezar con https://');
  return u;
};
const MAX_IMG = { poster: 400_000, background: 600_000, logo: 300_000 };

export const editActions = {
  // Lo original (de la ficha en caché) y lo cambiado, para llenar el formulario. Casi siempre 0 subpeticiones
  async editGet(c, body) {
    const k = titleKey(body);
    const found = await realType(c, k.type, k.id);
    if (!found) throw new Error('No encontré la ficha de ese título');
    const { type, d } = found;
    const id = k.id;
    const r = (await rowOf(c, type, id)) || null;
    const tmdb = (p) => `https://image.tmdb.org/t/p/w1280${p}`;
    return {
      type, // el tipo real (la página guarda con este)
      original: { name: d.title, overview: d.overview, poster: d.poster, background: d.backPick || d.backdrop, logo: d.logo },
      edit: r ? { name: r.name, overview: r.overview, poster: pic(c, r, 'poster'), background: pic(c, r, 'background'), logo: pic(c, r, 'logo'), up: Object.fromEntries(KINDS.map((k) => [k, r[k] === 'up'])) } : null,
      // Para elegir con un toque: los fondos que ya trae la ficha (TMDB + Cinemeta)
      backgrounds: [...new Set([`https://images.metahub.space/background/medium/${id}/img`, d.backdrop, ...(d.backdrops || []).map(tmdb)].filter(Boolean))],
    };
  },

  // Guarda nombre, sinopsis y las direcciones de las imágenes (vacío = lo original). 1 escritura
  async editSave(c, body) {
    const { type, id } = titleKey(body);
    const cur = await rowOf(c, type, id);
    const row = {
      name: text(body.name, 200), overview: text(body.overview, 2000),
      poster: httpUrl(body.poster), background: httpUrl(body.background), logo: httpUrl(body.logo),
    };
    // 'up' solo si de verdad hay una imagen subida
    for (const k of KINDS) if (row[k] === 'up' && cur?.[k] !== 'up') row[k] = null;
    const now = Date.now();
    const stmts = [];
    if (!Object.values(row).some(Boolean)) {
      stmts.push(c.db.prepare('DELETE FROM title_edits WHERE type = ? AND id = ?').bind(type, id));
      stmts.push(c.db.prepare('DELETE FROM title_edit_imgs WHERE type = ? AND id = ?').bind(type, id));
    } else {
      stmts.push(c.db.prepare('INSERT OR REPLACE INTO title_edits (type, id, name, overview, poster, background, logo, updated) VALUES (?, ?, ?, ?, ?, ?, ?, ?)')
        .bind(type, id, row.name, row.overview, row.poster, row.background, row.logo, now));
      // Imágenes subidas que ya no se usan: se borran
      for (const k of KINDS) if (cur?.[k] === 'up' && row[k] !== 'up') stmts.push(c.db.prepare('DELETE FROM title_edit_imgs WHERE type = ? AND id = ? AND kind = ?').bind(type, id, k));
    }
    await c.db.batch(stmts);
    memo = null;
    for (const k of KINDS) imgMemo.delete(`${type}:${id}:${k}`);
    return { ok: true };
  },

  // Sube una imagen ya achicada por el navegador (data:image/…;base64,…) y la deja en uso. 2 escrituras en lote
  async editImage(c, body) {
    const { type, id } = titleKey(body);
    const kind = String(body.kind || '');
    if (!KINDS.includes(kind)) throw new Error('Tipo de imagen desconocido');
    const m = /^data:(image\/(?:jpeg|webp|png));base64,([A-Za-z0-9+/=]+)$/.exec(String(body.data || ''));
    if (!m) throw new Error('Imagen no válida');
    if (m[2].length * 0.75 > MAX_IMG[kind]) throw new Error('La imagen es muy pesada');
    const now = Date.now();
    // Crea la fila o, si ya existe, solo marca esa imagen como subida (sin depender de la memoria)
    await c.db.batch([
      c.db.prepare('INSERT OR REPLACE INTO title_edit_imgs (type, id, kind, mime, data, updated) VALUES (?, ?, ?, ?, ?, ?)').bind(type, id, kind, m[1], m[2], now),
      c.db.prepare(`INSERT INTO title_edits (type, id, ${kind}, updated) VALUES (?, ?, 'up', ?) ON CONFLICT (type, id) DO UPDATE SET ${kind} = 'up', updated = excluded.updated`).bind(type, id, now),
    ]);
    memo = null;
    imgMemo.delete(`${type}:${id}:${kind}`);
    return { ok: true, url: imgUrl(c, { type, id, updated: now }, kind) };
  },
};
