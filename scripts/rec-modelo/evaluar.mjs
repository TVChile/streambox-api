// Acierto del puntaje completo (gustos.js) con personas de verdad de MovieLens que el modelo no vio
import { readFileSync } from 'node:fs';
import { finder, scorer } from '../../worker/src/kernel.js';
import { scoreAll } from '../../worker/src/gustos.js';
import { unbundle } from '../../worker/src/semantico.js';
import { tasteOf } from '../../worker/src/recomienda.js';
import { genresOf, countriesOf, best } from '../../worker/src/gustos.js';
const b=readFileSync((process.env.REC||'rec0')+'/core.bin'); const ix=unbundle(b.buffer.slice(b.byteOffset,b.byteOffset+b.length)); ix.pos=finder(ix); ix.core=scorer(ix); ix.themeAt=new Map(ix.themes.map((t,k)=>[t,k]));
const T=JSON.parse(readFileSync('mltest.json')); const NOW=Date.now(); const res={};
const topVotes=new Set([...Array(ix.n).keys()].filter(i=>ix.flags[i]&1&&!(ix.ids[i]&1)).sort((a,b)=>ix.votes[b]-ix.votes[a]).slice(0,200));
export function run(name,fn,lim=T.length){ const r={},q={}; let ms=0; for(const [n,h,y] of T.slice(0,lim)){ const pos=h.map(x=>ix.pos.get(x*2)).filter(x=>x!=null); const Y=new Set(y.map(x=>ix.pos.get(x*2)).filter(x=>x!=null&&ix.flags[x]&1)); if(!pos.length||Y.size<5) continue;
  const hist={}; pos.forEach((i,k)=>{hist['movie:tt'+String(ix.ids[i]>>>1).padStart(7,'0')]={n:'x',y:1880+ix.yr[i],mc:1,l:NOW-k*864e5,f:NOW,g:genresOf(ix,i),co:countriesOf(ix,i),pp:[]}}); const t=tasteOf({hist,cw:[],list:[],q:[]},NOW); const seen=new Set(pos); const t0=performance.now(); const P=fn(ix,t,seen); ms+=performance.now()-t0;
  for(let i=0;i<ix.n;i++) if(ix.ids[i]&1) P[i]=-1; const top=best(ix,P,400); const a=top.slice(0,30).filter(i=>Y.has(i)).length/Math.min(30,Y.size); const Y2=[...Y].filter(i=>!topVotes.has(i)); const b2=top.filter(i=>!topVotes.has(i)).slice(0,30).filter(i=>Y.has(i)).length/Math.min(30,Y2.length||1); (r[n]||=[]).push(a); if(Y2.length>=4)(q[n]||=[]).push(b2); }
 const m=(o)=>[1,3,6,12].map(n=>(o[n]?.reduce((a,b)=>a+b,0)/(o[n]?.length||1)).toFixed(3)).join(' '); console.log(name.padEnd(34),'acierto@30 (1,3,6,12 vistas):',m(r),' no obvio:',m(q),(ms/lim).toFixed(1)+'ms'); }
if(process.argv[1].endsWith('evjs.mjs')){ run('puntaje completo',(ix,t,s)=>scoreAll(ix,t,s).p); run('solo conocidas',(ix)=>Float32Array.from(ix.votes,(v,i)=>ix.flags[i]&1?v:-1)); }
