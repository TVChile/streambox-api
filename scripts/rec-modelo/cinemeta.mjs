// Lo que falta (sin ficha guardada): descripción, géneros, reparto y nota de Cinemeta (público), una vez
import { readFileSync, writeFileSync, existsSync } from 'node:fs';
const D=JSON.parse(readFileSync('dump.json')); const f='cine.json'; const got=existsSync(f)?JSON.parse(readFileSync(f)):{};
const todo=D.filter(r=>r.ok===1&&r.ov==null&&/^tt/.test(r.id)&&!(r.t+':'+r.id in got)).sort((a,b)=>b.pop-a.pop);
console.log('faltan',todo.length); const t0=Date.now(); let i=0,ok=0;
async function w(){ while(i<todo.length&&Date.now()-t0<95000){ const r=todo[i++]; try{ const x=await fetch(`https://v3-cinemeta.strem.io/meta/${r.t}/${r.id}.json`,{signal:AbortSignal.timeout(9000)}); if(!x.ok&&x.status!==404) continue; const m=(await x.json().catch(()=>({}))).meta||{}; got[r.t+':'+r.id]={ov:m.description||'',g:m.genres||m.genre||[],r:Number(m.imdbRating)||null,cast:(m.cast||[]).slice(0,6),dir:[].concat(m.director||[]),co:m.country||'',rt:m.runtime||'',n:m.name||'',y:m.year||''}; ok++; }catch{} } }
await Promise.all(Array.from({length:10},w)); writeFileSync(f,JSON.stringify(got)); console.log('listos',ok,'total',Object.keys(got).length,(Date.now()-t0)/1000);
