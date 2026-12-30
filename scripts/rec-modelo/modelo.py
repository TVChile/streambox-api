# Arma los datos del modelo para scripts/rec-datos: sem.bin, words.bin, taste.bin, guess.bin, map.bin
import json,glob,numpy as np,scipy.sparse as sp,sys,time,re,unicodedata,os
OUT=sys.argv[1]; os.makedirs(OUT,exist_ok=True); t0=time.time()
def norm(s):
    s=unicodedata.normalize('NFD',s.lower()); s=''.join(ch for ch in s if not('\u0300'<=ch<='\u036f') and ch not in "'’`´"); return re.sub(r'[^a-z0-9]+',' ',s).strip()
un=lambda A:A/np.maximum(np.linalg.norm(A,axis=1,keepdims=True),1e-6)
docs=json.load(open('docs.json')); fs=sorted(glob.glob('dv/*.npy')); X=np.concatenate([np.load(f).astype('f4') for f in fs]); keys=[d['k'] for d in docs[:len(X)]]
mu=X.mean(0); Xc=X-mu; C=(Xc.T@Xc)/len(Xc); w,v=np.linalg.eigh(C); P=v[:,::-1][:,:128].astype('f4'); S=un(Xc@P); print('docs',len(X),'varianza',w[::-1][:128].sum()/w.sum(),round(time.time()-t0))
num=lambda k:(int(k.split(':tt')[1])*2+(k[0]=='s')) if ':tt' in k else 0
nums=np.array([num(k) for k in keys],'u4')
def vecs(name,n,V8): open(f'{OUT}/{name}','wb').write(np.array([len(n),0],'<u4').tobytes()+np.asarray(n,'<u4').tobytes()+V8.astype('i1').tobytes()); print(name,len(n),V8.nbytes>>10,'KB')
q8=lambda A,k:np.round(A*k).clip(-127,127).astype('i1')
g=nums>0; vecs('sem.bin',nums[g],q8(S[g],400))
# gusto de verdad (MovieLens)
s=np.load('ml/split.npz'); z=np.load('ml/svd.npz'); k=96; V=((z['v'][:k].T)*np.sqrt(z['s'][:k])).astype('f4'); im=s['imdb']; cnt=s['cnt']
cat={int(d['k'][8:]) for d in docs if d['k'].startswith('movie:tt')}; keep=np.array([int(i) in cat for i in im])&(np.linalg.norm(V,axis=1)>1e-3); sc=127/np.abs(V[keep]).max(); vecs('taste.bin',im[keep].astype('u4')*2,q8(V[keep],sc))
# mapa significado → gusto
ix={int(n):i for i,n in enumerate(nums)}; it=np.array([j for j in np.flatnonzero(keep) if int(im[j])*2 in ix]); r=np.array([ix[int(im[j])*2] for j in it]); Y=un(V[it]); W_=np.sqrt(np.log1p(cnt[it]))[:,None]
def ridge(A,l): A=np.c_[A,np.ones(len(A),'f4')]; return np.linalg.solve((A*W_).T@(A*W_)+l*np.eye(A.shape[1]),(A*W_).T@(Y*W_)).astype('f4')
B=ridge(Xc[r],5); g2=g&~np.isin(nums,(im[keep]*2).astype('u4')); G=un(np.c_[Xc[g2],np.ones(g2.sum(),'f4')]@B); vecs('guess.bin',nums[g2],q8(G,300))
M=ridge(S[r]*1.0,.3); open(f'{OUT}/map.bin','wb').write(M.astype('<f4').tobytes()); print('mapa',M.shape,'con gusto y texto',len(it))
# tabla de palabras
J=json.load(open('textos.json')); ld=lambda p:np.concatenate([np.load(f).astype('f4') for f in sorted(glob.glob(f'tv/{p}*.npy'))]); TT=ld('T'); VV=ld('V'); T=J['T'][:len(TT)]; voc=J['V'][:len(VV)]; pos={w:i for i,w in enumerate(voc)}
YT=un((TT-mu)@P); E0=(VV-mu)@P; rows=[];cols=[];val=[]
for i,t in enumerate(T):
    ws=[pos[w] for w in set(norm(t).split()) if w in pos]
    for w in ws: rows.append(i); cols.append(w); val.append(1/np.sqrt(len(ws)))
X_=sp.csr_matrix((np.array(val,'f4'),(rows,cols)),shape=(len(T),len(voc)))
f=np.asarray((X_>0).sum(0)).ravel(); idf=np.log(len(T)/(1+f)); E0=un(E0)*(np.clip(idf/idf.max(),.02,1)**1.0)[:,None]*0.6
Q=json.load(open('queries.json')); Dk={d['k'].split(':')[1]:i for i,d in enumerate(docs[:len(X)])}
STOP=set('el la lo los las un una unos unas de del al a ante con en entre para por sin sobre y e o u que se su sus the an of and or to in on at for with from by is'.split())
def test(name,qv,D):
    s=un(qv)@D.T; h1=h5=h10=0
    for i,(q,t) in enumerate(Q):
        if t not in Dk: continue
        p=(s[i]>s[i,Dk[t]]).sum(); h1+=p<1; h5+=p<5; h10+=p<10
    print(f'{name:26s} 1.º {h1}  entre 5 {h5}  entre 10 {h10}  de {len(Q)}',flush=True)
if len(sys.argv)>2:
    from enc import *; qs=encode(mk(4),[q for q,_ in Q]); np.save('qv.npy',qs)
qs=np.load('qv.npy'); test('modelo grande',qs,un(X)); test('128 números',(qs-mu)@P,S)
def qvec(E): return np.array([sum((E[pos[w]] for w in set(norm(q).split()) if w in pos),np.zeros(128)) for q,_ in Q])
test('palabras sin entrenar',qvec(E0),S)
for lam in (.3,1,3):
    A=X_.T@X_; R=X_.T@(YT-X_@E0); Z=np.zeros_like(E0); r_=R.copy(); p=r_.copy(); rs=(r_*r_).sum(0)
    for _ in range(40):
        Ap=A@p+lam*p; a=rs/np.maximum((p*Ap).sum(0),1e-12); Z+=a*p; r_-=a*Ap; rn=(r_*r_).sum(0); p=r_+(rn/np.maximum(rs,1e-12))*p; rs=rn
    E=E0+Z; test(f'palabras entrenadas λ{lam}',qvec(E),S)
    if lam==1: best_=E
E=best_; o=np.argsort(-f); txt='\n'.join(voc).encode(); E8=q8(E,127/np.quantile(np.abs(E),.9995)); open(f'{OUT}/words.bin','wb').write(np.array([len(voc),len(txt)],'<u4').tobytes()+txt+E8.tobytes()); test('palabras en 8 bits',qvec(E8.astype('f4')),S)
print('palabras',len(voc),round(time.time()-t0))
