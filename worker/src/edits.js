// Cambios a mano de un título (pedido del usuario, 19-11): desde /mifuente se busca una película o serie y se le
// cambia el nombre, la sinopsis, el póster, el fondo o el logo (subiendo una imagen o pegando su dirección). La API los
// pone encima de los datos originales en la ficha, las filas y la búsqueda.
//
// Consumo (REGLA 1): son pocos títulos, así que TODOS los cambios viven en memoria 5 min por instancia (1 lectura:
// la copia en una fila, snap.js; sin imágenes). Un título sin cambios: 0 lecturas. Guardar: 1–2 escrituras. Las imágenes subidas se
// entregan con versión (?v=) y caché de un año: cada equipo las baja una vez.

import { GENERIC_EPISODE, getDetails, tmdbGet, tmdbPng } from './catalog.js';
import { withDisney } from './disney.js';
import { RECENT_KEY } from './epmap.js';
import { snapDrop, snapGet, snapRows } from './snap.js';

const TTL_MS = 5 * 60 * 1000;
const KINDS = ['poster', 'background', 'logo', 'keyart']; // keyart (15-12): carátula vertical sin texto del carrusel del celular
let memo = null; // { at, map: Map<"type:id", fila> }
const imgMemo = new Map(); // "type:id:kind" → { mime, bin, updated }

// 21-11 (pedido del usuario: «he cambiado los metadatos y no se ve reflejado en la app, quiero que se vea de inmediato»):
// la memoria de 5 min de OTRAS instancias quedaba atrasada. Al guardar se anota una versión (state 'editsv') y cada
// instancia la revisa como mucho cada 15 s (1 lectura de 1 fila): si cambió, vuelve a leer los cambios
const CHECK_MS = 15 * 1000;
async function all(c, must = false) {
  const now = Date.now();
  if (memo && now - memo.at < TTL_MS) {
    if (now - memo.checked < CHECK_MS) return memo.map;
    const v = await c.db.prepare("SELECT value FROM state WHERE key = 'editsv'").first('value').catch(() => memo.v);
    memo.checked = now;
    if (String(v ?? '') === String(memo.v ?? '')) return memo.map;
  }
  // 31-12: si la base falla NO se recuerda «no hay cambios» (las apps creían que los ~1.400 títulos cambiados habían vuelto a
  // lo original y borraban sus fichas guardadas: Los Simpson no abría): sigue lo que se sabía y /v1/edits responde error
  let got;
  try {
    // Todo en un viaje; los cambios vienen en UNA fila (snap.js; antes ~800 lecturas por carga)
    const [snap, ver, recent] = await c.db.batch([
      snapGet(c.db, 'edits'),
      c.db.prepare("SELECT value FROM state WHERE key = 'editsv'"),
      // 12-12: series a las que les cambió la numeración de capítulos (epmap.js): van en /v1/edits (1 lectura más)
      c.db.prepare('SELECT value FROM kv WHERE key = ?').bind(RECENT_KEY),
    ]);
    const rows = await snapRows(c.db, 'edits', snap.results?.[0]);
    got = [
      rows.map(([type, id, name, overview, poster, background, logo, keyart, updated]) => ({ type, id, name, overview, poster, background, logo, keyart, updated })),
      ver.results?.[0]?.value ?? null, recent.results?.[0]?.value ?? null,
    ];
  } catch (e) {
    if (memo) return memo.map;
    if (must) throw e;
    return new Map();
  }
  const [results, v, ren] = got;
  let renumbered = {};
  try { renumbered = ren ? JSON.parse(ren) : {}; } catch { /* vacío */ }
  memo = { at: now, checked: now, v, map: new Map(results.map((r) => [r.id, r])), renumbered };
  return memo.map;
}
const bumpVersion = (c, now) => c.db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('editsv', ?)").bind(String(now));

/** Versión de los cambios de /mifuente (para la memoria del inicio ya armado: un cambio la invalida en ≤ 15 s). */
export async function editsVersion(c) {
  await all(c);
  return String(memo?.v ?? '');
}

/** GET /v1/edits: qué títulos tienen cambios y cuándo (la app borra lo que tenga guardado de los que cambiaron). */
export async function editsIndex(c) {
  const map = await all(c, true);
  const items = {};
  for (const r of map.values()) items[r.id] = r.updated;
  // Series renumeradas (12-12): la app borra su ficha guardada y, desde la 1.9.433, lo guardado para reproducirlas
  for (const [id, at] of Object.entries(memo?.renumbered || {})) items[id] = Math.max(items[id] || 0, at);
  // 14-12 (pedido del usuario): títulos sacados de la API por un rato (TITULOS_OCULTOS). Las apps no los muestran en
  // Continuar viendo pero no los borran: al volver aparecen donde estaban. 0 lecturas (de la configuración)
  return { v: memo?.v ?? null, items, hidden: c.cfg.hiddenTitles };
}

// Al guardar se lee la fila directo de D1 (1 lectura): la memoria de esta instancia puede estar atrasada (otra
// instancia guardó hace poco) y con eso se intentaba crear de nuevo una fila que ya existía (error UNIQUE, 19-11)
const rowOf = (c, type, id) =>
  c.db.prepare('SELECT type, id, name, overview, poster, background, logo, keyart, updated FROM title_edits WHERE type = ? AND id = ?').bind(type, id).first();
// El tipo real del título: el pedido o, si su ficha no existe así, el otro (ej. «Chespirito, El niño que somos»: el
// buscador de Cinemeta la lista como serie pero su ficha es de película). 0–1 fichas más (en caché)
async function realType(c, type, id) {
  const d = await getDetails(c, type, id);
  if (d) return { type, d };
  const other = type === 'series' ? 'movie' : 'series';
  const d2 = await getDetails(c, other, id);
  return d2 ? { type: other, d: d2 } : null;
}

// Opciones para elegir con un toque (pedido del usuario: «en las portadas igual debería poder elegirse de varias como
// en el background»): pósters, fondos y logos que TMDB tiene del título, en español primero. Solo al abrir el
// formulario de /mifuente: 2 subpeticiones (buscar el id de TMDB + sus imágenes); en memoria 1 h por instancia
const choiceMemo = new Map();
async function tmdbChoices(c, type, id) {
  const k = `${type}:${id}`;
  const hit = choiceMemo.get(k);
  if (hit && Date.now() - hit.at < 3600_000) return hit.v;
  const empty = { posters: [], backdrops: [], logos: [], keyarts: [] };
  if (!c.cfg.tmdbKey) return empty;
  // Los de videoapi.la ya traen el número de TMDB en el id (1 subpetición menos)
  const va = VA_EDIT_ID.exec(id);
  let tmdb = va ? Number(va[2]) : 0;
  const kind = va ? (va[1] === 'movie' ? 'movie' : 'tv') : type === 'series' ? 'tv' : 'movie';
  if (!va) {
    const found = await tmdbGet(c, `/find/${id}`, { external_source: 'imdb_id' });
    tmdb = (type === 'series' ? found?.tv_results : found?.movie_results)?.[0]?.id || 0;
  }
  if (!tmdb) return empty;
  // Las novelas de videoapi.la (turcas, indias…) suelen tener sus imágenes solo en su idioma: ahí, todas
  const img = await tmdbGet(c, `/${kind}/${tmdb}/images`, va ? {} : { include_image_language: 'es,en,null,xx' });
  const rank = (l) => (l === 'es' ? 0 : l === 'en' ? 1 : 2);
  const pick = (list, n) => (list || []).filter((x) => x.file_path)
    .sort((a, b) => rank(a.iso_639_1) - rank(b.iso_639_1) || (b.vote_average || 0) - (a.vote_average || 0)).slice(0, n);
  const v = {
    posters: pick(img?.posters, 16).map((x) => `https://image.tmdb.org/t/p/w500${x.file_path}`),
    // Fondos: primero los sin texto (iso_639_1 nulo), que no chocan con el logo
    backdrops: (img?.backdrops || []).filter((x) => x.file_path && (x.aspect_ratio || 1.78) > 1.6)
      .sort((a, b) => (a.iso_639_1 ? 1 : 0) - (b.iso_639_1 ? 1 : 0) || (b.vote_average || 0) - (a.vote_average || 0))
      .slice(0, 16).map((x) => `https://image.tmdb.org/t/p/w1280${x.file_path}`),
    // 15-12: carátulas verticales SIN texto (sin idioma) para el carrusel del celular
    keyarts: (img?.posters || []).filter((x) => x.file_path && (!x.iso_639_1 || x.iso_639_1 === 'xx'))
      .sort((a, b) => (b.vote_average || 0) - (a.vote_average || 0)).slice(0, 16).map((x) => `https://image.tmdb.org/t/p/w780${x.file_path}`),
    logos: pick(img?.logos, 12).map((x) => tmdbPng(`https://image.tmdb.org/t/p/w500${x.file_path}`)), // 07-12: los SVG como PNG
  };
  if (choiceMemo.size > 50) choiceMemo.delete(choiceMemo.keys().next().value);
  choiceMemo.set(k, { at: Date.now(), v });
  return v;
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
  return { name: r.name || null, overview: r.overview || null, poster: pic(c, r, 'poster'), background: pic(c, r, 'background'), logo: pic(c, r, 'logo'), keyart: pic(c, r, 'keyart') };
}

/** La ficha con los cambios encima (copia: la original vive en la caché). */
// 29-12 (el usuario con «Harry Potter» de HBO: «esos capítulos aún no salen y se llaman todos igual»): un capítulo que
// todavía no se estrena no se entrega (REGLA 2); aparece solo el día de su estreno, sin rearmar la ficha. Los sin fecha
// ni nombre que siguen a uno por estrenar, tampoco. Uno ya estrenado que aún se llama «TBA» sale como «Episodio N»
export function airedOnly(d, now = Date.now()) {
  if (!d?.seasons?.length) return d;
  let future = false, changed = false;
  const coming = [];
  const seasons = [];
  for (const s of d.seasons) {
    const eps = [];
    for (const e of s.episodes || []) {
      // Cinemeta pone «04:00 UTC» (o 05:00) a lo que solo tiene día: es la medianoche UTC de ese día, o sea la noche
      // anterior en América, que es cuando de verdad se estrena (comprobado con Harry Potter y Los Simpson)
      let at = Date.parse(e.released || '');
      const h = /T0([45]):00:00/.exec(e.released || '');
      if (h) at -= Number(h[1]) * 3600e3;
      const generic = !e.title || GENERIC_EPISODE.test(e.title);
      if (at > now || (Number.isNaN(at) && future && generic)) {
        future = changed = true;
        if (at > now && s.number > 0) coming.push({ season: s.number, episode: e.episode, title: generic ? null : e.title, at });
        continue;
      }
      const name = generic ? `Episodio ${e.episode}` : e.title;
      if (name !== e.title) changed = true;
      eps.push(name !== e.title ? { ...e, title: name } : e);
    }
    if (eps.length) seasons.push({ ...s, episodes: eps });
  }
  // Si no quedara ninguno (fechas malas), se deja como estaba
  if (!changed || !seasons.length) return d;
  const out = { ...d, seasons };
  const next = soonOf(coming, seasons, now);
  if (next) out.soon = next;
  return out;
}

// 29-12 («deberían aparecer pero como próximamente»; de las demos eligió «como Apple TV»): el próximo capítulo va APARTE
// (`soon`, nunca entre los episodios: las apps de antes lo reproducirían), con los textos listos para mostrar: una línea
// para arriba («Un episodio nuevo cada domingo») y la tarjeta del final de la lista. Solo si faltan 120 días o menos.
const clDay = new Intl.DateTimeFormat('es-CL', { timeZone: 'America/Santiago', weekday: 'long', day: 'numeric', month: 'long' });
function soonOf(coming, seasons, now) {
  coming.sort((a, b) => a.at - b.at || a.season - b.season || a.episode - b.episode);
  const n = coming[0];
  if (!n || n.at - now > 120 * 86400e3) return null;
  const p = Object.fromEntries(clDay.formatToParts(n.at).map((x) => [x.type, x.value]));
  const day = `${p.weekday} ${p.day} de ${p.month}`;
  const premiere = !seasons.some((s) => s.number === n.season);
  const same = coming.filter((x) => x.season === n.season && Math.abs(x.at - n.at) < 12 * 3600e3).length > 1;
  const weekly = !same && n.at - now < 8 * 86400e3 && coming.some((x) => x.season === n.season && Math.abs(x.at - n.at - 7 * 86400e3) < 12 * 3600e3);
  return {
    season: n.season, episode: n.episode, at: n.at,
    title: premiere ? `Temporada ${n.season}` : n.title || `Episodio ${n.episode}`,
    day: day[0].toUpperCase() + day.slice(1),
    line: premiere ? `La temporada ${n.season} llega el ${day}` : weekly ? `Un episodio nuevo cada ${p.weekday}` : same ? `Nuevos episodios el ${day}` : `Nuevo episodio el ${day}`,
  };
}

export async function withEdit(c, d) {
  if (!d) return d;
  d = airedOnly(d);
  // 05-12: lo pendiente de traducir (translate.js) no viaja a la app (son los textos de origen)
  // 12-12: si quedó algo por traducir, la app lo sabe (`pend`): no la guarda como lista y la vuelve a pedir en unos
  // segundos (la traducción se hace de fondo y tarda poco)
  if (d.trPending || d.trTitle) { const pend = Boolean(d.trPending?.length); d = { ...d }; delete d.trPending; delete d.trTitle; if (pend) d.pend = true; }
  // 07-12: logo de TMDB guardado como SVG → el mismo como PNG (también en las fichas por adelantado, /v1/details)
  if (d.logo && tmdbPng(d.logo) !== d.logo) d = { ...d, logo: tmdbPng(d.logo) };
  // 09-12: fondo, logo y descripción de Disney+ si el título está ahí (disney.js); lo cambiado a mano manda igual
  d = await withDisney(c, d);
  const e = await editOf(c, d.type, d.id);
  if (!e) return d;
  const out = { ...d, edited: true };
  if (e.name) out.title = e.name;
  if (e.overview) out.overview = e.overview;
  if (e.poster) out.poster = e.poster;
  // 15-12: la carátula vertical sin texto (keyArt) se deja aunque se haya cambiado el póster o el fondo: es para la
  // portada y la ficha del celular, donde un póster con letras o un fondo ancho recortado se ven mal (lo pidió el usuario)
  if (e.keyart) out.keyArt = e.keyart; // 15-12: puesta a mano en /mifuente (carrusel y ficha del celular)
  if (e.logo) { out.logo = tmdbPng(e.logo); out.logos = []; delete out.logoDark; } // el puesto a mano manda (un SVG de TMDB, como PNG: 07-12)
  // El fondo elegido a mano manda sobre todo: backPick (la app lo usa y no elige otro) y sin otros candidatos
  if (e.background) { out.backdrop = e.background; out.backPick = e.background; out.backdrops = []; }
  return out;
}

/** Filas, catálogos y búsqueda: nombre y póster cambiados. 0 lecturas si no hay cambios (memoria). */
export async function withEdits(c, items) {
  if (!items?.length) return items || [];
  // 29-12: lo de TITULOS_OCULTOS tampoco sale en filas, búsqueda ni sugerencias
  if (c.cfg?.hiddenTitles?.length) items = items.filter((i) => !c.cfg.hiddenTitles.includes(i.id));
  const map = await all(c);
  if (!map.size) return items;
  return items.map((i) => {
    const r = map.get(i.id);
    if (!r) return i;
    const out = { ...i };
    if (r.name) { out.title = r.name; if ('name' in i) out.name = r.name; }
    const p = pic(c, r, 'poster');
    if (p) { out.poster = p; out.posterEdited = true; } // la app usa este en vez del oficial de Cinemeta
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
  // 02-12 (el usuario: «Amor y prejuicio» no aparecía): también los títulos de videoapi.la, que no tienen id de IMDb
  // (va-novel-233943…): la app los muestra con ese id y los cambios se guardan y se aplican por id
  if (!/^tt\d{5,}$/.test(id) && !VA_EDIT_ID.test(id)) throw new Error('Elige el título');
  return { type, id };
};
const VA_EDIT_ID = /^va-(movie|tv|anime|novel|wwe)-(\d+)$/;
const text = (s, max) => String(s ?? '').replace(/[\u0000-\u0008\u000b-\u001f]/g, ' ').trim().slice(0, max) || null;
const httpUrl = (s) => {
  const u = String(s ?? '').trim();
  if (!u) return null;
  if (u === 'up') return 'up';
  if (!/^https:\/\/[^\s]+$/i.test(u) || u.length > 600) throw new Error('La dirección de la imagen debe empezar con https://');
  return u;
};
const MAX_IMG = { poster: 400_000, background: 600_000, logo: 300_000, keyart: 500_000 };

export const editActions = {
  // Lo original (de la ficha en caché) y lo cambiado, para llenar el formulario. Casi siempre 0 subpeticiones
  async editGet(c, body) {
    const k = titleKey(body);
    let found = await realType(c, k.type, k.id).catch(() => null);
    // 10-12: un título de videoapi.la que TMDB borró no tiene ficha: se edita igual con el nombre y el póster
    // que mostró el buscador de la página
    if (!found && VA_EDIT_ID.test(k.id) && body.fbTitle) found = { type: k.type, d: { title: text(body.fbTitle, 200), poster: /^https:\/\//.test(body.fbPoster || '') ? String(body.fbPoster).slice(0, 600) : null } };
    if (!found) throw new Error('No encontré la ficha de ese título');
    const { type, d } = found;
    const id = k.id;
    const [r, ch] = await Promise.all([rowOf(c, type, id).then((x) => x || null), tmdbChoices(c, type, id).catch(() => ({ posters: [], backdrops: [], logos: [], keyarts: [] }))]);
    const tmdb = (p) => `https://image.tmdb.org/t/p/w1280${p}`;
    const meta = (k, size = 'medium') => (/^tt/.test(id) ? `https://images.metahub.space/${k}/${size}/${id}/img` : null); // Cinemeta solo conoce ids de IMDb
    return {
      type, // el tipo real (la página guarda con este)
      original: { name: d.title, overview: d.overview, poster: d.poster, background: d.backPick || d.backdrop, logo: d.logo, keyart: d.keyArt || null },
      edit: r ? { name: r.name, overview: r.overview, poster: pic(c, r, 'poster'), background: pic(c, r, 'background'), logo: pic(c, r, 'logo'), keyart: pic(c, r, 'keyart'), up: Object.fromEntries(KINDS.map((k) => [k, r[k] === 'up'])) } : null,
      // Para elegir con un toque: lo que ya trae la ficha (TMDB + Cinemeta) y lo demás que TMDB tiene del título
      backgrounds: [...new Set([meta('background'), d.backdrop, ...(d.backdrops || []).map(tmdb), ...ch.backdrops].filter(Boolean))].slice(0, 20),
      posters: [...new Set([d.poster?.replace('/poster/small/', '/poster/medium/'), meta('poster'), ...ch.posters].filter(Boolean))].slice(0, 20),
      logos: [...new Set([d.logo, meta('logo'), ...ch.logos].filter(Boolean))].slice(0, 16),
      keyarts: [...new Set([d.keyArt, ...(ch.keyarts || [])].filter(Boolean))].slice(0, 20),
    };
  },

  // Guarda nombre, sinopsis y las direcciones de las imágenes (vacío = lo original). 1 escritura
  async editSave(c, body) {
    const { type, id } = titleKey(body);
    const cur = await rowOf(c, type, id);
    const row = {
      name: text(body.name, 200), overview: text(body.overview, 2000),
      poster: httpUrl(body.poster), background: httpUrl(body.background), logo: httpUrl(body.logo), keyart: httpUrl(body.keyart),
    };
    // 'up' solo si de verdad hay una imagen subida
    for (const k of KINDS) if (row[k] === 'up' && cur?.[k] !== 'up') row[k] = null;
    const now = Date.now();
    const stmts = [];
    if (!Object.values(row).some(Boolean)) {
      stmts.push(c.db.prepare('DELETE FROM title_edits WHERE type = ? AND id = ?').bind(type, id));
      stmts.push(c.db.prepare('DELETE FROM title_edit_imgs WHERE type = ? AND id = ?').bind(type, id));
    } else {
      stmts.push(c.db.prepare('INSERT OR REPLACE INTO title_edits (type, id, name, overview, poster, background, logo, keyart, updated) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)')
        .bind(type, id, row.name, row.overview, row.poster, row.background, row.logo, row.keyart, now));
      // Imágenes subidas que ya no se usan: se borran
      for (const k of KINDS) if (cur?.[k] === 'up' && row[k] !== 'up') stmts.push(c.db.prepare('DELETE FROM title_edit_imgs WHERE type = ? AND id = ? AND kind = ?').bind(type, id, k));
    }
    stmts.push(snapDrop(c.db, 'edits'), bumpVersion(c, now));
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
      snapDrop(c.db, 'edits'),
      bumpVersion(c, now),
    ]);
    memo = null;
    imgMemo.delete(`${type}:${id}:${kind}`);
    return { ok: true, url: imgUrl(c, { type, id, updated: now }, kind) };
  },
};
