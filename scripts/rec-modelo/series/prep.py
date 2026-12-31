import pandas as pd,numpy as np,json
W=pd.read_parquet('tw.pq');R=pd.read_parquet('tr.pq');Q=pd.read_parquet('tq.pq')
r=R.drop_duplicates(['u','n']).set_index(['u','n']).r; W=W.drop_duplicates(['u','n']); W['r']=r.reindex(pd.MultiIndex.from_frame(W[['u','n']])).values
s=W.n%2==1
# gustó: serie con 4 capítulos o más (o nota 7+), película vista; nunca con nota 5 o menos
W['like']=np.where(W.r.notna(),W.r>=7,np.where(s,W.p>=4,True)); W=W[~((W.r<=5))]
W.loc[~W.l.between('2005-01-01','2026-01-01'),'l']='2010-01-01'
L=W[W.like][['u','n','l','p','r']]; L.to_parquet('likes.pq'); print(len(L),(L.n%2==1).sum())
D=json.load(open('../dump.json')); vis={int(d['id'][2:])*2+(d['t']=='series') for d in D if d['ok']==1 and d['id'].startswith('tt')}; cat={int(d['id'][2:])*2+(d['t']=='series') for d in D if d['id'].startswith('tt')}
c=L[L.n%2==1].n.value_counts(); print('series del catálogo con gente',sum(n in cat for n in c.index[c>=5]),'visibles',sum(n in vis for n in c.index[c>=5]),'de',sum(n%2 for n in vis), 'lo visto que está visible',c[[n in vis for n in c.index]].sum()/c.sum())
print('las más vistas que no están',[int(n)//2 for n in c.index[:400] if n not in vis][:20])
rng=np.random.default_rng(5); g=L[L.n%2==1].groupby('u').size(); us=rng.permutation(g.index[g>=20])[:1600]
T=[]; Lv=L[L.n.isin(vis)]
for u,x in Lv[Lv.u.isin(us)].groupby('u'):
    x=x.sort_values('l',ascending=True); se=x[x.n%2==1].n.values
    if len(se)<15: continue
    # lo que vio: mitad más antigua; lo que hay que adivinar: las series de la mitad más nueva
    cut=x.l.values[len(x)//2]; a=x[x.l<=cut].n.values; b=x[(x.l>cut)&(x.n%2==1)].n.values
    if len(a)<12 or len(b)<5 or not (a%2).any(): continue
    # como en una casa: al menos una serie en lo visto
    for n in (1,3,6,12):
        aa=a[::-1]; h=list(aa[:n]); 
        if not any(k%2 for k in h): h[-1]=next(k for k in aa if k%2)
        T.append([n,[int(k) for k in h],[int(k) for k in b],[int(k) for k in a]])
json.dump(T,open('test.json','w')); np.save('hold.npy',us); print('casos',len(T)//4, 'por adivinar',np.mean([len(t[2]) for t in T]))
