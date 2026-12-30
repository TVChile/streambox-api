import numpy as np, scipy.sparse as sp, json, time
from scipy.linalg import lapack
t0=time.time()
z=np.load('ml/r.npz'); u,m,r,ts,imdb,n=[z[k] for k in('u','m','r','ts','imdb','n')]
D=json.load(open('dump.json')); cat={int(d['id'][2:]):d for d in D if d['t']=='movie' and d['id'].startswith('tt')}
incat=np.array([i in cat for i in imdb]); okc=np.array([cat[i]['ok']==1 if i in cat else False for i in imdb])
print('items',len(imdb),'en catalogo',incat.sum(),'visibles',okc.sum())
# items: catálogo (visible o no) + los muy vistos que no están (sirven de fuente)
keep=np.flatnonzero(incat|(n>=2000)); pos=-np.ones(len(imdb),'i4'); pos[keep]=np.arange(len(keep)); print('entran',len(keep))
g=(r>=4)&(pos[m]>=0)
U,M,T=u[g],pos[m[g]],ts[g]
# separar personas de prueba: 20.000 al azar con 8+ positivos
rng=np.random.default_rng(1); cnt=np.bincount(U,minlength=u.max()+1)
test=rng.choice(np.flatnonzero(cnt>=12),20000,replace=False); ist=np.zeros(len(cnt),bool); ist[test]=True
N=len(keep); tr=~ist[U]
w=1/np.sqrt(np.maximum(cnt,1))  # personas con miles de notas no mandan
X=sp.csr_matrix((np.ones(tr.sum(),'f4')*(w[U[tr]]*8).astype('f4').clip(0.05,1),(U[tr],M[tr])),shape=(len(cnt),N))
G=(X.T@X).toarray().astype('f4'); print('gram',time.time()-t0)
np.save('ml/G.npy',G); np.savez('ml/split.npz',keep=keep,imdb=imdb[keep],ok=okc[keep],cnt=np.bincount(M,minlength=N))
te=~tr; o=np.lexsort((T[te],U[te])); np.savez('ml/test.npz',U=U[te][o],M=M[te][o])
print(time.time()-t0)
