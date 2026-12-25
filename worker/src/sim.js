// Canales simulados 24/7 editables desde /tv (migración 0044).
// Mismo formato que public/app/sim/<id>.json para que Android (SimChannel.kt) y LG/Samsung (webos/js/resolve.js)
// funcionen sin cambios ni actualizaciones. La Pages Function /sim/<id>.json consulta aquí primero y, si el canal
// no está en D1 (404), sirve el archivo estático original (heidi.json, candy.json, mundo-natural.json).
//
// Rutas:
//   GET  /v1/sim                  → lista corta de canales en D1 (para /tv y /epg/index.json), 60 s en memoria
//   POST /v1/sim { action, ... }  → administrar: list | get | save | remove
//   GET  /v1/sim/<id>.json        → grilla completa para las apps (con huella ETag / 304)
//   GET  /v1/sim/<id>.epg.json    → guía EPG armada desde la grilla (3 días desde hoy 00:00 en Chile, con ETag / 304)
//
// Consumo (REGLA 1):
//   - Lista y archivos viven 60 s en memoria del Worker (y 60 s en Pages Functions); los 404 también se recuerdan
//     60 s en memoria para no volver a leer D1 por canales estáticos sin editar.
//   - Guardar / borrar: 1 escritura en D1. 0 subpeticiones externas.

import { etagOf } from './cache.js';

const TZ = 'America/Santiago';
const DAYS = 3;
const MEMO_MS = 60_000;
const MAX_ITEMS = 500;
const MAX_JSON_BYTES = 500_000;

let listMemo = { at: 0, list: null, text: null, etag: null };
const fileMemo = new Map(); // id → { at, missing?, text?, etag?, epgText?, epgEtag?, updated? }

const fmt = new Intl.DateTimeFormat('en-CA', { timeZone: TZ, weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const WD = { Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6, Sun: 7 };

function local(ms) {
  const p = Object.fromEntries(fmt.formatToParts(new Date(ms)).map((x) => [x.type, x.value]));
  return { day: WD[p.weekday], hm: `${p.hour}:${p.minute}` };
}

function chileMidnight(now = Date.now()) {
  const { hm } = local(now);
  const [h, m] = hm.split(':').map(Number);
  return Math.floor((now - (h * 60 + m) * 60000) / 60000) * 60000;
}

export function slugSim(s) {
  return String(s || '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9-]+/g, '-')
    .replace(/-+/g, '-')
    .replace(/^-|-$/g, '')
    .slice(0, 40);
}

const isSlug = (s) => /^[a-z0-9-]{1,40}$/.test(String(s || ''));
const cleanLine = (s, max = 200) => String(s ?? '').replace(/[\u0000-\u001f]+/g, ' ').replace(/\s+/g, ' ').trim().slice(0, max);

// Misma lógica que epg/sources/sim.js (sin importar node:fs): arma 3 días desde medianoche de hoy en Chile.
export function buildSimGrid(sched, now = Date.now()) {
  const items = sched.items || [];
  const total = items.reduce((a, x) => a + (Number(x.dur) || 0), 0);
  if (!items.length || !total) return null;
  const from = chileMidnight(now);
  let pos = (((from - sched.epoch) % total) + total) % total;
  let i = 0;
  while (i < items.length - 1 && pos >= items[i].dur) { pos -= items[i].dur; i++; }
  let t = from - pos;
  const end = from + DAYS * 86400000;
  const grid = {};
  for (let n = 0; t < end && n < 1000; n++) {
    const it = items[i];
    const s = local(t);
    const e = local(t + it.dur);
    const title = it.full ? it.t : `T${it.s}:E${it.e} · ${it.t}`;
    const desc = it.full && !it.movie ? `Temporada ${it.s}, episodio ${it.e}.${it.d ? ` ${it.d}` : ''}` : (it.d || null);
    (grid[s.day] ||= []).push({ start: s.hm, stop: e.hm, title, desc, image: it.img || null });
    t += it.dur;
    i = (i + 1) % items.length;
  }
  return grid;
}

function cleanHttpUrl(v, max = 2000) {
  const s = String(v || '').trim();
  if (!s) return '';
  if (s.length > max) throw new Error('Uno de los enlaces es demasiado largo');
  let u;
  try { u = new URL(s); } catch { throw new Error(`Enlace no válido: ${s.slice(0, 80)}`); }
  if (!/^https?:$/.test(u.protocol)) throw new Error(`El enlace debe empezar con https:// o http://: ${s.slice(0, 80)}`);
  return s;
}

function cleanItem(raw, i) {
  const n = i + 1;
  const s = Math.max(0, Math.round(Number(raw?.s ?? 1)));
  const e = Math.max(0, Math.round(Number(raw?.e ?? n)));
  if (!Number.isFinite(s) || !Number.isFinite(e)) throw new Error(`Capítulo ${n}: temporada o número no válido`);
  const t = cleanLine(raw?.t, 160);
  if (!t) throw new Error(`Capítulo ${n}: falta el título`);
  const dur = Math.round(Number(raw?.dur));
  if (!Number.isFinite(dur) || dur <= 0 || dur > 86_400_000) {
    throw new Error(`Capítulo ${n} (${t}): la duración debe ser mayor a 0 y menor a 24 h`);
  }
  const out = { s, e, t, dur };
  const url = cleanHttpUrl(raw?.url, 2000);
  const play = String(raw?.play || '').trim();
  const nm = cleanLine(raw?.nm, 80);
  if (url) out.url = url;
  if (play) {
    if (!play.startsWith('/v1/') || play.length > 300 || /[\s\u0000-\u001f]/.test(play)) {
      throw new Error(`Capítulo ${n} (${t}): la ruta "play" debe empezar con /v1/`);
    }
    out.play = play;
  }
  if (nm) {
    out.nm = nm;
    const ott = String(raw?.ott || '').trim().toLowerCase();
    if (ott === 'pv') out.ott = 'pv';
  }
  if (!out.url && !out.play && !out.nm) {
    throw new Error(`Capítulo ${n} (${t}): pon un enlace de video (url), una ruta de Mi fuente (play) o un id de NetMirror (nm)`);
  }
  const d = cleanLine(raw?.d, 1500);
  if (d) out.d = d;
  const img = cleanHttpUrl(raw?.img, 600);
  if (img) out.img = img;
  if (raw?.full) out.full = true;
  if (raw?.movie) out.movie = true;
  return out;
}

function cleanSim(body) {
  const id = slugSim(body?.id || body?.name);
  if (!isSlug(id)) throw new Error('El identificador debe tener solo letras minúsculas, números o guiones (máximo 40)');
  const name = cleanLine(body?.name, 80);
  if (!name) throw new Error('Ponle un nombre al canal simulado');
  const imdbRaw = String(body?.imdbId ?? body?.imdb_id ?? '').trim();
  const imdbId = imdbRaw ? imdbRaw.toLowerCase() : null;
  if (imdbId && !/^tt\d{5,12}$/.test(imdbId)) throw new Error('El id de IMDb debe ser como tt0070968 (o déjalo vacío)');
  const epochRaw = body?.epoch;
  const epoch = epochRaw === undefined || epochRaw === null || epochRaw === '' ? chileMidnight() : Math.round(Number(epochRaw));
  if (!Number.isFinite(epoch) || epoch <= 0) throw new Error('La fecha y hora de inicio no es válida');
  if (!Array.isArray(body?.items) || !body.items.length) throw new Error('Agrega al menos un capítulo');
  if (body.items.length > MAX_ITEMS) throw new Error(`Demasiados capítulos (máximo ${MAX_ITEMS})`);
  const items = body.items.map((raw, i) => cleanItem(raw, i));
  const itemsJson = JSON.stringify(items);
  if (itemsJson.length > MAX_JSON_BYTES) throw new Error('La lista de capítulos es muy grande (máximo ~500 KB)');
  return { id, name, imdbId, epoch, items, itemsJson };
}

function forget(id) {
  listMemo = { at: 0, list: null, text: null, etag: null };
  if (id) fileMemo.delete(id);
  else fileMemo.clear();
}

function summarizeRow(r) {
  let items = [];
  try { items = JSON.parse(r.items); } catch { items = []; }
  const totalMs = items.reduce((a, x) => a + (Number(x.dur) || 0), 0);
  return {
    id: r.id,
    name: r.name,
    imdbId: r.imdb_id || null,
    epoch: Number(r.epoch),
    count: items.length,
    totalMs,
    updated: Number(r.updated),
  };
}

async function listSummary(c, fresh = false) {
  if (!fresh && listMemo.list && Date.now() - listMemo.at < MEMO_MS) return listMemo;
  const { results } = await c.db
    .prepare('SELECT id, name, imdb_id, epoch, items, updated FROM sim_channels ORDER BY name')
    .all();
  const list = results.map(summarizeRow);
  const text = JSON.stringify({ tz: TZ, channels: list });
  listMemo = { at: Date.now(), list, text, etag: etagOf(text) };
  return listMemo;
}

export async function simListText(c) {
  return listSummary(c, false);
}

async function loadRow(c, id) {
  const now = Date.now();
  const hit = fileMemo.get(id);
  if (hit && now - hit.at < MEMO_MS) return hit;
  const r = await c.db
    .prepare('SELECT id, name, imdb_id, epoch, items, updated FROM sim_channels WHERE id = ?')
    .bind(id)
    .first();
  if (!r) {
    const miss = { at: now, missing: true };
    if (fileMemo.size >= 40) fileMemo.delete(fileMemo.keys().next().value);
    fileMemo.set(id, miss);
    return miss;
  }
  const items = JSON.parse(r.items);
  const payload = {
    name: r.name,
    ...(r.imdb_id ? { id: r.imdb_id } : {}),
    epoch: Number(r.epoch),
    items,
  };
  const text = JSON.stringify(payload);
  const entry = {
    at: now,
    missing: false,
    updated: Number(r.updated),
    payload,
    text,
    etag: etagOf(text),
    epgText: null,
    epgEtag: null,
    epgDay: 0,
  };
  if (fileMemo.size >= 40) fileMemo.delete(fileMemo.keys().next().value);
  fileMemo.set(id, entry);
  return entry;
}

// GET /v1/sim/<id>.json: formato exacto que esperan SimChannel.kt y webos/js/resolve.js
export async function simFile(c, id) {
  if (!isSlug(id)) return null;
  const entry = await loadRow(c, id);
  if (entry.missing) return null;
  return { text: entry.text, etag: entry.etag };
}

// GET /v1/sim/<id>.epg.json: guía EPG armada desde la grilla (mismo formato que /epg/<id>.json)
export async function simEpgFile(c, id) {
  if (!isSlug(id)) return null;
  const entry = await loadRow(c, id);
  if (entry.missing) return null;
  const day = chileMidnight();
  if (!entry.epgText || entry.epgDay !== day) {
    const grid = buildSimGrid(entry.payload, Date.now());
    if (!grid) return null;
    entry.epgText = JSON.stringify({
      id: `sim-${id}`,
      name: entry.payload.name || id,
      source: 'sim',
      sources: ['sim'],
      tz: TZ,
      updated: new Date(Math.max(entry.updated, day)).toISOString(),
      grid,
    });
    entry.epgEtag = etagOf(entry.epgText);
    entry.epgDay = day;
  }
  return { text: entry.epgText, etag: entry.epgEtag };
}

// POST /v1/sim { action, ... }
export async function simAdmin(c, body) {
  const ok = (b) => ({ status: 200, body: b });
  const bad = (msg, status = 400) => ({ status, body: { error: { code: 'bad_request', message: msg } } });
  if (!body || typeof body !== 'object') return bad('Falta el cuerpo');
  try {
    switch (body.action) {
      case 'list': {
        const s = await listSummary(c, true);
        return ok({ tz: TZ, channels: s.list });
      }
      case 'get': {
        const id = slugSim(body.id);
        if (!isSlug(id)) return bad('Identificador no válido');
        const r = await c.db
          .prepare('SELECT id, name, imdb_id, epoch, items, updated FROM sim_channels WHERE id = ?')
          .bind(id)
          .first();
        if (!r) return { status: 404, body: { error: { code: 'not_found', message: 'No está guardado en la base de datos' } } };
        return ok({
          id: r.id,
          name: r.name,
          imdbId: r.imdb_id || null,
          epoch: Number(r.epoch),
          items: JSON.parse(r.items),
          updated: Number(r.updated),
        });
      }
      case 'save': {
        const data = cleanSim(body);
        const now = Date.now();
        await c.db
          .prepare(
            'INSERT INTO sim_channels (id, name, imdb_id, epoch, items, updated) VALUES (?, ?, ?, ?, ?, ?) ' +
              'ON CONFLICT(id) DO UPDATE SET name = excluded.name, imdb_id = excluded.imdb_id, epoch = excluded.epoch, items = excluded.items, updated = excluded.updated',
          )
          .bind(data.id, data.name, data.imdbId, data.epoch, data.itemsJson, now)
          .run();
        forget(data.id);
        return ok({
          ok: true,
          id: data.id,
          name: data.name,
          count: data.items.length,
          totalMs: data.items.reduce((a, x) => a + x.dur, 0),
          updated: now,
        });
      }
      case 'remove': {
        const id = slugSim(body.id);
        if (!isSlug(id)) return bad('Identificador no válido');
        const r = await c.db.prepare('DELETE FROM sim_channels WHERE id = ?').bind(id).run();
        forget(id);
        return ok({ ok: true, removed: id, changes: r.meta?.changes || 0 });
      }
      default:
        return bad('Acción desconocida');
    }
  } catch (e) {
    return bad(e.message || String(e));
  }
}
