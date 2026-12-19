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
// 10-12: código que se actualiza solo desde Configuración (tizen/boot.js). index.html del paquete carga boot.js, que
// decide si usa lo del paquete o el código nuevo guardado en la TV; code.json es ese código (lo que no es librería).
const idx = join(app, 'index.html');
let html = readFileSync(idx, 'utf8');
const tags = [...html.matchAll(/<script src="([^"]+)"><\/script>\n?/g)];
if (!tags.length || !tags[0][1].startsWith('lib/')) throw new Error('index.html cambió: no encuentro los <script>');
const scripts = ['js/tizen.js', ...tags.map(m => m[1])];
for (const m of tags) html = html.replace(m[0], '');
html = html.replace('</body>', '<script src="js/boot.js"></script>\n</body>');
// Huella de lo que NO viaja en code.json (librerías, imágenes, letras, servicio, config): si cambia, hay que reinstalar
const pkgHash = createHash('sha256');
// 19-12: del servicio no cuenta lo que es solo de LG (entre las marcas «SOLO LG»: métodos luna, actualizar la LG)
const forPkg = (d, f) => {
  const b = readFileSync(join(app, d, f));
  if (d !== 'service' || !f.endsWith('.js')) return b;
  return b.toString('utf8').replace(/\/\/ ==== SOLO LG \(inicio\) ====[\s\S]*?\/\/ ==== SOLO LG \(fin\) ====/g, '');
};
for (const d of ['lib', 'img', 'fonts', 'service']) for (const f of readdirSync(join(app, d)).sort()) pkgHash.update(f).update(forPkg(d, f));
pkgHash.update(readFileSync(join(tz, 'config.xml')));
const pkg = pkgHash.digest('hex').slice(0, 16);
writeFileSync(join(app, 'js', 'boot.js'), readFileSync(join(tz, 'boot.js'), 'utf8')
  .replace('@VERSION@', version).replace('@PKG@', pkg).replace('@SCRIPTS@', JSON.stringify(scripts)));
writeFileSync(idx, html);
const bodyHtml = html.slice(html.indexOf('<body>') + 6, html.indexOf('<script src="js/boot.js">')).trim();
const code = { version, pkg, body: bodyHtml,
  css: readFileSync(join(app, 'css', 'app.css'), 'utf8').replace(/url\(\.\.\//g, 'url('),
  scripts: scripts.map(s => [s, s.startsWith('lib/') ? null : readFileSync(join(app, s), 'utf8')]) };
writeFileSync(join(app, 'config.xml'), readFileSync(join(tz, 'config.xml'), 'utf8').replace('@VERSION@', version));

const dest = join(root, 'public/app/samsung');
mkdirSync(dest, { recursive: true });
const out = join(dest, 'tvchile.wgt');
rmSync(out, { force: true });
execFileSync('zip', ['-q', '-r', '-X', '-9', out, '.'], { cwd: app });
const buf = readFileSync(out);
writeFileSync(join(dest, 'code.json'), JSON.stringify(code));
writeFileSync(join(dest, 'version.json'), JSON.stringify({ version, pkg, size: buf.length, sha256: createHash('sha256').update(buf).digest('hex') }) + '\n');
rmSync(work, { recursive: true, force: true });
console.log(`Listo: public/app/samsung/tvchile.wgt (${version}, ${(buf.length / 1048576).toFixed(1)} MB)`);
