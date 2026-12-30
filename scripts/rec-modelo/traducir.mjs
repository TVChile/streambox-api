// Traduce al español con un modelo local (Helsinki-NLP/opus-mt-en-es): las etiquetas de la gente y las sinopsis en inglés
// Necesita: npm i @huggingface/transformers. ~35 etiquetas o ~2,5 sinopsis por segundo por procesador
// node run.mjs <entrada.json (lista)> <salida> <k> <de> <maxtok> <lote>
import { pipeline, env } from '@huggingface/transformers'; import { readFileSync, writeFileSync } from 'node:fs';
env.cacheDir='./cache'; const [,,inp,out,k,of,mt,bs]=process.argv; const L=JSON.parse(readFileSync(inp));
const p=await pipeline('translation','Xenova/opus-mt-en-es',{dtype:'q8',session_options:{intraOpNumThreads:1}});
const mine=L.map((x,i)=>i).filter(i=>i%of===+k).sort((a,b)=>L[a].length-L[b].length); const o={}; const t=Date.now();
for(let a=0;a<mine.length;a+=+bs){ const b=mine.slice(a,a+ +bs); const r=await p(b.map(i=>L[i]),{max_new_tokens:+mt}); b.forEach((i,j)=>o[i]=r[j].translation_text); if((a/bs)%40===0){writeFileSync(`${out}.${k}`,JSON.stringify(o)); console.log(k,a,mine.length,Math.round((Date.now()-t)/1000));} }
writeFileSync(`${out}.${k}`,JSON.stringify(o)); console.log('fin',k);
