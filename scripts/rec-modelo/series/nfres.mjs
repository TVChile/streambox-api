const {API_BASE,API_KEY}=process.env; import {readFileSync,writeFileSync,existsSync} from 'node:fs';
const M=JSON.parse(readFileSync('miss.json')).slice(0,480); const out={}; const t0=Date.now();
const P=[];for(let i=0;i<M.length;i+=12)P.push(M.slice(i,i+12));
await Promise.all([0,1,2].map(async()=>{while(P.length){const p=P.shift();const r=await fetch(`${API_BASE}/v1/resolve`,{method:'POST',headers:{'content-type':'application/json','x-api-key':API_KEY},body:JSON.stringify({items:p.map(([k,t])=>({name:t.replace(/ \(.*\)$/,''),type:k?'series':'movie',lang:'en'}))}),signal:AbortSignal.timeout(40000)}).then(r=>r.json()).catch(e=>({e:e.message}));(r.results||[]).forEach((x,i)=>{const id=x?.id||x; if(typeof id==='string'&&/^tt/.test(id))out[`${p[i][0]}|${p[i][1]}`]=Number(id.slice(2))*2+p[i][0];}); if(!r.results)console.log(r);}}));
writeFileSync('nfmap.json',JSON.stringify(out));console.log(Object.keys(out).length,'de',M.length,(Date.now()-t0)/1000);
