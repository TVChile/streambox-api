import json,numpy as np,time,os,sys; from enc import *
while not os.path.exists('dv/021504.npy'): time.sleep(5)
os.system('pkill -f encdocs.py'); time.sleep(2)
X=json.load(open('textos.json')); ss=mk(4); os.makedirs('tv',exist_ok=True); t=time.time()
for k,L in (('T',X['T']),('V',X['V'])):
    for a in range(0,len(L),4096):
        f=f'tv/{k}{a:06d}.npy'
        if os.path.exists(f): continue
        np.save(f,encode(ss,L[a:a+4096],maxlen=64,bs=64).astype('f2')); print(k,a,len(L),round(time.time()-t),flush=True)
