import json,numpy as np,time,os; from enc import *
D=json.load(open('docs.json')); ss=mk(4); os.makedirs('dv',exist_ok=True); t=time.time()
for a in range(0,len(D),1024):
    f=f'dv/{a:06d}.npy'
    if os.path.exists(f): continue
    v=encode(ss,[d['t'] for d in D[a:a+1024]],maxlen=220); np.save(f,v.astype('f2')); print(a,round(time.time()-t),flush=True)
