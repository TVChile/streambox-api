# fama.bin (chile y público de hoy) y juntos.bin (qué ve junta la gente) → carpeta de datos. python3 fama.py <carpeta>
import sys,numpy as np; OUT=sys.argv[1]
from chile import wl,nl,wh,nh,cat
import json
from j2 import G,it,d
cnt=np.load('cnt.npy'); tk=dict(zip(it.tolist(),cnt.tolist())); mx=max(tk.values())
x=(wl+.6*nl); cl=(255*np.minimum(1,np.log2(1+2*x)/np.log2(241))).round().astype(int); t=np.array([round(255*np.log1p(tk.get(n,0))/np.log1p(mx)) for n in cat])
ids=np.array(list(cat)); ok=(cl.values>0)|(t>0); ids=ids[ok]; o=np.argsort(ids); print('títulos con fama',len(ids),'chile',(cl.values>0).sum(),'público de hoy',(t>0).sum())
open(OUT+'/fama.bin','wb').write(np.array([len(ids),0],'<u4').tobytes()+ids[o].astype('<u4').tobytes()+np.c_[cl.values[ok][o],t[ok][o]].astype('u1').tobytes())
# parecidos por lo que ve la gente: coseno, y lo que comparten de verdad (≥ 5 personas)
AL=float(sys.argv[2]) if len(sys.argv)>2 else .75; K=24; S=G/((d+20)[:,None]**.5*(d+30)[None,:]**AL); S[np.diag_indices(len(S))]=0; ser=it%2==1
incat=np.isin(it,np.array(list(cat))); S[:,~incat]=0
rows=np.flatnonzero(incat); nb=[];w=[]
for i in rows:
    v=S[i]*np.where(ser==ser[i],1,.7); t=np.argpartition(-v,K)[:K]; t=t[np.argsort(-v[t])]; top=v[t[:5]].mean()+.02; nb.append(it[t]); w.append(np.clip(np.round(255*v[t]/top*.8*cnt[i]/(cnt[i]+60)),0,255))
open(OUT+'/juntos.bin','wb').write(np.array([len(rows),K],'<u4').tobytes()+it[rows].astype('<u4').tobytes()+np.array(nb).astype('<u4').tobytes()+np.array(w).astype('u1').tobytes()); print('juntos',len(rows))
nm=lambda n:cat[n].get('dt') or cat[n]['n']
for q in (903747,108778,4574334,6470478,10919420,386676,475784,213338): 
    n=q*2+1; i=np.flatnonzero(it[rows]==n)
    if len(i): print(nm(n),'→',' · '.join(nm(int(z)) for z in nb[i[0]][:10]))
