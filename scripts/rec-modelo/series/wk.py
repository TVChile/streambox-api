import pandas as pd,glob,csv
F=[]
for f in sorted(glob.glob('wk/*.tsv')):
    d=f[3:13]; x=pd.read_csv(f,sep='\t',header=None,quoting=csv.QUOTE_NONE,names=['c','iso','p','pid','t','q','v'],dtype={'q':str}); x['d']=d; F.append(x[['iso','t','q','v','d']])
W=pd.concat(F); W=W[W.q.notna()&W.q.astype(str).str.match(r'^Q\d+$')]; W['v']=W.v.clip(0)
W.to_parquet('wkall.pq'); print(len(W),W.q.nunique(),W[W.iso=='CL'].q.nunique(), W.groupby('iso').v.sum()); print(W.groupby(['iso',W.d.str[:4]]).size().unstack())
