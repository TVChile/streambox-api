// Trivia de la sección «Juegos» (08-12, pedido del usuario): las preguntas se editan en la página /trivia y la app de la
// TV las baja al abrir el juego, así se agregan, corrigen o quitan sin sacar una APK nueva.
//
// Tablas: trivia_cats (temas) y trivia_qs (preguntas: la correcta en `a` y tres incorrectas en w1..w3; el orden se
// mezcla en la app en cada partida; `level` = dificultad 1 fácil, 2 media, 3 difícil: una ronda por nivel). Cada cambio desde /trivia rearma el texto que reciben los equipos y lo deja en
// trivia_pub (una sola fila, con su huella).
//
// Consumo (REGLA 1): GET /v1/trivia lee 1 fila (trivia_pub) como mucho cada 5 min por instancia y responde con huella
// (la app guarda las preguntas y casi siempre recibe un 304 sin cuerpo). Cada cambio en /trivia: 1 escritura + leer
// las tablas para rearmar (cientos de filas como mucho) + 1 escritura de trivia_pub. 0 subpeticiones.
import { etagOf } from './cache.js';

const MEMO_MS = 5 * 60 * 1000;
let memo = { at: 0, pub: null };

const clean = (s, max) => String(s ?? '').replace(/\s+/g, ' ').trim().slice(0, max);
const COLOR = /^#[0-9a-fA-F]{6}$/;

async function readAll(c) {
  const [cats, qs] = await Promise.all([
    c.db.prepare('SELECT id, name, icon, color, pos, hidden FROM trivia_cats ORDER BY pos, id').all(),
    c.db.prepare('SELECT id, cat, q, a, w1, w2, w3, level, hidden FROM trivia_qs ORDER BY id').all(),
  ]);
  return { cats: cats.results, qs: qs.results };
}

// Lo que reciben los equipos: solo temas y preguntas visibles (un tema sin preguntas visibles no se manda)
function buildPub({ cats, qs }) {
  const byCat = new Map();
  for (const q of qs) {
    if (q.hidden) continue;
    if (!byCat.has(q.cat)) byCat.set(q.cat, []);
    byCat.get(q.cat).push([q.q, [q.a, q.w1, q.w2, q.w3], q.level || 2]);
  }
  const out = cats.filter((t) => !t.hidden && byCat.get(t.id)?.length)
    .map((t) => ({ id: t.id, name: t.name, icon: t.icon || '', color: t.color || '#2D9CDB', qs: byCat.get(t.id) }));
  const text = JSON.stringify({ v: 1, cats: out });
  return { text, etag: etagOf(text) };
}

async function publish(c) {
  const pub = buildPub(await readAll(c));
  await c.db.prepare('INSERT INTO trivia_pub (id, text, etag, updated) VALUES (1, ?, ?, ?) ON CONFLICT(id) DO UPDATE SET text = excluded.text, etag = excluded.etag, updated = excluded.updated')
    .bind(pub.text, pub.etag, Date.now()).run();
  memo = { at: Date.now(), pub };
}

// GET /v1/trivia (para la app)
export async function triviaText(c) {
  if (memo.pub && Date.now() - memo.at < MEMO_MS) return memo.pub;
  let row = await c.db.prepare('SELECT text, etag FROM trivia_pub WHERE id = 1').first();
  if (!row) { await publish(c); return memo.pub; } // primera vez tras la migración
  memo = { at: Date.now(), pub: { text: row.text, etag: row.etag } };
  return memo.pub;
}

function question(body) {
  const q = clean(body.q, 220), a = clean(body.a, 80), w = [body.w1, body.w2, body.w3].map((x) => clean(x, 80));
  if (q.length < 5) throw new Error('Escribe la pregunta');
  if (!a || w.some((x) => !x)) throw new Error('Faltan respuestas: la correcta y las tres incorrectas');
  const all = [a, ...w].map((x) => x.toLowerCase());
  if (new Set(all).size < 4) throw new Error('Hay respuestas repetidas');
  const level = Math.min(3, Math.max(1, Number(body.level) || 2));
  return { q, a, w, level };
}

const levelOf = (s) => ({ '1': 1, facil: 1, 'fácil': 1, '2': 2, media: 2, medio: 2, '3': 3, dificil: 3, 'difícil': 3 })[String(s).trim().toLowerCase()] || 0;

async function catExists(c, id) {
  return !!(await c.db.prepare('SELECT 1 FROM trivia_cats WHERE id = ?').bind(id).first());
}

const actions = {
  // Todo para la página (incluye lo oculto)
  async list(c) {
    const all = await readAll(c);
    return { cats: all.cats, qs: all.qs };
  },
  async saveCat(c, b) {
    const name = clean(b.name, 30);
    if (!name) throw new Error('Escribe el nombre del tema');
    const icon = clean(b.icon, 3), color = COLOR.test(b.color || '') ? b.color : '#2D9CDB';
    if (b.id) {
      await c.db.prepare('UPDATE trivia_cats SET name = ?, icon = ?, color = ?, hidden = ? WHERE id = ?').bind(name, icon, color, b.hidden ? 1 : 0, Number(b.id)).run();
    } else {
      const max = await c.db.prepare('SELECT COALESCE(MAX(pos), 0) AS p FROM trivia_cats').first();
      await c.db.prepare('INSERT INTO trivia_cats (name, icon, color, pos, hidden) VALUES (?, ?, ?, ?, 0)').bind(name, icon, color, (max?.p || 0) + 1).run();
    }
    await publish(c);
    return { ok: true };
  },
  async deleteCat(c, b) {
    const id = Number(b.id);
    await c.db.batch([
      c.db.prepare('DELETE FROM trivia_qs WHERE cat = ?').bind(id),
      c.db.prepare('DELETE FROM trivia_cats WHERE id = ?').bind(id),
    ]);
    await publish(c);
    return { ok: true };
  },
  async reorderCats(c, b) {
    const ids = (Array.isArray(b.ids) ? b.ids : []).map(Number).filter(Boolean);
    if (!ids.length) throw new Error('Sin orden');
    await c.db.batch(ids.map((id, i) => c.db.prepare('UPDATE trivia_cats SET pos = ? WHERE id = ? AND pos != ?').bind(i + 1, id, i + 1)));
    await publish(c);
    return { ok: true };
  },
  async saveQ(c, b) {
    const { q, a, w, level } = question(b);
    const cat = Number(b.cat);
    if (!(await catExists(c, cat))) throw new Error('Ese tema no existe');
    if (b.id) {
      await c.db.prepare('UPDATE trivia_qs SET cat = ?, q = ?, a = ?, w1 = ?, w2 = ?, w3 = ?, level = ?, hidden = ?, updated = ? WHERE id = ?')
        .bind(cat, q, a, w[0], w[1], w[2], level, b.hidden ? 1 : 0, Date.now(), Number(b.id)).run();
    } else {
      await c.db.prepare('INSERT INTO trivia_qs (cat, q, a, w1, w2, w3, level, hidden, updated) VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?)')
        .bind(cat, q, a, w[0], w[1], w[2], level, Date.now()).run();
    }
    await publish(c);
    return { ok: true };
  },
  async deleteQ(c, b) {
    await c.db.prepare('DELETE FROM trivia_qs WHERE id = ?').bind(Number(b.id)).run();
    await publish(c);
    return { ok: true };
  },
  // Pegar muchas de una vez: una por línea «pregunta | correcta | incorrecta | incorrecta | incorrecta»; si no se
  // agrega al final «| fácil», «| media» o «| difícil» (o 1, 2, 3), van con la dificultad elegida en la página
  async importQs(c, b) {
    const cat = Number(b.cat);
    if (!(await catExists(c, cat))) throw new Error('Ese tema no existe');
    const lines = String(b.text || '').split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
    const ok = [], bad = [];
    for (const [i, l] of lines.entries()) {
      const p = l.split('|');
      try {
        if (p.length !== 5 && p.length !== 6) throw new Error('debe tener 5 partes separadas por | (6 con la dificultad)');
        const lv = p.length === 6 ? levelOf(p[5]) : Number(b.level) || 2;
        if (!lv) throw new Error('la dificultad debe ser fácil, media o difícil');
        ok.push(question({ q: p[0], a: p[1], w1: p[2], w2: p[3], w3: p[4], level: lv }));
      } catch (e) { bad.push(`Línea ${i + 1}: ${e.message}`); }
    }
    if (bad.length) throw new Error(bad.slice(0, 8).join('\n'));
    if (!ok.length) throw new Error('No hay preguntas');
    if (ok.length > 300) throw new Error('Máximo 300 de una vez');
    const now = Date.now();
    await c.db.batch(ok.map((x) => c.db.prepare('INSERT INTO trivia_qs (cat, q, a, w1, w2, w3, level, hidden, updated) VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?)')
      .bind(cat, x.q, x.a, x.w[0], x.w[1], x.w[2], x.level, now)));
    await publish(c);
    return { ok: true, added: ok.length };
  },
};

export async function triviaAdmin(c, body) {
  const fn = actions[body?.action];
  if (!fn) return { status: 400, body: { error: { code: 'bad_action', message: 'Acción desconocida' } } };
  try {
    return { status: 200, body: await fn(c, body) };
  } catch (err) {
    return { status: 400, body: { error: { code: 'failed', message: err.message } } };
  }
}
