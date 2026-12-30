# Lee con el modelo los títulos que faltaban (docs2.json, de docs2.mjs) sin repetir los demás
import json,numpy as np,time,os; from enc import *
D=json.load(open('docs2.json')); ss=mk(3); os.makedirs('dv2',exist_ok=True); t=time.time()
for a in range(0,len(D),256):
    f=f'dv2/{a:06d}.npy'
    if os.path.exists(f): continue
    np.save(f,encode(ss,[d['t'] for d in D[a:a+256]],maxlen=220).astype('f2')); print(a,len(D),round(time.time()-t),flush=True)
