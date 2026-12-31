# Lo visto por 12.000 personas en Trakt (huggingface.co/datasets/jahb57/trakt_users_12k, t0.pq y t1.pq) → tw.pq (vistas),
# tr.pq (notas) y tq.pq (lista): número de persona y número de título. Los nombres de usuario no se leen ni se guardan
import pyarrow.parquet as pq, pyarrow.compute as pc, numpy as np, pandas as pd
out=[]; rat=[]; base=0; wl=[]
def explode(col):
    off=col.offsets.to_numpy(); n=np.diff(off); return np.repeat(np.arange(len(n)),n), col.flatten()
def num(a): return pd.Series(a.to_pandas()).str.extract(r'^tt(\d{1,9})$')[0].astype(float)
for f in ['t0.pq','t1.pq']:
    F=pq.ParquetFile(f)
    for g in range(F.num_row_groups):
        T=F.read_row_group(g,columns=['watched_movies_json','watched_shows_json','ratings_json','watchlist_json'])
        for name,kind,k in (('watched_movies_json','movie',0),('watched_shows_json','show',1)):
            u,x=explode(T[name].combine_chunks()); out.append(pd.DataFrame({'u':u+base,'n':num(pc.struct_field(x,[kind,'ids','imdb']))*2+k,'p':pc.struct_field(x,'plays').to_pandas().values,'l':pc.struct_field(x,'last_watched_at').to_pandas().str[:10].values}))
        for name,L in (('ratings_json',rat),('watchlist_json',wl)):
            u,x=explode(T[name].combine_chunks()); ty=pc.struct_field(x,'type').to_pandas(); a=num(pc.struct_field(x,['movie','ids','imdb'])); b=num(pc.struct_field(x,['show','ids','imdb']))
            L.append(pd.DataFrame({'u':u+base,'n':np.where(ty=='movie',a*2,np.where(ty=='show',b*2+1,np.nan)),'r':pc.struct_field(x,'rating').to_pandas().values if name[0]=='r' else 1}))
        base+=T.num_rows
for d,f in ((pd.concat(out),'tw'),(pd.concat(rat),'tr'),(pd.concat(wl),'tq')): d=d.dropna(subset=['n']); d['n']=d['n'].astype(np.int64); d.to_parquet(f+'.pq')
