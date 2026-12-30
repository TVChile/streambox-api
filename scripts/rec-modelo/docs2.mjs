// Títulos del catálogo que el modelo todavía no leyó → docs2.json (dv_ids.bin: los ya leídos)
import { docOf, numOf } from '../rec-index.mjs'; import { readFileSync, writeFileSync } from 'node:fs'; import { gunzipSync } from 'node:zlib';
const R=new URL('../rec-datos/',import.meta.url).pathname; const b=readFileSync('dv_ids.bin'); const s=new Set(new Uint32Array(b.buffer.slice(b.byteOffset,b.byteOffset+b.length)));
const cine=JSON.parse(gunzipSync(readFileSync(R+'cinemeta.json.gz'))); const D=JSON.parse(readFileSync('dump.json')).filter(r=>numOf(r.t,r.id)&&!s.has(numOf(r.t,r.id))&&(r.n||r.dt)&&(r.ok===1||r.pop>25)); 
for(const r of D){const x=!r.ov&&cine[r.t+':'+r.id]; if(x){r.ov=x[0]; if(!r.g?.length) r.g=x[1]; if(!r.cast?.length) r.cast=x[3];}}
writeFileSync('docs2.json',JSON.stringify(D.map(r=>({k:r.t+':'+r.id,ok:r.ok,pop:r.pop,t:docOf(r)})))); console.log(D.length,D.filter(r=>r.ov).length, docOf(D[5]));
