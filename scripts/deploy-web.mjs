// Publica la app web en Cloudflare Pages (tráfico estático gratis e ilimitado) en la raíz del dominio.
// Copia public/app a .web-dist/, escribe config.js con la URL y la clave de .web.vars y despliega.
import { cpSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';

const vars = Object.fromEntries(
  readFileSync('.web.vars', 'utf8')
    .split('\n')
    .map((l) => /^([A-Z_]+)=(.*)$/.exec(l.trim()))
    .filter(Boolean)
    .map((m) => [m[1], m[2]]),
);
for (const k of ['API_BASE', 'API_KEY', 'PAGES_PROJECT']) if (!vars[k]) throw new Error(`Falta ${k} en .web.vars`);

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
