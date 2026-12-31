# taste/guess/map con el modelo nuevo → carpeta de datos nueva. python3 gusto2.py <salida> <G.npy> [cfg]
import numpy as np,json,glob,sys,os,shutil
from j2 import fuse,svd,un,ids,NM
import j2
OUT=sys.argv[1]; os.makedirs(OUT,exist_ok=True); SRC='/home/user/streambox-api/scripts/rec-datos/'
for f in os.listdir(SRC): shutil.copy(SRC+f,OUT)
cfg=eval(sys.argv[2]) if len(sys.argv)>2 else (.3,.8,1,.3,.45,20,10,2)
s_,v=svd(fuse(*cfg),96); V=(v.T*np.sqrt(s_)).astype('f4'); L_=np.linalg.norm(V,axis=1)
os.chdir('..'); docs=json.load(open('docs.json')); X=np.concatenate([np.load(f).astype('f4') for f in sorted(glob.glob('dv/*.npy'))]); every=docs; docs=docs[:len(X)]
X2=np.concatenate([np.load(f).astype('f4') for f in sorted(glob.glob('dv2/*.npy'))]); docs=docs+json.load(open('docs2.json'))[:len(X2)]; X=np.concatenate([X,X2]); keys=[d['k'] for d in docs]; mu=X.mean(0); Xc=X-mu
P=np.frombuffer(open(SRC+'proj.bin','rb').read(),'<f4')[1024:1024+1024*128].reshape(1024,128)
num=lambda k:(int(k.split(':tt')[1])*2+(k[0]=='s')) if ':tt' in k else 0
nums=np.array([num(k) for k in keys],'u4'); q8=lambda A,k:np.round(A*k).clip(-127,127).astype('i1')
def vecs(name,n,V8): open(f'{OUT}/{name}','wb').write(np.array([len(n),0],'<u4').tobytes()+np.asarray(n,'<u4').tobytes()+V8.tobytes()); print(name,len(n))
D=json.load(open('dump.json')); cat={num(d['t']+':'+d['id']) for d in D if d['id'].startswith('tt')}|{num(d['k']) for d in every}
cA=np.load('sr/cntA.npy'); ml=np.load('ml/split.npz')['cnt']; cT=np.zeros(len(ids)); cT[j2.loc]=np.load('sr/cnt.npy'); mlc=np.r_[ml,np.zeros(len(ids)-NM)]
keep=np.array([int(i) in cat for i in ids])&(L_>1e-3); tids=ids[keep]; V=V[keep]; L_=L_[keep]; ok=((mlc>0)|(cT>0))[keep]; cnt=(mlc+cA+cT)[keep]
# Con poca gente (una teleserie que casi nadie anotó en Trakt) el gusto se junta con el que sale de qué trata
ix0={int(n):i for i,n in enumerate(nums)}; it0=np.array([j for j in range(len(tids)) if int(tids[j]) in ix0]); r0=np.array([ix0[int(tids[j])] for j in it0]); w0=np.sqrt(np.log1p(cnt[it0]))[:,None]; Y0=un(V[it0])
def fitB(A,Y,W,l): A=np.c_[A,np.ones(len(A),'f4')]; return np.linalg.solve((A*W).T@(A*W)+l*np.eye(A.shape[1]),(A*W).T@(Y*W)).astype('f4')
good=(tids[it0]%2==1)&(cnt[it0]>=60); B0=fitB(Xc[r0][good],Y0[good],w0[good],8); m=(tids[it0]%2==1); P0=un(np.c_[Xc[r0],np.ones(len(r0),'f4')]@B0); n0=cnt[it0][:,None]; K_=float(os.environ.get('MZ','40')); nv=un(n0/(n0+K_)*Y0+K_/(n0+K_)*P0); V[it0[m]]=(nv*L_[it0][:,None])[m]
vecs('taste.bin',tids.astype('u4'),q8(un(V),160)); open(f'{OUT}/taste_len.bin','wb').write(np.where(ok,L_,-L_).astype('<f4').tobytes()); print('series',(tids%2==1).sum(),'solo de Amazon',(~ok).sum())
ix={int(n):i for i,n in enumerate(nums)}; it=np.array([j for j in range(len(tids)) if int(tids[j]) in ix]); r=np.array([ix[int(tids[j])] for j in it]); Y=un(V[it]); W_=np.sqrt(np.log1p(cnt[it]))[:,None]
def ridge(A,l): A=np.c_[A,np.ones(len(A),'f4')]; return np.linalg.solve((A*W_).T@(A*W_)+l*np.eye(A.shape[1]),(A*W_).T@(Y*W_)).astype('f4')
g=nums>0; B=ridge(Xc[r],5); g2=g&~np.isin(nums,tids.astype('u4')); G=un(np.c_[Xc[g2],np.ones(g2.sum(),'f4')]@B); vecs('guess.bin',nums[g2],q8(G,300))
M=ridge(un(Xc@P)[r],.3); open(f'{OUT}/map.bin','wb').write(M.astype('<f4').tobytes()); print('mapa',M.shape)
