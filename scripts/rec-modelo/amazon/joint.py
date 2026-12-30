# Un solo espacio de gustos con películas y series: MovieLens (películas) + Amazon (series y lo que MovieLens no tiene).
# «python3 joint.py» mide con personas apartadas; «GA=2.3 python3 joint.py final» deja joint.npz para modelo.py
import numpy as np,pandas as pd,scipy.sparse as sp,time,sys,json,os
FINAL=len(sys.argv)>1 and sys.argv[1]=='final'; sys.argv=['x']+(['f'] if FINAL else [])
GA=float(os.environ.get("GA","1.6"))
exec(open('fold.py').read().split("def learn(E,w):")[0])
s=np.load('../ml/split.npz'); imd=s['imdb'].astype('i8')*2; G=np.load('../ml/G.npy').astype('f4'); B=np.load('../ml/B.npy').astype('f4'); NM=len(G); d=np.diag(G).copy()
C=np.maximum(G/(np.sqrt(d)[:,None]*np.sqrt(d)[None,:]+20),0); C[np.diag_indices(NM)]=0; B=B.copy(); B[np.diag_indices(NM)]=0
nrm=lambda S:S/(np.sort(S,1)[:,-10:].mean(1,keepdims=True)+1e-6)
SM=nrm(C)+.3*nrm(B); del G,B,C
# Amazon: personas → parecido entre todos los títulos
R=sp.csr_matrix((np.ones(tr.sum(),'f4'),(U[tr],I[tr])),shape=(nU,nI)); l=np.asarray(R.sum(1)).ravel(); Rw=sp.diags(1/np.sqrt(np.maximum(l,1)))@R; da=np.asarray(Rw.sum(0)).ravel()
mlset=set(imd.tolist()); new=np.flatnonzero((cnt>=4)&~np.isin(items,imd)); at={int(x):k for k,x in enumerate(items)}; mlA=np.array([at.get(int(x),-1) for x in imd]); allA=np.r_[mlA,new]; ids=np.r_[imd,items[new]]; M=len(ids); print('títulos juntos',M,'nuevos',len(new),'series',(ids%2==1).sum())
ok=allA>=0; Rs=R[:,allA[ok]]; Cw=(Rs.T@Rw[:,allA[ok]]).toarray().astype('f4'); da2=da[allA[ok]]; Cw/=np.sqrt(da2+10)[:,None]*np.sqrt(da2+10)[None,:]; np.fill_diagonal(Cw,0)
A=np.zeros((M,M),'f4'); A[np.ix_(np.flatnonzero(ok),np.flatnonzero(ok))]=Cw; top=np.sort(A,1)[:,-10:].mean(1); A/=(top+np.median(top[ok])*.3)[:,None]; del Cw; print('listo',round(time.time()-t0))
T=json.load(open('../mltest.json')); pML={int(x)//2:k for k,x in enumerate(imd)}
S=np.flatnonzero((items%2==1)&(cnt>=4)); jp={int(x):k for k,x in enumerate(ids)}; SJ=np.array([jp[int(items[x])] for x in S]); logp=np.log1p(cnt[S]); logp=logp/logp.max(); sp_=-np.ones(M,'i8'); sp_[SJ]=np.arange(len(S))
L=[]
if not FINAL:
    df=pd.DataFrame({'u':U[hold[U]],'i':[jp.get(int(items[x]),-1) for x in I[hold[U]]]}); df=df[df.i>=0]
    for u,x in df.groupby('u').i:
        x=x.values; q=x[sp_[x]>=0]
        if len(q) and len(x)>=3: k=rng.choice(q); L.append((k,x[x!=k]))
    L=L[:5000]
def evml(V):
    N=un(V); r={}
    for n,h,y in T[:500]:
        h=[pML[x] for x in h if x in pML]; y=[pML[x] for x in y if x in pML]
        if not h or len(y)<5: continue
        q=V[:NM]@N[h].sum(0); q[h]=-1e9; t=np.argpartition(-q,30)[:30]; r.setdefault(n,[]).append(len(set(t)&set(y))/min(30,len(y)))
    return ' '.join(f'{np.mean(r[n]):.3f}' for n in (1,3,6,12))
def evs(V):
    N=un(V); o=[]
    for pw in (0,.15,.4):
        r=[]
        for k,x in L:
            q=V[SJ]@N[x].sum(0); q=q/(np.sort(q)[-20]+1e-9)+pw*logp; z=x[sp_[x]>=0]; q[sp_[z]]=-9; r.append((q>q[sp_[k]]).sum())
        r=np.array(r); o.append(f'pop{pw} {np.mean(r<10):.3f}/{np.mean(r<30):.3f}/{np.mean(r<100):.3f}')
    return '  '.join(o)
def svd(S,k):
    N=len(S); Q=np.random.default_rng(0).standard_normal((N,k+16)).astype('f4'); Y=S@Q
    for _ in range(2): Y,_r=np.linalg.qr(Y); Z=S.T@Y; Z,_r=np.linalg.qr(Z); Y=S@Z
    Q,_r=np.linalg.qr(Y); u,s_,v=np.linalg.svd(Q.T@S,full_matrices=False); return s_[:k],v[:k]
for be,ga in (((.3,2.3),(.3,3.2)) if not FINAL else ((.3,GA),)):
    J=A*ga; J[:NM,:NM]=SM+be*A[:NM,:NM]; s_,v=svd(J,128); print(f'β{be} γ{ga}',round(time.time()-t0),flush=True)
    for k in (96,128): V=(v[:k].T*np.sqrt(s_[:k])).astype('f4'); print(f'  {k}: películas (1,3,6,12) {evml(V)}  series {evs(V) if L else ""}',flush=True)
    if FINAL: V=(v[:96].T*np.sqrt(s_[:96])).astype('f4'); np.savez('joint.npz',ids=ids,V=V,cnt=np.r_[np.where(mlA>=0,cnt[mlA],0),cnt[new]])
if not FINAL:
    z=np.load('../ml/svd.npz'); V0=((z['v'][:96].T)*np.sqrt(z['s'][:96])).astype('f4'); print('hoy 96: películas',evml(V0)); kn=lambda x:A[x][:,SJ].sum(0)
    r=[]
    for k,x in L: q=kn(x)+.1*logp; zz=x[sp_[x]>=0]; q[sp_[zz]]=-9; r.append((q>q[sp_[k]]).sum())
    r=np.array(r); print(f'series por parecido directo {np.mean(r<10):.3f}/{np.mean(r<30):.3f}/{np.mean(r<100):.3f}')
print(round(time.time()-t0))
