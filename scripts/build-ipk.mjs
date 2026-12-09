// Arma la app de LG (webOS) en un .ipk, sin necesitar las herramientas de LG (ares-package).
// Un .ipk es un archivo «ar» con: debian-binary ("2.0"), control.tar.gz (datos del paquete) y data.tar.gz (la app en
// usr/palm/applications/<id>/ + usr/palm/packages/<id>/packageinfo.json). Es lo mismo que arma ares-package.
// Uso: node scripts/build-ipk.mjs  →  public/app/lg/tvchile.ipk (+ version.json), que se publica con la web.
import { execFileSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, cpSync, writeFileSync, readFileSync, statSync, readdirSync, rmSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { tmpdir } from 'node:os';
import { createHash } from 'node:crypto';

const root = dirname(dirname(new URL(import.meta.url).pathname));
const src = join(root, 'webos');
const info = JSON.parse(readFileSync(join(src, 'appinfo.json'), 'utf8'));
const id = info.id, version = info.version;

const work = mkdtempSync(join(tmpdir(), 'ipk-'));
const data = join(work, 'data'), ctl = join(work, 'control');
const appDir = join(data, 'usr/palm/applications', id);
mkdirSync(appDir, { recursive: true });
// La app, sin la documentación ni el servicio
for (const f of readdirSync(src)) if (f !== 'README.md' && f !== 'service') cpSync(join(src, f), join(appDir, f), { recursive: true });
// El servicio (Node, corre en la TV: cabeceras, retroceder y precarga de En vivo) va en usr/palm/services/<id del servicio>/
const svcSrc = join(src, 'service');
const services = [];
try {
  const svc = JSON.parse(readFileSync(join(svcSrc, 'services.json'), 'utf8'));
  const svcDir = join(data, 'usr/palm/services', svc.id);
  mkdirSync(svcDir, { recursive: true });
  for (const f of readdirSync(svcSrc)) cpSync(join(svcSrc, f), join(svcDir, f), { recursive: true });
  services.push(svc.id);
} catch (e) { if (e.code !== 'ENOENT') throw e; }
const pkgDir = join(data, 'usr/palm/packages', id);
mkdirSync(pkgDir, { recursive: true });
writeFileSync(join(pkgDir, 'packageinfo.json'), JSON.stringify({ app: id, id, loc_name: info.title, package_format_version: 2, vendor: info.vendor, version, ...(services.length ? { services } : {}) }, null, 2));

function du(p) { const s = statSync(p); return s.isDirectory() ? readdirSync(p).reduce((a, f) => a + du(join(p, f)), 0) : s.size; }
mkdirSync(ctl);
writeFileSync(join(ctl, 'control'), [
  `Package: ${id}`, `Version: ${version}`, 'Section: misc', 'Priority: optional', 'Architecture: all',
  `Installed-Size: ${Math.ceil(du(data) / 1024)}`, 'Maintainer: N/A <nomail@example.com>', `Description: ${info.title}`,
  'webOS-Package-Format-Version: 2', 'webOS-Packager-Version: x.y.x', ''
].join('\n'));

const tarOpts = ['--owner=0', '--group=0', '--numeric-owner', '--sort=name', '--mtime=@0', '-czf'];
execFileSync('tar', [...tarOpts, join(work, 'control.tar.gz'), '-C', ctl, '.']);
execFileSync('tar', [...tarOpts, join(work, 'data.tar.gz'), '-C', data, '.']);
writeFileSync(join(work, 'debian-binary'), '2.0\n');

// Archivo «ar» (formato común de los .deb/.ipk)
function arEntry(name, buf) {
  const h = (s, n) => String(s).padEnd(n, ' ');
  const head = h(name, 16) + h(0, 12) + h(0, 6) + h(0, 6) + h('100644', 8) + h(buf.length, 10) + '`\n';
  const parts = [Buffer.from(head, 'ascii'), buf];
  if (buf.length % 2) parts.push(Buffer.from('\n'));
  return Buffer.concat(parts);
}
const out = Buffer.concat([
  Buffer.from('!<arch>\n'),
  arEntry('debian-binary', readFileSync(join(work, 'debian-binary'))),
  arEntry('control.tar.gz', readFileSync(join(work, 'control.tar.gz'))),
  arEntry('data.tar.gz', readFileSync(join(work, 'data.tar.gz')))
]);

const dest = join(root, 'public/app/lg');
mkdirSync(dest, { recursive: true });
writeFileSync(join(dest, 'tvchile.ipk'), out);
writeFileSync(join(dest, 'version.json'), JSON.stringify({ id, version, size: out.length, sha256: createHash('sha256').update(out).digest('hex') }) + '\n');
// 09-12 (actualizar desde la TV, aprobado en /lg): cada versión queda también con su número y en versions.json, de la
// más vieja a la más nueva. Se guardan las últimas KEEP (las más viejas se borran: nadie las va a pedir)
const KEEP = 6, sha = createHash('sha256').update(out).digest('hex'), file = `tvchile-${version}.ipk`;
writeFileSync(join(dest, file), out);
let list = [];
try { list = JSON.parse(readFileSync(join(dest, 'versions.json'), 'utf8')); } catch { list = []; }
list = list.filter((b) => b.version !== version);
list.push({ version, size: out.length, sha256: sha, file, at: Date.now() });
const num = (v) => v.split('.').map((n) => parseInt(n, 10) || 0);
list.sort((a, b) => { const x = num(a.version), y = num(b.version); for (let i = 0; i < 4; i++) if ((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) - (y[i] || 0); return 0; });
for (const old of list.slice(0, Math.max(0, list.length - KEEP))) rmSync(join(dest, old.file), { force: true });
list = list.slice(-KEEP);
writeFileSync(join(dest, 'versions.json'), JSON.stringify(list) + '\n');
rmSync(work, { recursive: true, force: true });
console.log(`Listo: public/app/lg/tvchile.ipk (${id} ${version}, ${(out.length / 1024).toFixed(0)} KB)`);
