import numpy as np,json,time,sys,itertools
t0=time.time(); un=lambda A:A/np.maximum(np.linalg.norm(A,axis=1,keepdims=True),1e-9)
ids=np.load('ids.npy'); SM=np.load('SM.npy'); A=np.load('A.npy'); NM=len(SM); M=len(ids); jp={int(x):k for k,x in enumerate(ids)}
G=np.load('G.npy'); it=np.load('items.npy').astype('i8'); d=np.diag(G).copy(); loc=np.array([jp[int(x)] for x in it])
def trakt(al,sh,k):
    S=G/((d+sh)[:,None]**al*(d+sh)[None,:]**al); S[np.diag_indices(len(S))]=0; top=np.sort(S,1)[:,-k:].mean(1); S=S/(top+np.median(top)*.3)[:,None]; return S.astype('f4')
D=json.load(open('../dump.json')); vis={int(x['id'][2:])*2+(x['t']=='series') for x in D if x['ok']==1 and x['id'].startswith('tt')}
ser=np.array([k for k,x in enumerate(ids) if x%2 and int(x) in vis]); sp_=-np.ones(M,'i8'); sp_[ser]=np.arange(len(ser))
cT=np.zeros(M); cT[loc]=np.load('cnt.npy'); logp=np.log1p(cT[ser]); logp/=logp.max()
T=json.load(open('test.json')); YA=[(n,[jp[x] for x in h if x in jp],[sp_[jp[x]] for x in y if x in jp and sp_[jp[x]]>=0],[sp_[jp[x]] for x in a if x in jp and sp_[jp[x]]>=0]) for n,h,y,a in T]
ML=json.load(open('../mltest.json')); pML={int(x)//2:k for k,x in enumerate(ids[:NM])}
def evml(V):
    N=un(V); r={}
    for n,h,y in ML[:500]:
        h=[pML[x] for x in h if x in pML]; y=[pML[x] for x in y if x in pML]
        if not h or len(y)<5: continue
        q=V[:NM]@N[h].sum(0); q[h]=-1e9; t=np.argpartition(-q,30)[:30]; r.setdefault(n,[]).append(len(set(t)&set(y))/min(30,len(y)))
    return ' '.join(f'{np.mean(r[n]):.3f}' for n in (1,3,6,12))
def evt(V,pws=(0,.3)):
    N=un(V); o=[]
    for pw in pws:
        r={}
        for n,h,y,a in YA:
            if not h or len(y)<5: continue
            q=V[ser]@N[h].sum(0); q=q/(np.sort(q)[-20]+1e-9)+pw*logp; q[a]=-9; t=np.argpartition(-q,30)[:30]; t=t[np.argsort(-q[t])]; Y=set(y); r.setdefault(n,[]).append((len(Y&set(t[:10]))/min(10,len(Y)),len(Y&set(t))/min(30,len(Y))))
        o.append(f'p{pw} @10 '+' '.join(f'{np.mean([x[0] for x in r[n]]):.3f}' for n in (1,3,6,12))+' @30 '+' '.join(f'{np.mean([x[1] for x in r[n]]):.3f}' for n in (1,3,6,12)))
    return ' | '.join(o)
def svd(S,k):
    N=len(S); Q=np.random.default_rng(0).standard_normal((N,k+16)).astype('f4'); Y=S@Q
    for _ in range(2): Y,_r=np.linalg.qr(Y); Z=S.T@Y; Z,_r=np.linalg.qr(Z); Y=S@Z
    Q,_r=np.linalg.qr(Y); u,s_,v=np.linalg.svd(Q.T@S,full_matrices=False); return s_[:k],v[:k]
def fuse(be,ga,gt,gm,al=.5,sh=20,k=10,ms=1.):
    J=A*ga; J[:NM,:NM]=ms*(SM+be*A[:NM,:NM]); Tk=trakt(al,sh,k)*gt; mm=loc<NM
    Tk[np.ix_(mm,mm)]*=gm; J[np.ix_(loc,loc)]+=Tk; return J
if __name__=='__main__':
    print('carga',round(time.time()-t0),'series visibles con gente',len(ser),flush=True)
    for cfg in eval(sys.argv[1]):
        s_,v=svd(fuse(*cfg),96); V=(v.T*np.sqrt(s_)).astype('f4'); print(cfg,'pelis',evml(V),'| series',evt(V),round(time.time()-t0),flush=True)
