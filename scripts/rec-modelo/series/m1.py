import pandas as pd,numpy as np,json,scipy.sparse as sp,time
t0=time.time(); L=pd.read_parquet('likes.pq'); hold=set(np.load('hold.npy').tolist()); L=L[~L.u.isin(hold)]
D=json.load(open('../dump.json')); vis={int(d['id'][2:])*2+(d['t']=='series') for d in D if d['ok']==1 and d['id'].startswith('tt')}
c=L.n.value_counts(); items=np.sort(c.index[(c>=8)].values); items=items[np.isin(items,np.fromiter(vis,'i8'))|(c.reindex(items).values>=40)]; pos={int(n):i for i,n in enumerate(items)}
X=L[L.n.isin(pos)]; us,U=np.unique(X.u,return_inverse=True); I=np.searchsorted(items,X.n.values); R=sp.csr_matrix((np.ones(len(X),'f4'),(U,I)),shape=(len(us),len(items))); l=np.asarray(R.sum(1)).ravel(); print('títulos',len(items),'series',(items%2).sum(),'personas',len(us))
Rw=sp.diags(1/np.sqrt(l))@R*8; G=(R.T@Rw).toarray().astype('f4'); d=np.diag(G).copy(); np.save('G.npy',G); np.save('items.npy',items); np.save('cnt.npy',c.reindex(items).values)
T=json.load(open('test.json')); ser=np.flatnonzero(np.array([n%2==1 and int(n) in vis for n in items])); sp_=-np.ones(len(items),'i8'); sp_[ser]=np.arange(len(ser)); logp=np.log1p(c.reindex(items[ser]).values); logp/=logp.max(); Yall=[(n,[pos[x] for x in h if x in pos],[sp_[pos[x]] for x in y if x in pos and sp_[pos[x]]>=0],[sp_[pos[x]] for x in a if x in pos and sp_[pos[x]]>=0]) for n,h,y,a in T]
fam=np.argsort(-logp)[:100]
def ev(name,S,pw): # S: [items × ser]
    r={}
    for n,h,y,a in Yall:
        if not h or len(y)<5: continue
        q=S[h].sum(0); q=q/(np.sort(q)[-20]+1e-9)+pw*logp; q[a]=-9; t=np.argsort(-q)[:30]; Y=set(y); r.setdefault(n,[]).append((len(Y&set(t[:10]))/min(10,len(Y)),len(Y&set(t))/min(30,len(Y))))
    print(f'{name:28s} pop{pw}: @10',' '.join(f'{np.mean([x[0] for x in r[n]]):.3f}' for n in (1,3,6,12)),' @30',' '.join(f'{np.mean([x[1] for x in r[n]]):.3f}' for n in (1,3,6,12)),round(time.time()-t0),flush=True)
ev('solo conocidas',np.zeros((len(items),len(ser)),'f4'),1)
if __name__=='__main__':
    for al,sh in ((.5,20),(.35,20),(.6,30)):
        S=G[:,ser]/((d+sh)[:,None]**al*(d[ser]+sh)[None,:]**al); S[ser,np.arange(len(ser))]=0
        for pw in (0,.3): ev(f'coseno {al} {sh}',S,pw)
    for lam in (300,):
        A=G.astype('f8'); A[np.diag_indices(len(A))]+=lam; P=np.linalg.inv(A); B=(-P/np.diag(P)[None,:]).astype('f4'); B[np.diag_indices(len(B))]=0; np.save('B.npy',B)
        for pw in (0,.3): ev(f'EASE {lam}',B[:,ser],pw)
