# Prueba que NO se usa (ubicar las series por las películas de quienes las vieron: peor); su comienzo carga los datos para joint.py
import numpy as np,pandas as pd,scipy.sparse as sp,time,sys
t0=time.time(); un=lambda A:A/np.maximum(np.linalg.norm(A,axis=1,keepdims=True),1e-9)
rd=lambda f,d:(lambda b,n:(np.frombuffer(b[8:8+4*n],'<u4').astype('i8'),np.frombuffer(b[8+4*n:],'i1').reshape(n,d).astype('f4')))(*(lambda b:(b,int(np.frombuffer(b[:4],'<u4')[0])))(open('../../rec-datos/'+f,'rb').read()))
tid,TV=rd('taste.bin',96); gid,GV=rd('guess.bin',96); 
g=pd.read_parquet('ui.parquet'); g=g[g.rating>=4]; items=np.unique(np.concatenate([g.i.values,tid,gid])); pos={int(x):k for k,x in enumerate(items)}; I=np.searchsorted(items,g.i.values); us,U=np.unique(g.u.values,return_inverse=True); nI=len(items); nU=len(us)
E0=np.zeros((nI,96),'f4'); has=np.zeros(nI,'i1'); a=np.searchsorted(items,gid); E0[a]=un(GV); has[a]=1; a=np.searchsorted(items,tid); E0[a]=un(TV); has[a]=2
rng=np.random.default_rng(0); hold=rng.random(nU)<.12 if len(sys.argv)<2 else np.zeros(nU,bool); tr=~hold[U]
cnt=np.bincount(I[tr],minlength=nI); print('títulos con gente',(cnt>=5).sum(),'series',((cnt>=5)&(items%2==1)).sum(),'ML',((cnt>=10)&(has==2)).sum())
def learn(E,w):
    # vector de cada persona (sin el título mismo) → promedio de quienes gustaron de cada título → mapa al vector de verdad
    Iu,Uu=I[tr],U[tr]; ew=E*w[:,None]; US=sp.csr_matrix((np.ones(len(Iu),'f4'),(Uu,Iu)),shape=(nU,nI))@ew; X=np.zeros((nI,96),'f4'); n=np.zeros(nI,'f4')
    for a in range(0,len(Iu),400000):
        i,u=Iu[a:a+400000],Uu[a:a+400000]; v=US[u]-ew[i]; l=np.linalg.norm(v,axis=1); ok=l>.3; v=v[ok]/(l[ok]**.5)[:,None]; i=i[ok]; M=sp.csr_matrix((np.ones(len(i),'f4'),(i,np.arange(len(i)))),shape=(nI,len(i))); X+=M@v; n+=np.bincount(i,minlength=nI)
    mean=X.sum(0)/n.sum(); X=(X+3*mean)/(n+3)[:,None]-mean; r=np.flatnonzero((has==2)&(n>=15)); val=rng.random(len(r))<.15; W=np.sqrt(np.minimum(n[r],400))[:,None]
    def fit(r,W): A=X[r]*W; return np.linalg.solve(A.T@A+1e-3*len(r)*np.trace(A.T@A)/len(r)/96*np.eye(96),A.T@(E0[r]*W))
    B=fit(r[~val],W[~val]); P=un(X@B); print('  cos con el de verdad (15% apartado)',(P[r[val]]*E0[r[val]]).sum(1).mean().round(3),'solo el promedio',(un(E0[r].mean(0,keepdims=True))*E0[r[val]]).sum(1).mean().round(3)); B=fit(r,W); return un(X@B),n
w0=(has==2).astype('f4'); P1,n1=learn(E0,w0)
sh=lambda n,k:(n/(n+k))[:,None]
def mix(P,n,k=12): return np.where((has==2)[:,None],E0,un(sh(n,k)*P+(1-sh(n,k))*E0))
E1=mix(P1,n1); w1=np.where(has==2,1,np.minimum(n1/(n1+12),1)*.8).astype('f4'); P2,n2=learn(E1,w1); E2=mix(P2,n2)
if len(sys.argv)<2:
    # prueba: personas apartadas; se esconde una serie que les gustó
    S=np.flatnonzero((items%2==1)&(cnt>=3)); sp_=-np.ones(nI,'i8'); sp_[S]=np.arange(len(S)); logp=np.log1p(cnt[S]); logp=logp/logp.max()
    df=pd.DataFrame({'u':U[hold[U]],'i':I[hold[U]]}); L=[]; 
    for u,x in df.groupby('u').i:
        x=x.values; s=x[sp_[x]>=0]
        if len(s) and len(x)>=3: k=rng.choice(s); L.append((k,x[x!=k]))
    L=L[:6000]; print('casos',len(L),'series candidatas',len(S))
    for nm,E in (('texto (hoy)',E0),('gente 1',E1),('gente 2',E2),('solo gente',np.where((has==2)[:,None],E0,P2))):
        for pw in (0,.3,.6):
            r=[]
            for k,x in L:
                v=E[x].sum(0); v/=np.linalg.norm(v)+1e-9; s=E[S]@v+pw*logp; o=x[sp_[x]>=0]; s[sp_[o]]=-9; r.append((s>s[sp_[k]]).sum())
            r=np.array(r); print(f'{nm:14s} pop{pw}: entre 10 {np.mean(r<10):.3f}  entre 30 {np.mean(r<30):.3f}  entre 100 {np.mean(r<100):.3f}',flush=True)
    r=[]; 
    for k,x in L: s=logp.copy(); o=x[sp_[x]>=0]; s[sp_[o]]=-9; r.append((s>s[sp_[k]]).sum())
    r=np.array(r); print(f'solo popularidad: {np.mean(r<10):.3f} {np.mean(r<30):.3f} {np.mean(r<100):.3f}')
np.savez('fold.npz',items=items,E=E2,P=P2,n=n2,has=has); print(round(time.time()-t0))
