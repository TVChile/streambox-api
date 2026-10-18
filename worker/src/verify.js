// Solo se muestra lo que se puede reproducir: un título aparece en el catálogo, las filas y la búsqueda
// únicamente si está verificado (titles.ok = 1). Lo que no se verificó todavía no se muestra nunca.
//
// Cómo se verifica un título (en series, su 1.er episodio), sin gastar reproducciones:
//   - Fuentes sin límite (Addon Latam…): se pide su lista y 1 byte de sus 3 mejores enlaces. Funciona si alguno
//     responde con video (de paso se guarda su enlace fijo, como harvest.js).
//   - Fuentes con límite (Nuve+): basta con que lo listen (sus enlaces funcionan salvo por el límite, y
//     verificarlos gastaría reproducciones).
//   - Si una fuente no respondió (red, tiempo agotado), el resultado es "no se sabe": no se oculta un título
//     bueno por una fuente lenta; se reintenta en RETRY_MS.
//
// Rápido aunque sean miles: el Worker se llama a sí mismo (service binding SELF, gratis) y cada llamada
// verifica BATCH títulos con su propio cupo de 50 subpeticiones. Así una búsqueda verifica al momento lo que
// le falta, y el catálogo entero se verifica en minutos.
// Coste por título: 1-2 listas + hasta 3 verificaciones de 1 byte; 1 escritura en D1 (la verificación).
import { fetchJson, getPools } from './accounts.js';
import { addTitles } from './catalog.js';
import { lightCheck } from './health.js';
import { describe, permanentUrl, saveLink } from './streams.js';

export const BATCH = 4; // títulos por llamada (≈ 4 × 10 subpeticiones en el peor caso, bajo el tope de 50)
export const FANOUT = 25; // llamadas a sí mismo por invocación (Cloudflare permite hasta 32)
export const RECHECK_MS = 7 * 24 * 3600 * 1000; // cada cuánto se vuelve a verificar un título
const RETRY_MS = 12 * 3600 * 1000; // "no se sabe": se reintenta antes
const MEMO_MS = 10 * 60 * 1000;
const MEMO_MAX = 20000;
const memo = new Map(); // "tipo:id" -> { ok, checked, at } (memoria de la instancia)

const keyOf = (i) => `${i.type}:${i.id}`;

function remember(key, ok, checked) {
  if (memo.size >= MEMO_MAX && !memo.has(key)) memo.delete(memo.keys().next().value);
  memo.set(key, { ok, checked, at: Date.now() });
}

// ---------- Leer el estado ----------

// Estado de cada título: { ok, checked } (los que no están en el catálogo: sin verificar)
export async function statuses(c, items) {
  const out = new Map();
  const missing = [];
  for (const i of items) {
    const m = memo.get(keyOf(i));
    if (m && Date.now() - m.at < MEMO_MS) out.set(keyOf(i), m);
    else missing.push(i);
  }
  for (let k = 0; k < missing.length; k += 40) {
    const part = missing.slice(k, k + 40); // D1: hasta 100 parámetros por consulta
    const { results } = await c.db
      .prepare(`SELECT type, id, ok, checked FROM titles WHERE (type, id) IN (VALUES ${part.map(() => '(?, ?)').join(', ')})`)
      .bind(...part.flatMap((i) => [i.type, i.id]))
      .all();
    const found = new Map(results.map((r) => [keyOf(r), r]));
    for (const i of part) {
      const r = found.get(keyOf(i)) || { ok: 0, checked: 0 };
      remember(keyOf(i), r.ok, r.checked);
      out.set(keyOf(i), { ok: r.ok, checked: r.checked });
    }
  }
  return out;
}

// Solo los verificados (catálogo, filas, búsqueda)
export async function playable(c, items) {
  if (!items?.length || !c.cfg.onlyPlayable) return items || [];
  const st = await statuses(c, items);
  return items.filter((i) => st.get(keyOf(i))?.ok === 1);
}

// ---------- Guardar el estado ----------

// Un play confirmó que funciona (ok 1) o que todos sus enlaces fallan (ok 0). Escribe solo si cambia.
export async function setPlayable(c, type, id, ok) {
  const key = `${type}:${id}`;
  const now = Date.now();
  const r = await c.db.prepare('UPDATE titles SET ok = ?, checked = ? WHERE type = ? AND id = ? AND ok != ?').bind(ok, now, type, id, ok).run();
  remember(key, ok, now);
  return r.meta.changes > 0;
}

async function saveResults(c, results) {
  const now = Date.now();
  // Los que funcionan y aún no están en el catálogo (búsqueda en vivo, descubrimiento) entran ahora
  const fresh = results.filter((r) => r.ok === 1 && r.item.title);
  if (fresh.length) await addTitles(c, fresh.map(({ item: i }) => ({ type: i.type, id: i.id, title: i.title, year: i.year ?? null, poster: i.poster ?? null })));
  const stmts = results.map(({ item, ok }) =>
    ok === null
      ? c.db.prepare('UPDATE titles SET checked = ? WHERE type = ? AND id = ?').bind(now - RECHECK_MS + RETRY_MS, item.type, item.id)
      : c.db.prepare('UPDATE titles SET ok = ?, checked = ? WHERE type = ? AND id = ?').bind(ok, now, item.type, item.id),
  );
  if (stmts.length) await c.db.batch(stmts);
  for (const { item, ok } of results) if (ok !== null) remember(keyOf(item), ok, now);
}

// ---------- Verificar ----------

const CANDIDATES = 3; // enlaces que se prueban por fuente (a la vez)
const CHECK_MS = 4000; // tope por enlace al verificar (lo que funciona responde en ~1 s)

// El primero que funcione, sin esperar a los demás. Si ninguno: index -1 y todos los resultados.
function firstOk(promises) {
  return new Promise((resolve) => {
    const checks = [];
    let left = promises.length;
    if (!left) resolve({ index: -1, checks });
    promises.forEach((p, i) =>
      p.then((x) => {
        checks[i] = x;
        if (x.ok) resolve({ index: i, checks });
        else if (--left === 0) resolve({ index: -1, checks });
      }),
    );
  });
}

// 1 = se puede reproducir, 0 = no (todos sus enlaces fallan o nadie lo tiene), null = no se sabe.
//   fast (búsqueda): todas las fuentes a la vez; responde con la primera que confirme (lo que Nuve+ lista, en
//   ~1 s). Sin fast (pasada del catálogo): primero las sin límite y Nuve+ solo si hace falta, para no gastar el
//   cupo de peticiones de sus cuentas en miles de títulos (lo necesitan los play).
async function checkOne(c, pools, item, fast = false) {
  const { type, id } = item;
  const streamId = type === 'series' ? `${id}:1:1` : id;
  const path = `/stream/${type}/${encodeURIComponent(streamId)}.json`;
  const limited = (p) => c.cfg.playLimitedAddons.includes(p.id);
  const quick = { ...c, cfg: { ...c.cfg, checkTimeoutMs: CHECK_MS } };

  // Sin límite (Addon Latam…): 1 byte de sus mejores enlaces
  const free = async (pool) => {
    const account = pool.accounts.find((a) => a.available);
    if (!account) return null;
    let streams;
    try {
      // Directo, sin el contador de fallos de la cuenta: una fuente lenta aquí no debe pausarla para los play
      ({ streams = [] } = await fetchJson(`${account.baseUrl}${path}`, c.cfg.listTimeoutMs));
    } catch {
      return null;
    }
    // Primero los https directos (los que pasan por el servidor del addon redirigen a otro lado, más lento),
    // luego la mejor calidad. Los CANDIDATES a la vez; basta con el primero que funcione
    const own = new URL(account.baseUrl).host;
    const direct = (s) => (/^https:/.test(s.stream.url) && new URL(s.stream.url).host !== own ? 1 : 0);
    const best = streams
      .filter((s) => s.url && !s.behaviorHints?.proxyHeaders)
      .map((stream) => ({ stream, info: describe(stream) }))
      .sort((a, b) => direct(b) - direct(a) || b.info.quality - a.info.quality)
      .slice(0, CANDIDATES);
    const { index, checks } = await firstOk(best.map((s) => lightCheck(quick, s.stream)));
    if (index >= 0) {
      if (permanentUrl(checks[index].finalUrl, account.baseUrl)) await saveLink(c, `${type}:${streamId}`, checks[index].finalUrl, pool.id, best[index]).catch(() => {});
      return 1;
    }
    return checks.some((x) => x.error || /^HTTP 5/.test(x.reason || '')) ? null : 0;
  };
  // Con límite (Nuve+): basta con que lo liste (verificar gastaría reproducciones)
  const listed = async (pool) => {
    if (!pool.available) return null;
    try {
      const { data } = await pool.request(path, undefined, c.cfg.listTimeoutMs);
      return (data.streams || []).some((s) => s.url) ? 1 : 0;
    } catch {
      return null;
    }
  };
  const mine = pools.filter((p) => p.supports('stream', type, id));
  const run = (list) => list.map((p) => (limited(p) ? listed(p) : free(p)).catch(() => null));
  const settle = async (tasks) => {
    const { index, checks } = await firstOk(tasks.map((t) => t.then((ok) => ({ ok: ok === 1, value: ok }))));
    return index >= 0 ? 1 : checks.some((x) => x.value === null) ? null : 0;
  };
  if (fast) return settle(run(mine));
  const first = await settle(run(mine.filter((p) => !limited(p))));
  if (first === 1) return 1;
  const second = await settle(run(mine.filter(limited)));
  if (second === 1) return 1;
  return first === null || second === null ? null : 0;
}

// Verifica hasta BATCH títulos en esta invocación y guarda el resultado
export async function verifyLocal(c, items, fast = false) {
  const pools = await getPools(c);
  const results = await Promise.all(
    items.slice(0, BATCH).map(async (item) => ({ item, ok: await checkOne(c, pools, item, fast).catch(() => null) })),
  );
  await saveResults(c, results);
  return results.map(({ item, ok }) => ({ type: item.type, id: item.id, ok }));
}

// Verifica muchos a la vez repartiéndolos en llamadas a sí mismo (cada una con su cupo). Devuelve
// "tipo:id" -> 1 | 0 | null. Sin el binding, verifica BATCH aquí mismo.
//   batch: títulos por llamada (en la búsqueda, pocos: uno lento no atrasa a los demás).
//   waitMs: responde con lo que haya terminado a ese tiempo (lo que se puede reproducir responde rápido; lo
//   que tarda suele ser un servidor caído); lo demás sigue verificándose en segundo plano y queda guardado.
export async function verifyMany(c, items, { batch = BATCH, waitMs = 0, fast = false } = {}) {
  const out = new Map();
  if (!items.length) return out;
  const chunks = [];
  for (let k = 0; k < items.length && chunks.length < FANOUT; k += batch) chunks.push(items.slice(k, k + batch));
  const self = c.env.SELF;
  const secret = c.env.INTERNAL_KEY;
  const run = async (chunk, i) => {
    if (!self || !secret) return i === 0 ? verifyLocal(c, chunk, fast) : [];
    try {
      const res = await self.fetch('https://self/v1/internal/verify', {
        method: 'POST',
        headers: { 'x-internal-key': secret, 'content-type': 'application/json' },
        body: JSON.stringify({ fast, items: chunk.map(({ type, id, title, year, poster }) => ({ type, id, title, year, poster })) }),
      });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      return await res.json();
    } catch {
      return [];
    }
  };
  const all = Promise.all(chunks.map((chunk, i) => run(chunk, i).then((list) => list.forEach((r) => out.set(keyOf(r), r.ok)))));
  if (!waitMs) await all;
  else {
    c.ctx.waitUntil(all.catch(() => {}));
    await Promise.race([all, new Promise((r) => setTimeout(r, waitMs))]);
  }
  return new Map(out); // copia: lo que llegue después no cambia lo ya respondido
}

// Cron: verifica los títulos nunca verificados o con la verificación vencida (los más atrasados primero, por
// índice: lee solo esas filas). Si no hay ninguno, 1 lectura.
export async function verifyStep(c) {
  const due = Date.now() - RECHECK_MS;
  const { results } = await c.db
    .prepare('SELECT type, id FROM titles WHERE checked < ? ORDER BY checked LIMIT ?')
    .bind(due, BATCH * FANOUT)
    .all();
  if (!results.length) return { skipped: 'todo verificado' };
  const done = await verifyMany(c, results);
  const n = (v) => [...done.values()].filter((x) => x === v).length;
  return { revisados: results.length, funcionan: n(1), sinEnlaces: n(0), sinRespuesta: n(null) };
}
