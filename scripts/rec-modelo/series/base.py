# bloques de MovieLens y Amazon sobre los títulos juntos (+ los nuevos de Trakt) → A.npy, SM.npy, ids.npy
import numpy as np,pandas as pd,scipy.sparse as sp,time,sys,json,os
os.chdir('../amz'); sys.argv=['x','f']
exec(open('fold.py').read().split("def learn(E,w):")[0])
tk=np.load('../sr/items.npy').astype('i8')
s=np.load('../ml/split.npz'); imd=s['imdb'].astype('i8')*2; G=np.load('../ml/G.npy').astype('f4'); B=np.load('../ml/B.npy').astype('f4'); NM=len(G); d=np.diag(G).copy()
C=np.maximum(G/(np.sqrt(d)[:,None]*np.sqrt(d)[None,:]+20),0); C[np.diag_indices(NM)]=0; B[np.diag_indices(NM)]=0
nrm=lambda S:S/(np.sort(S,1)[:,-10:].mean(1,keepdims=True)+1e-6)
SM=nrm(C)+.3*nrm(B); del G,B,C; np.save('../sr/SM.npy',SM)
R=sp.csr_matrix((np.ones(tr.sum(),'f4'),(U[tr],I[tr])),shape=(nU,nI)); l=np.asarray(R.sum(1)).ravel(); Rw=sp.diags(1/np.sqrt(np.maximum(l,1)))@R; da=np.asarray(Rw.sum(0)).ravel()
at={int(x):k for k,x in enumerate(items)}
new=items[(cnt>=4)&~np.isin(items,imd)]; ids=np.r_[imd,np.union1d(new,tk[~np.isin(tk,imd)])]; allA=np.array([at.get(int(x),-1) if at.get(int(x),-1)>=0 and (cnt[at[int(x)]]>=4 or int(x) in set()) else -1 for x in ids]); M=len(ids)
ok=allA>=0; Rs=R[:,allA[ok]]; Cw=(Rs.T@Rw[:,allA[ok]]).toarray().astype('f4'); da2=da[allA[ok]]; Cw/=np.sqrt(da2+10)[:,None]*np.sqrt(da2+10)[None,:]; np.fill_diagonal(Cw,0)
A=np.zeros((M,M),'f4'); A[np.ix_(np.flatnonzero(ok),np.flatnonzero(ok))]=Cw; top=np.sort(A,1)[:,-10:].mean(1); A/=(top+np.median(top[ok])*.3)[:,None]
np.save('../sr/A.npy',A); np.save('../sr/ids.npy',ids); np.save('../sr/cntA.npy',np.where(ok,cnt[np.maximum(allA,0)],0)); print(M,NM,(ids%2).sum(),'listo',round(time.time()-t0))
