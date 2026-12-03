// Publica la API (wrangler deploy) conservando las variables de texto puestas a mano en el panel de Cloudflare, pero
// BORRANDO las que retiramos a propósito de wrangler.toml.
//
// Por qué (03-12): antes se publicaba con `--keep-vars`, que conserva en Cloudflare TODA variable que ya no está en
// wrangler.toml. Al juntar las fuentes en FUENTES_APAGADAS / FUENTES_PRIMERO (el plan gratis permite 64 variables
// por Worker, secretos incluidos), las 25 retiradas seguían allá y la publicación fallaba con 66. Ahora:
//   1. se leen las variables actuales del Worker por la API de Cloudflare (los secretos solo por nombre; nunca se tocan:
//      `wrangler deploy` no los borra);
//   2. las de texto que no están en wrangler.toml ni en RETIRED se pasan con --var (se conservan, como --keep-vars);
//   3. se publica SIN --keep-vars, así las retiradas desaparecen.
// Si la API de Cloudflare no responde, se publica como antes (--keep-vars). Nunca imprime valores, solo nombres.
import { readFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';

const SCRIPT = 'streambox-api';
// Retiradas de wrangler.toml el 03-12 (sus valores viven ahora en config.js / FUENTES_*). Una que se vuelva a necesitar
// se pone de nuevo en wrangler.toml (manda sobre esta lista).
const RETIRED = new Set([
  'VIDEOAPI_ENABLED', 'NETMIRROR_ENABLED', 'NETMIRROR_URL', 'NETMIRROR_FIRST', 'NASRIPLAY_ENABLED', 'TONPLAYER_ENABLED',
  'VIDRIFT_ENABLED', 'VIDRIFT_URL', 'VIDRIFT_PARENT', 'VIDRIFT_FIRST', 'GNULA_ENABLED', 'GNULA_URL', 'GNULA_FIRST',
  'LAMOVIE_ENABLED', 'LAMOVIE_URL', 'MOVIEDAYS_ENABLED', 'MUBIPLEX_ENABLED', 'FUEGOCINE_ENABLED', 'ANIMEAV1_ENABLED',
  'CINECALIDAD_ENABLED', 'CINECALIDAD_URL', 'NUVE_CATALOG', 'NUVE_DEVICE', 'PEERFLIX_ENABLED', 'PEERFLIX_URL',
  'SKIPME_ENABLED', 'SKIPME_URL',
]);

const toml = readFileSync('wrangler.toml', 'utf8');
const tomlVars = new Set();
let inVars = false;
for (const line of toml.split('\n')) {
  if (/^\[vars\]/.test(line)) { inVars = true; continue; }
  if (/^\[/.test(line)) inVars = false;
  const m = inVars && line.match(/^([A-Za-z0-9_]+)\s*=/);
  if (m) tomlVars.add(m[1]);
}

const deploy = (args) => {
  const r = spawnSync('npx', ['wrangler', 'deploy', ...args], { stdio: 'inherit' });
  process.exit(r.status ?? 1);
};

const token = process.env.CLOUDFLARE_API_TOKEN;
const account = process.env.CLOUDFLARE_ACCOUNT_ID;
let bindings = null;
try {
  const r = await fetch(`https://api.cloudflare.com/client/v4/accounts/${account}/workers/scripts/${SCRIPT}/settings`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  const j = await r.json();
  if (j?.success && Array.isArray(j.result?.bindings)) bindings = j.result.bindings;
  else console.log(`No se pudieron leer las variables actuales (HTTP ${r.status}): se publica con --keep-vars`);
} catch (e) {
  console.log(`No se pudieron leer las variables actuales (${e.message}): se publica con --keep-vars`);
}
if (!bindings) deploy(['--keep-vars']);

const keep = [];
const dropped = [];
for (const b of bindings) {
  if (b.type !== 'plain_text' || tomlVars.has(b.name)) continue;
  if (RETIRED.has(b.name)) dropped.push(b.name);
  else keep.push(b);
}
const secrets = bindings.filter((b) => b.type === 'secret_text').length;
console.log(`Variables en wrangler.toml: ${tomlVars.size}; secretos (no se tocan): ${secrets}`);
console.log(`Del panel que se conservan: ${keep.map((b) => b.name).join(', ') || 'ninguna'}`);
console.log(`Retiradas que se borran: ${dropped.join(', ') || 'ninguna'}`);
console.log(`Total tras publicar: ${tomlVars.size + secrets + keep.length} (tope del plan gratis: 64)`);
deploy(keep.flatMap((b) => ['--var', `${b.name}:${b.text ?? ''}`]));
