# Arma los datos del modelo para scripts/rec-datos: sem.bin, words.bin, taste.bin, guess.bin, map.bin
import json,glob,numpy as np,scipy.sparse as sp,sys,time,re,unicodedata,os
OUT=sys.argv[1]; os.makedirs(OUT,exist_ok=True); t0=time.time()
def norm(s):
    s=unicodedata.normalize('NFD',s.lower()); s=''.join(ch for ch in s if not('\u0300'<=ch<='\u036f') and ch not in "'’`´"); return re.sub(r'[^a-z0-9]+',' ',s).strip()
un=lambda A:A/np.maximum(np.linalg.norm(A,axis=1,keepdims=True),1e-6)
docs=json.load(open('docs.json')); fs=sorted(glob.glob('dv/*.npy')); X=np.concatenate([np.load(f).astype('f4') for f in fs]); every=docs; docs=docs[:len(X)]
if os.path.exists('docs2.json') and glob.glob('dv2/*.npy'): # los que se leyeron después (encdocs2.py)
    X2=np.concatenate([np.load(f).astype('f4') for f in sorted(glob.glob('dv2/*.npy'))]); docs+=json.load(open('docs2.json'))[:len(X2)]; X=np.concatenate([X,X2])
keys=[d['k'] for d in docs]
mu=X.mean(0); Xc=X-mu
# Las etiquetas que la gente les puso a las películas en MovieLens (etiquetas.py: «shipwreck», «time loop»…), con el mismo modelo
Y_=un(Xc)
if os.path.exists('ml/tagv.npy'):
    import pandas as pd
    tg=pd.read_parquet('ml/tg.parquet'); tv=np.load('ml/tagv.npy').astype('f4'); tn=json.load(open('ml/tagv.json')); tp={w:i for i,w in enumerate(tn)}; row={int(k[8:]):i for i,k in enumerate(keys) if k.startswith('movie:tt')}
    tg=tg[tg.imdb.isin(row)]; tr=r=tg.imdb.map(row).values; tc=c=tg.tag.map(tp).values; idf=np.log(len(row)/(1+np.bincount(c,minlength=len(tn))))
    M=sp.csr_matrix((np.log1p(tg.n.values)*idf[c],(r,c)),shape=(len(X),len(tn))); has=np.minimum(np.asarray((M>0).sum(1)).ravel(),15)/15
    Y_=un(Y_+.5*un(np.asarray(M@un(tv-tv.mean(0)),'f4'))*has[:,None].astype('f4')); print('con etiquetas de la gente',(has>0).sum())
C=(Y_.T@Y_)/len(Y_); w,v=np.linalg.eigh(C); P=v[:,::-1][:,:128].astype('f4'); S=un(Y_@P); print('docs',len(X),'varianza',w[::-1][:128].sum()/w.sum(),round(time.time()-t0))
num=lambda k:(int(k.split(':tt')[1])*2+(k[0]=='s')) if ':tt' in k else 0
nums=np.array([num(k) for k in keys],'u4')
def vecs(name,n,V8): open(f'{OUT}/{name}','wb').write(np.array([len(n),0],'<u4').tobytes()+np.asarray(n,'<u4').tobytes()+V8.astype('i1').tobytes()); print(name,len(n),V8.nbytes>>10,'KB')
q8=lambda A,k:np.round(A*k).clip(-127,127).astype('i1')
g=nums>0; vecs('sem.bin',nums[g],q8(S[g],400))
# gusto de verdad: MovieLens + Amazon en un solo espacio (amazon/joint.py). ids = número de IMDb × 2 (+1 si es serie)
z=np.load('amz/joint.npz'); tids=z['ids'].astype('i8'); V=z['V'].astype('f4'); cnt=z['cnt']; ml=np.load('ml/split.npz'); mlc={int(i)*2:int(n) for i,n in zip(ml['imdb'],ml['cnt'])}
cat=set(num(d['k']) for d in every+docs); L_=np.linalg.norm(V,axis=1); keep=np.array([int(i) in cat for i in tids])&(L_>1e-3); V=V[keep]; tids=tids[keep]; L_=L_[keep]; cnt=np.array([mlc.get(int(i),c) for i,c in zip(tids,cnt[keep])])
isml=np.array([int(i) in mlc for i in tids]); vecs('taste.bin',tids.astype('u4'),q8(un(V),160)); open(f'{OUT}/taste_len.bin','wb').write(np.where(isml,L_,-L_).astype('<f4').tobytes()); print('de MovieLens',isml.sum(),'series',(tids%2==1).sum(),'recorte',(np.abs(un(V)*160)>127).mean())
# mapa significado → gusto
ix={int(n):i for i,n in enumerate(nums)}; it=np.array([j for j in range(len(tids)) if int(tids[j]) in ix]); r=np.array([ix[int(tids[j])] for j in it]); Y=un(V[it]); W_=np.sqrt(np.log1p(cnt[it]))[:,None]
def ridge(A,l): A=np.c_[A,np.ones(len(A),'f4')]; return np.linalg.solve((A*W_).T@(A*W_)+l*np.eye(A.shape[1]),(A*W_).T@(Y*W_)).astype('f4')
B=ridge(Xc[r],5); g2=g&~np.isin(nums,tids.astype('u4')); G=un(np.c_[Xc[g2],np.ones(g2.sum(),'f4')]@B); vecs('guess.bin',nums[g2],q8(G,300))
M=ridge(un(Xc@P)[r]*1.0,.3); open(f'{OUT}/map.bin','wb').write(M.astype('<f4').tobytes()); print('mapa',M.shape,'con gusto y texto',len(it))
# tabla de palabras
J=json.load(open('textos.json')); ld=lambda p:np.concatenate([np.load(f).astype('f4') for f in sorted(glob.glob(f'tv/{p}*.npy'))]); TT=ld('T'); VV=ld('V'); T=J['T'][:len(TT)]; voc=J['V'][:len(VV)]; 
if os.path.exists('ml/tagv_es.json'): # cada etiqueta, en inglés y traducida, enseña sus palabras (y las que faltaban)
    te=json.load(open('ml/tagv_es.json')); T=T+tn+te; TT=np.concatenate([TT,tv,tv]); have=set(voc); ex=sorted({w for x in tn+te for w in norm(x).split()}-have); voc=voc+ex; VV=np.concatenate([VV,np.tile(mu,(len(ex),1)).astype('f4')]); print('palabras nuevas',len(ex))
    import gzip
    bad=re.compile(r'\b(nude|nudity|naked|sex|crotch|butt|breasts?|topless|masturb|rape|penis|erotic)'); keep={}; tw=np.log1p(tg.n.values)*np.log(len(row)/(1+np.bincount(tc,minlength=len(tn))))[tc]
    for i,j,w in sorted(zip(tr,tc,tw),key=lambda x:(x[0],-x[2])):
        l=keep.setdefault(keys[i],[])
        if len(l)<45 and te[j] and not bad.search(tn[j]): l.append(te[j])
    gzip.open(f'{OUT}/etiquetas.json.gz','wt',compresslevel=9).write(json.dumps({k:'|'.join(l) for k,l in keep.items()},ensure_ascii=False)); print('etiquetas en español',len(keep),os.path.getsize(f'{OUT}/etiquetas.json.gz')>>10,'KB')
pos={w:i for i,w in enumerate(voc)}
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
A=X_.T@X_
for lam in (1,):
    R=X_.T@(YT-X_@E0); Z=np.zeros_like(E0); r_=R.copy(); p=r_.copy(); rs=(r_*r_).sum(0)
    for _ in range(25):
        Ap=A@p+lam*p; a=rs/np.maximum((p*Ap).sum(0),1e-12); Z+=a*p; r_-=a*Ap; rn=(r_*r_).sum(0); p=r_+(rn/np.maximum(rs,1e-12))*p; rs=rn
    E=E0+Z; test(f'palabras entrenadas λ{lam}',qvec(E),S)
    if lam==1: best_=E
E=best_; o=np.argsort(-f); txt='\n'.join(voc).encode(); E8=q8(E,127/np.quantile(np.abs(E),.9995)); open(f'{OUT}/words.bin','wb').write(np.array([len(voc),len(txt)],'<u4').tobytes()+txt+E8.tobytes()); test('palabras en 8 bits',qvec(E8.astype('f4')),S)
print('palabras',len(voc),round(time.time()-t0))
# El centro de lo que se escribe, leído con las palabras y con el modelo: se le resta a cada búsqueda. Sin eso, unos pocos
# títulos «de todo un poco» salían en casi todas (medido: entre los 5 primeros, de 34 a 37 con palabras y de 37 a 39 con el modelo)
import random; random.seed(1); L=[i for i,t in enumerate(T[:len(J['T'])]) if 3<=len(t.split())<=14 and i<len(YT)]; L=random.sample(L,4000)
def qv(E,ts): return un(np.array([sum((E[pos[w]] for w in set(norm(t).split()) if w in pos),np.zeros(128)) for t in ts]))
cw=qv(E8.astype('f4'),[T[i] for i in L]).mean(0); cm=YT[L].mean(0); print('centros',np.linalg.norm(cw).round(2),np.linalg.norm(cm).round(2))
open(f'{OUT}/proj.bin','wb').write(b''.join(a.astype('<f4').tobytes() for a in (mu,P,cw,cm)))
z=lambda q,c:(un(q)-c)
test('palabras centradas',z(qvec(E8.astype('f4')),cw),S); test('modelo centrado',z((qs-mu)@P,cm),S)
