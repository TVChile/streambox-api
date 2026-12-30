# Matriz de gustos (MovieLens 32M): positivos = nota >= 4 (o por encima del promedio de la persona)
import pyarrow.parquet as pq, numpy as np, scipy.sparse as sp, time
t=time.time()
L=pq.read_table('ml/links.parquet',columns=['movie_id','imdbId']).to_pydict()
imdb={m:int(i) for m,i in zip(L['movie_id'],L['imdbId']) if i}
R=pq.read_table('ml/ratings.parquet',columns=['user_id','movie_id','rating_value','event_at'])
u=R['user_id'].to_numpy(); m=R['movie_id'].to_numpy(); r=R['rating_value'].to_numpy().astype('f4'); ts=R['event_at'].cast('int64').to_numpy()
print('leido',time.time()-t,u.max(),m.max())
n=np.bincount(m); keep=np.flatnonzero(n>=40); 
pos=-np.ones(m.max()+1,'i4'); pos[keep]=np.arange(len(keep))
ok=pos[m]>=0; u,m,r,ts=u[ok],pos[m[ok]],r[ok],ts[ok]
np.savez('ml/r.npz',u=u.astype('i4'),m=m.astype('i4'),r=r,ts=ts,imdb=np.array([imdb.get(int(k),0) for k in keep]),n=n[keep])
print(len(keep),len(u),time.time()-t)
