// Publica la app web en Cloudflare Pages (tráfico estático gratis e ilimitado) en la raíz del dominio.
// Copia public/app a .web-dist/, escribe config.js con la URL y la clave de .web.vars y despliega.
// Sin .web.vars (p. ej. en la nube) se usan variables de entorno: WEB_API_BASE, WEB_API_KEY, WEB_PAGES_PROJECT.
import { cpSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { buildEpg } from '../epg/build.js';
import { snapshotHome } from './home-snapshot.mjs';
import { buildAnimeIndex } from './anime-index.mjs';
import { buildSkipIndex } from './skip-index.mjs';
import { buildVercineIndex } from './vercine-index.mjs';
import { buildProflixIndex } from './proflix-index.mjs';
import { buildLatanimeIndex } from './latanime-index.mjs';
import { buildAnimeSitesIndex, SITES as ANIME_SITES } from './anime-sitios-index.mjs';
import { buildLatinSitesIndex, SITES as LATIN_SITES } from './sitios-latinos-index.mjs';
import { buildDisneyIndex } from './disney-index.mjs';
import { buildTop10Index } from './top10-index.mjs';
import { buildRecIndex, recStale } from './rec-index.mjs';

// Dos modos (13-12, pedido del usuario: «¿qué tiene que ver el anime con las mejoras de la app?»: la APK nueva esperaba
// detrás del índice de LatAnime, que tardó 26 min, y la publicación se cortaba a los 40 sin subir nada):
//   - WEB_MODE=rapida (al subir algo a main): publica la web y la APK YA, con la guía y los índices de la vuelta
//     anterior (guardados en la caché de GitHub). La guía solo se arma si cambió epg/ (WEB_EPG=1) o si no hay una
//     guardada. Un índice que no está guardado se arma igual (si no, desaparecería de la web publicada).
//   - completa (lo normal: la vuelta de cada 3 h y a mano): arma la guía y todos los índices y publica.
const FAST = process.env.WEB_MODE === 'rapida';
const t0 = Date.now();
console.log(`[web] modo ${FAST ? 'rápido (sin rearmar índices)' : 'completo'}`);

// Regenera la guía de TV (EPG) en public/app/epg/ antes de copiar la web, para que cada publicación
// lleve la guía fresca. Si la fuente no responde, build.js no lanza error y se mantiene lo que había.
let fp = null;
const epgSaved = existsSync('public/app/epg/all.json');
if (FAST && epgSaved && process.env.WEB_EPG !== '1') {
  console.log('[web] guía: se publica la guardada de la vuelta anterior');
} else {
  try {
    fp = await buildEpg();
  } catch (err) {
    console.warn('[web] EPG no actualizada:', err.message);
  }
}

// Vuelta del cron (EPG_ONLY_IF_CHANGED=1, 17-11): si lo que la app va a mostrar hoy y mañana no cambió (misma huella
// que la publicada) y lo publicado tiene menos de 6 h, no se publica: ahorra publicaciones de Pages (límite 500 al
// mes). Las copias de imágenes y los estados quedan en la caché de GitHub para la vuelta siguiente.
if (process.env.EPG_ONLY_IF_CHANGED === '1' && fp) {
  try {
    const r = await fetch(`${process.env.WEB_URL || 'https://tvchile.pages.dev'}/epg/fingerprint.json`, { cache: 'no-store' });
    const pub = r.ok && (r.headers.get('content-type') || '').includes('json') ? await r.json() : null;
    const age = pub?.at ? Date.now() - Date.parse(pub.at) : Infinity;
    if (pub?.fp === fp && age < 6 * 3600 * 1000) {
      console.log(`[web] la guía no cambió (huella ${fp}, publicada hace ${Math.round(age / 60000)} min): no se publica`);
      process.exit(0);
    }
    console.log(`[web] la guía cambió o ya pasaron 6 h (antes ${pub?.fp || 'nada'}, ahora ${fp}): se publica`);
  } catch (err) {
    console.warn('[web] no se pudo leer la huella publicada, se publica:', err.message);
  }
}

const file = existsSync('.web.vars')
  ? Object.fromEntries(
      readFileSync('.web.vars', 'utf8')
        .split('\n')
        .map((l) => /^([A-Z_]+)=(.*)$/.exec(l.trim()))
        .filter(Boolean)
        .map((m) => [m[1], m[2]]),
    )
  : {};
const vars = Object.fromEntries(['API_BASE', 'API_KEY', 'PAGES_PROJECT'].map((k) => [k, file[k] || process.env[`WEB_${k}`]]));
for (const [k, v] of Object.entries(vars)) if (!v) throw new Error(`Falta ${k} en .web.vars (o WEB_${k} en el entorno)`);

rmSync('.web-dist', { recursive: true, force: true });
// 28-12: el calce de subtítulos es uno solo para la LG, la Samsung y la web (se edita en webos/js)
cpSync('webos/js/subsync.js', 'public/app/subsync.js');
cpSync('public/app', '.web-dist', { recursive: true });
writeFileSync(
  '.web-dist/config.js',
  `// Generado por scripts/deploy-web.mjs\nexport const API_BASE = ${JSON.stringify(vars.API_BASE)};\nexport const API_KEY = ${JSON.stringify(vars.API_KEY)};\n`,
);
// Minificado (menos bytes aunque Cloudflare ya comprime con brotli). La carpeta vendor ya viene minificada.
// Si esbuild no está disponible, se publica sin minificar.
const files = readdirSync('.web-dist').filter((f) => /\.(js|css)$/.test(f) && statSync(`.web-dist/${f}`).isFile());
try {
  for (const f of files) {
    execFileSync('npx', ['--yes', 'esbuild@0.24.0', `.web-dist/${f}`, '--minify', `--outfile=.web-dist/${f}`, '--allow-overwrite', '--log-level=warning'], {
      stdio: 'inherit',
      shell: process.platform === 'win32',
    });
  }
} catch (err) {
  console.warn('[web] sin minificar:', err.message);
  cpSync('public/app', '.web-dist', { recursive: true, filter: (src) => !src.endsWith('config.js') });
}
// Copia del inicio y de sus pósters (scripts/home-snapshot.mjs, 22-11): respaldo de la app sin API y pósters livianos
await snapshotHome(vars.API_BASE, vars.API_KEY, '.web-dist').catch((err) => console.warn('[inicio] sin copia:', err.message));
// Copia de respaldo CIFRADA de lo esencial de la base (worker/src/respaldo.js, 31-12): la API la usa si D1 se queda sin
// lecturas. Se pide a la API (la arma como mucho cada 2 h: si no toca, 304); si no hay nueva, se publica la guardada en
// .home-copias o, si tampoco, la que ya está en la web
await (async () => {
  const kept = '.home-copias/respaldo.bin';
  mkdirSync('.web-dist/respaldo', { recursive: true });
  let buf = null;
  // 01-01: si no hay ninguna copia (ni guardada ni en la web), se le dice a la API (have=0) para que la arme aunque
  // alguien la haya pedido hace menos de 2 h
  let have = existsSync(kept);
  if (!have) {
    try { const r = await fetch('https://tvchile.pages.dev/respaldo/datos.bin', { method: 'HEAD' }); have = r.ok && /octet-stream/.test(r.headers.get('content-type') || ''); } catch { /* no hay */ }
  }
  try {
    const r = await fetch(`${vars.API_BASE.replace(/\/$/, '')}/v1/respaldo?key=${encodeURIComponent(vars.API_KEY)}${have ? '' : '&have=0'}`);
    if (r.status === 200 && /octet-stream/.test(r.headers.get('content-type') || '')) buf = Buffer.from(await r.arrayBuffer());
    else console.log(`[respaldo] la API respondió ${r.status}: se usa la guardada`);
  } catch (err) { console.warn('[respaldo] sin copia nueva:', err.message); }
  if (buf?.length > 100) { mkdirSync('.home-copias', { recursive: true }); writeFileSync(kept, buf); }
  else if (existsSync(kept)) buf = readFileSync(kept);
  else {
    try { const r = await fetch('https://tvchile.pages.dev/respaldo/datos.bin'); if (r.ok && /octet-stream/.test(r.headers.get('content-type') || '')) buf = Buffer.from(await r.arrayBuffer()); } catch { /* no hay */ }
  }
  if (buf?.length > 100) { writeFileSync('.web-dist/respaldo/datos.bin', buf); console.log(`[respaldo] ${buf.length >> 10} KB`); }
})();
// Índice de anime IMDb → AnimeAV1 (scripts/anime-index.mjs, 02-12): lo lee la API (animeav1.js). Si falla, se publica
// el de la vuelta anterior (guardado en .anime-copias/out)
// Si AnimeAV1 está apagada en wrangler.toml (en FUENTES_APAGADAS, o la vieja ANIMEAV1_ENABLED = "0"), no se le pide
// nada a su sitio
const wtoml = readFileSync('wrangler.toml', 'utf8');
const offList = (wtoml.match(/^FUENTES_APAGADAS\s*=\s*"([^"]*)"/m) || [])[1] || '';
// En modo rápido un índice no se rearma si ya está guardado (`ready`): se publica el de la vuelta anterior
const reuse = (name, ready) => {
  if (!FAST) return false;
  if (ready) return true;
  console.warn(`[${name}] no hay índice guardado: se arma ahora para no dejarlo fuera de la web`);
  return false;
};
const animeOn = !/^ANIMEAV1_ENABLED\s*=\s*"0"/m.test(wtoml) && !offList.split(',').map((x) => x.trim()).includes('animeav1');
if (animeOn && !reuse('anime', existsSync('.anime-copias/out/anime'))) try {
  await buildAnimeIndex('.anime-copias/out');
} catch (err) {
  console.warn('[anime] índice no actualizado:', err.message);
}
if (animeOn && existsSync('.anime-copias/out/anime')) cpSync('.anime-copias/out/anime', '.web-dist/anime', { recursive: true });
// Índice IMDb → fondo, logo y descripción de Disney+ (scripts/disney-index.mjs, 09-12): lo lee la API (disney.js). Lo
// leído se guarda en .disney-copias (parte de scripts/disney-datos); si falla, se publica lo de la vuelta anterior
if (!reuse('disney', existsSync('.disney-copias/out/disney'))) await buildDisneyIndex('.disney-copias/out', '.disney-copias').catch((err) => console.warn('[disney] índice no actualizado:', err.message));
if (existsSync('.disney-copias/out/disney')) cpSync('.disney-copias/out/disney', '.web-dist/disney', { recursive: true });
// Índice IMDb → LatAnime (scripts/latanime-index.mjs, 06-12): lo lee la API (latanime.js). Si falla, se publica el de
// la vuelta anterior (guardado en .anime-copias/out). Apagada: no se le pide nada al sitio
const latanimeOn = !/^LATANIME_ENABLED\s*=\s*"0"/m.test(wtoml) && !offList.split(',').map((x) => x.trim()).includes('latanime');
if (latanimeOn && !reuse('latanime', existsSync('.anime-copias/out/latanime'))) await buildLatanimeIndex('.anime-copias/out').catch((err) => console.warn('[latanime] índice no actualizado:', err.message));
if (latanimeOn && existsSync('.anime-copias/out/latanime')) cpSync('.anime-copias/out/latanime', '.web-dist/latanime', { recursive: true });
// Índices IMDb → JKAnime y MonosChinos (scripts/anime-sitios-index.mjs, 06-12): los lee la API (animesitios.js). Con
// tiempo tope por sitio: el recorrido completo tarda varias vueltas (lo leído queda en .anime-copias). Si falla, se
// publica el de la vuelta anterior. Un sitio apagado (FUENTES_APAGADAS) no se recorre
const sitesOn = ANIME_SITES.filter((s) => !offList.split(',').map((x) => x.trim()).includes(s));
if (sitesOn.length && !reuse('anime-sitios', sitesOn.every((s) => existsSync(`.anime-copias/out/${s}`)))) await buildAnimeSitesIndex('.anime-copias/out', '.anime-copias', sitesOn).catch((err) => console.warn('[anime-sitios] índices no actualizados:', err.message));
for (const s of sitesOn) if (existsSync(`.anime-copias/out/${s}`)) cpSync(`.anime-copias/out/${s}`, `.web-dist/${s}`, { recursive: true });
// Índices IMDb → RetroTVE y DoramasFlix (scripts/sitios-latinos-index.mjs, 23-12): los lee la API (animesitios.js, mismo
// molde). Lo leído queda en .anime-copias (ya está en la caché de GitHub); si falla, se publica el de la vuelta anterior
const latinOn = LATIN_SITES.filter((s) => !offList.split(',').map((x) => x.trim()).includes(s));
if (latinOn.length && !reuse('sitios-latinos', latinOn.every((s) => existsSync(`.anime-copias/out/${s}`)))) await buildLatinSitesIndex('.anime-copias/out', '.anime-copias', latinOn).catch((err) => console.warn('[sitios-latinos] índices no actualizados:', err.message));
for (const s of latinOn) if (existsSync(`.anime-copias/out/${s}`)) cpSync(`.anime-copias/out/${s}`, `.web-dist/${s}`, { recursive: true });
// Índice IMDb → AnimeNeon (06-12): AnimeNeon le muestra a GitHub la revisión de Cloudflare (403), así que se arma
// desde una sesión (node scripts/animeneon-index.mjs public/app scripts/animeneon-datos) y va en public/app/animeneon,
// que se copia con el resto de la web.
// Índice IMDb → MyAnimeList para «Omitir intro» en anime (scripts/skip-index.mjs, 02-12): lo lee la API (skip.js)
if (reuse('skip', existsSync('.anime-copias/skip/mal'))) cpSync('.anime-copias/skip/mal', '.web-dist/skip/mal', { recursive: true });
else await buildSkipIndex('.anime-copias/skip', '.web-dist').catch((err) => console.warn('[skip] índice no actualizado:', err.message));
// Índice nombre + año → página de VerCineCalidad (scripts/vercine-index.mjs, 05-12): lo lee la API (vercine.js). Si
// falla, se publica el de la vuelta anterior (guardado en .vercine-copias/vercine). Apagada: no se le pide nada al sitio
const vercineOn = !/^VERCINE_ENABLED\s*=\s*"0"/m.test(wtoml) && !offList.split(',').map((x) => x.trim()).includes('vercine');
if (vercineOn && !reuse('vercine', existsSync('.vercine-copias/vercine'))) await buildVercineIndex('.vercine-copias').catch((err) => console.warn('[vercine] índice no actualizado:', err.message));
if (vercineOn && existsSync('.vercine-copias/vercine')) cpSync('.vercine-copias/vercine', '.web-dist/vercine', { recursive: true });
// Top 10 oficial de Netflix en Chile (scripts/top10-index.mjs, 14-12, pedido del usuario: «que el top10 tenga
// sustento»): lo lee la API (top10.js). Lo leído queda en .home-copias/top10 (ya está en la caché de GitHub: no se agrega
// otra carpeta, así la caché conserva sus copias); si falla, se publica el de la vuelta anterior
if (!reuse('top10', existsSync('.home-copias/out/top10'))) await buildTop10Index('.home-copias').catch((err) => console.warn('[top10] índice no actualizado:', err.message));
if (existsSync('.home-copias/out/top10')) cpSync('.home-copias/out/top10', '.web-dist/top10', { recursive: true });
// Índice de gustos y de significado de todo el catálogo (scripts/rec-index.mjs, 30-12): lo leen el inicio de cada perfil, las
// sugerencias y la búsqueda (gustos.js, semantico.js). Una vez cada ~20 h (~1 min), o al tiro si cambiaron sus datos; si falla, se publica el de la vuelta
// anterior. Queda en .home-copias (ya está en la caché de GitHub)
if (recStale('.home-copias/out/rec/info.json') || !reuse('rec', existsSync('.home-copias/out/rec/core.bin'))) await buildRecIndex('.home-copias/out', '.home-copias/rec', vars.API_BASE, vars.API_KEY).catch((err) => console.warn('[rec] índice no actualizado:', err.message));
if (existsSync('.home-copias/out/rec')) cpSync('.home-copias/out/rec', '.web-dist/rec', { recursive: true });
// Índice IMDb → Pixeldrain de Pro Flixs (scripts/proflix-index.mjs, 13-12): lo lee la API (proflix.js). Si falla, se
// publica el de la vuelta anterior (guardado en .proflix-copias/proflix)
const proflixOn = !/^PROFLIX_ENABLED\s*=\s*"0"/m.test(wtoml) && !offList.split(',').map((x) => x.trim()).includes('proflix');
if (proflixOn && !reuse('proflix', existsSync('.proflix-copias/proflix'))) await buildProflixIndex('.proflix-copias').catch((err) => console.warn('[proflix] índice no actualizado:', err.message));
if (proflixOn && existsSync('.proflix-copias/proflix')) cpSync('.proflix-copias/proflix', '.web-dist/proflix', { recursive: true });
// Caché larga para los archivos del motor con versión en el nombre (cambian de nombre si cambian)
// La guía (EPG) se refresca al publicar: caché corta (1 h) y CORS abierto para que la app/web la lean.
writeFileSync('.web-dist/_headers', '/vendor/libav/libav-6.*\n  Cache-Control: public, max-age=31536000, immutable\n/apk/version.json\n  Cache-Control: no-cache\n/apk/*.apk\n  Cache-Control: no-cache\n  Content-Type: application/vnd.android.package-archive\n  Content-Disposition: attachment; filename="app.apk"\n/subir/*.apk\n  Cache-Control: no-cache\n  Content-Type: application/vnd.android.package-archive\n/lgprueba/*.apk\n  Cache-Control: no-cache\n  Content-Type: application/vnd.android.package-archive\n/lg/*.ipk\n  Cache-Control: no-cache\n  Content-Type: application/octet-stream\n  Content-Disposition: attachment; filename="tvchile.ipk"\n/lg/version.json\n  Cache-Control: no-cache\n/samsung/*.wgt\n  Cache-Control: no-cache\n  Content-Type: application/octet-stream\n  Content-Disposition: attachment; filename="tvchile.wgt"\n/samsung/version.json\n  Cache-Control: no-cache\n  Access-Control-Allow-Origin: *\n/samsung/code.json\n  Cache-Control: no-cache\n  Access-Control-Allow-Origin: *\n/epg/*\n  Cache-Control: public, max-age=3600\n  Access-Control-Allow-Origin: *\n/home/home.json\n  Cache-Control: public, max-age=3600\n/home/home3.json\n  Cache-Control: public, max-age=3600\n/home/p/list.json\n  Cache-Control: no-cache\n/home/p/*.webp\n  Cache-Control: public, max-age=604800\n/anime/*\n  Cache-Control: public, max-age=3600\n/latanime/*\n  Cache-Control: public, max-age=3600\n/animeneon/*\n  Cache-Control: public, max-age=3600\n/jkanime/*\n  Cache-Control: public, max-age=3600\n/monoschinos/*\n  Cache-Control: public, max-age=3600\n/retrotve/*\n  Cache-Control: public, max-age=3600\n/doramasflix/*\n  Cache-Control: public, max-age=3600\n/skip/*\n  Cache-Control: public, max-age=3600\n/vercine/*\n  Cache-Control: public, max-age=3600\n/proflix/*\n  Cache-Control: public, max-age=3600\n/disney/*\n  Cache-Control: public, max-age=3600\n/top10/*\n  Cache-Control: public, max-age=3600\n/rec/*\n  Cache-Control: public, max-age=3600\n  Content-Type: application/octet-stream\n');

// APK de más de 25 MB (01-12, 1.9.311 con Telegram: 37 MB): Pages no acepta archivos tan grandes (el repositorio es
// privado: tampoco sirve desde GitHub). Se parte en trozos de 20 MB (/apk/app.apk.0, .1…) con su lista
// (/apk/parts.json) y la función pages/functions/apk/app.apk.js los entrega pegados en /apk/app.apk: la página /apk y
// «Buscar actualizaciones» de la app siguen igual (version.json trae el tamaño y la huella de la APK entera)
// Lo mismo para la app «Subir a Telegram» (01-12, 29 MB con torrents): /subir/subir.apk.N + /subir/parts.json y la
// función pages/functions/subir/subir.apk.js
// Y la «LG de prueba» (16-12, 32 MB: Node adentro): /lgprueba/lgprueba.apk, función pages/functions/lgprueba/lgprueba.apk.js
for (const [folder, file] of [['apk', 'app.apk'], ['subir', 'subir.apk'], ['lgprueba', 'lgprueba.apk']]) {
  const apkFile = `.web-dist/${folder}/${file}`;
  if (!existsSync(apkFile) || statSync(apkFile).size <= 25 * 1024 * 1024) continue;
  const buf = readFileSync(apkFile);
  const PART = 20 * 1024 * 1024;
  const sizes = [];
  for (let i = 0, o = 0; o < buf.length; i++, o += PART) {
    const piece = buf.subarray(o, Math.min(buf.length, o + PART));
    writeFileSync(`${apkFile}.${i}`, piece);
    sizes.push(piece.length);
  }
  rmSync(apkFile);
  writeFileSync(`.web-dist/${folder}/parts.json`, JSON.stringify({ sizes }));
  console.log(`[apk] ${file}: ${buf.length} bytes en ${sizes.length} trozos (Pages acepta hasta 25 MB por archivo)`);
}

// Funciones de Pages (pages/functions/: p. ej. /epg/index.json armado al momento). wrangler las toma de
// la carpeta "functions" del directorio desde donde se publica, así que se publica desde .web-fn (que
// solo tiene functions/) con la web de .web-dist: el código de las funciones no queda como archivo público.
rmSync('.web-fn', { recursive: true, force: true });
if (existsSync('pages/functions')) cpSync('pages/functions', '.web-fn/functions', { recursive: true });
else mkdirSync('.web-fn', { recursive: true });

// --cwd: desde .web-fn, para que wrangler no lea el wrangler.toml de la API
execFileSync('npx', ['wrangler', 'pages', 'deploy', '../.web-dist', '--cwd', '.web-fn', '--project-name', vars.PAGES_PROJECT, '--branch', 'main', '--commit-dirty=true'], {
  stdio: 'inherit',
  shell: process.platform === 'win32',
});
console.log(`[web] publicada en ${Math.round((Date.now() - t0) / 1000)} s`);
