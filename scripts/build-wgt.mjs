// Arma la app para televisores Samsung (Tizen) en un .wgt, 10-12, pedido del usuario: «haz un .wgt».
// Es la MISMA app de LG (webos/) con tizen/tizen.js cargado primero (teclas del control, servicio, salir, tráiler)
// y tizen/config.xml. El servicio (webos/service/) va en service/ y Tizen lo arranca con tizen/servicio.js.
// Un .wgt es un zip. Sale SIN FIRMA: en Samsung cada TV necesita su propio certificado (ligado a la TV), así que se
// firma e instala desde el computador con Tizen Studio (ver https://tvchile.pages.dev/samsung).
// Uso: node scripts/build-wgt.mjs  →  public/app/samsung/tvchile.wgt (+ version.json)
import { execFileSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, cpSync, writeFileSync, readFileSync, readdirSync, rmSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { tmpdir } from 'node:os';
import { createHash } from 'node:crypto';

const root = dirname(dirname(new URL(import.meta.url).pathname));
const src = join(root, 'webos'), tz = join(root, 'tizen');
const { version } = JSON.parse(readFileSync(join(src, 'appinfo.json'), 'utf8'));

const work = mkdtempSync(join(tmpdir(), 'wgt-'));
const app = join(work, 'app');
mkdirSync(app);
for (const f of readdirSync(src)) if (!['README.md', 'service', 'appinfo.json'].includes(f)) cpSync(join(src, f), join(app, f), { recursive: true });
// El servicio, sin lo que es solo de webOS
mkdirSync(join(app, 'service'));
for (const f of readdirSync(join(src, 'service'))) if (f !== 'services.json') cpSync(join(src, 'service', f), join(app, 'service', f), { recursive: true });
cpSync(join(tz, 'servicio.js'), join(app, 'service', 'servicio.js'));
cpSync(join(tz, 'tizen.js'), join(app, 'js', 'tizen.js'));
// tizen.js antes que todo
const idx = join(app, 'index.html');
let html = readFileSync(idx, 'utf8');
const first = '<script src="lib/shaka-player.compiled.js"></script>';
if (!html.includes(first)) throw new Error('index.html cambió: no encuentro dónde poner tizen.js');
html = html.replace(first, '<script src="js/tizen.js"></script>\n' + first);
writeFileSync(idx, html);
writeFileSync(join(app, 'config.xml'), readFileSync(join(tz, 'config.xml'), 'utf8').replace('@VERSION@', version));

const dest = join(root, 'public/app/samsung');
mkdirSync(dest, { recursive: true });
const out = join(dest, 'tvchile.wgt');
rmSync(out, { force: true });
execFileSync('zip', ['-q', '-r', '-X', '-9', out, '.'], { cwd: app });
const buf = readFileSync(out);
writeFileSync(join(dest, 'version.json'), JSON.stringify({ version, size: buf.length, sha256: createHash('sha256').update(buf).digest('hex') }) + '\n');
rmSync(work, { recursive: true, force: true });
console.log(`Listo: public/app/samsung/tvchile.wgt (${version}, ${(buf.length / 1048576).toFixed(1)} MB)`);
