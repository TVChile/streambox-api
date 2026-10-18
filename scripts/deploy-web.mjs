// Publica la app web en Cloudflare Pages (tráfico estático gratis e ilimitado) en la raíz del dominio.
// Copia public/app a .web-dist/, escribe config.js con la URL y la clave de .web.vars y despliega.
// Sin .web.vars (p. ej. en la nube) se usan variables de entorno: WEB_API_BASE, WEB_API_KEY, WEB_PAGES_PROJECT.
import { cpSync, existsSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';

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
cpSync('public/app', '.web-dist', { recursive: true });
writeFileSync(
  '.web-dist/config.js',
  `// Generado por scripts/deploy-web.mjs\nexport const API_BASE = ${JSON.stringify(vars.API_BASE)};\nexport const API_KEY = ${JSON.stringify(vars.API_KEY)};\n`,
);
// --cwd: desde la carpeta de la web, para que wrangler no lea el wrangler.toml de la API
execFileSync('npx', ['wrangler', 'pages', 'deploy', '.', '--cwd', '.web-dist', '--project-name', vars.PAGES_PROJECT, '--branch', 'main', '--commit-dirty=true'], {
  stdio: 'inherit',
  shell: process.platform === 'win32',
});
