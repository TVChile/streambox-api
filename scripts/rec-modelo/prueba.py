import numpy as np, json
s=np.load('ml/split.npz'); te=np.load('ml/test.npz'); im=s['imdb']; U,M=te['U'],te['M']; b=np.flatnonzero(np.r_[True,U[1:]!=U[:-1]]); b=np.r_[b,len(U)]
rng=np.random.default_rng(7); out=[]
for a,e in list(zip(b[:-1],b[1:]))[6000:8000]:
    it=rng.permutation(M[a:e]); 
    if len(it)<16: continue
    n=int(rng.choice([1,3,6,12])); 
    if len(it)-n<8: continue
    out.append([n,[int(im[x]) for x in it[:n]],[int(im[x]) for x in it[n:]]])
json.dump(out[:900],open('mltest.json','w')); print(len(out))
