# Las etiquetas que la gente les puso a las películas en MovieLens 32M, leídas con el mismo modelo (bge-m3): dicen de qué
# trata cada una mejor que la sinopsis («shipwreck», «time loop», «talking animals»). Salida: ml/tg.parquet, ml/tagv.*
import pandas as pd,numpy as np,json,time
t=pd.read_parquet('ml/tags.parquet'); l=pd.read_parquet('ml/links.parquet'); print(t.columns.tolist(),len(t),l.columns.tolist())
cat={int(d['k'][8:]) for d in json.load(open('docs.json')) if d['k'].startswith('movie:tt')}
l['imdb']=l['imdbId'].astype(str).str.replace('tt','').astype(int); t=t.merge(l[['movieId','imdb']],on='movieId'); t=t[t.imdb.isin(cat)]
t['tag']=t.tag.astype(str).str.lower().str.strip(); g=t.groupby(['imdb','tag']).userId.nunique().reset_index(name='n'); tc=g.groupby('tag').imdb.nunique(); tot=g.groupby('tag').n.sum()
print(len(t),g.imdb.nunique(),len(tc),(tc>=2).sum(),(tc>=3).sum(),(tc>=5).sum())
import re
bad=re.compile(r"^(dvd|vhs|bd-r|clv|netflix|imdb|owned|seen|watched|own|to see|must see|r:|library|cinema|oscar|afi|bd|erlend|dvd-|tumey|nudity|.*'s (dvd|movies)|boring|overrated|good|bad|great|excellent|awesome|favorite|.*less than 300 ratings|.*to watch.*|.*want.*|.*my .*|.*dvd.*|.*vod.*|.*stars?$|\d+.*)")
keep=[x for x in tc[tc>=3].index if 2<len(x)<40 and not bad.match(x)]; print(len(keep),keep[::400])
g=g[g.tag.isin(set(keep))]; g.to_parquet('ml/tg.parquet'); json.dump(keep,open('ml/tagv.json','w'))
print(g[g.imdb==120338].sort_values('n',ascending=False).head(25).tag.tolist())
from enc import *
s=time.time(); ss=mk(4); v=encode(ss,keep,maxlen=24,bs=128); np.save('ml/tagv.npy',v); print(round(time.time()-s))
