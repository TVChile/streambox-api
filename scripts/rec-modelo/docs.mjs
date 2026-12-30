// Texto de cada título para el modelo (docs.json) y el catálogo (dump.json). WEB_API_BASE y WEB_API_KEY en el entorno
import { writeFileSync } from 'node:fs';
import { docOf, dumpCatalog } from '../rec-index.mjs';
const rows = await dumpCatalog(process.env.WEB_API_BASE, process.env.WEB_API_KEY);
writeFileSync('dump.json', JSON.stringify(rows));
writeFileSync('docs.json', JSON.stringify(rows.map((r) => ({ k: `${r.t}:${r.id}`, ok: r.ok, pop: r.pop, t: docOf(r) })).sort((a, b) => (b.ok === 1) - (a.ok === 1) || b.pop - a.pop)));
