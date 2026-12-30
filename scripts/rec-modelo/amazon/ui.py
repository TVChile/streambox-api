import pandas as pd,pickle,numpy as np,time,pyarrow.csv as pc
t=time.time(); T=pc.read_csv('r.csv',convert_options=pc.ConvertOptions(include_columns=['user_id','parent_asin','rating'])); m=pickle.load(open('map.pkl','rb'))
df=T.to_pandas(); print(len(df),round(time.time()-t)); df['k']=df.parent_asin.map(m); df=df[df.k.notna()]; print('con título',len(df)); num=lambda k:int(k.split(':tt')[1])*2+(k[0]=='s'); u=df.k.unique(); nm={k:num(k) for k in u}; df['i']=df.k.map(nm).astype('int64'); df['u']=df.user_id.astype('category').cat.codes
g=df.groupby(['u','i']).rating.mean().reset_index(); c=g.groupby('u').i.transform('size'); g=g[(c>=2)&(c<=600)]; print('personas',g.u.nunique(),'notas',len(g),'series',(g.i%2).sum(),round(time.time()-t)); g.to_parquet('ui.parquet')
