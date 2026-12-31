import pandas as pd,numpy as np,json,csv,re,unicodedata,collections
def norm(s): return re.sub(r'[^a-z0-9]+',' ',unicodedata.normalize('NFD',s.lower()).encode('ascii','ignore').decode()).strip()
D=json.load(open('../dump.json')); key=lambda d:int(d['id'][2:])*2+(d['t']=='series'); cat={key(d):d for d in D if d['id'].startswith('tt')}
m={k:v for k,v in json.load(open('q2i.json'))['m'].items() if re.match(r'^tt\d+$',v)}; W=pd.read_parquet('wkall.pq'); W=W[W.q.isin(m)]; W['id']=W.q.map(m).str[2:].astype(int)
kind={n//2:n for n in cat}; W['n']=W.id.map(kind); W=W[W.n.notna()]
today=pd.Timestamp('2026-12-31'); dd=pd.to_datetime(pd.Series(sorted(W.d.unique()))); base=open('dias.txt').read().split(); five=set(base[0::5])
age=lambda d:(today-pd.to_datetime(d)).dt.days
def daily(iso,sel,hl):
    days=pd.Series([d for d in W.d.unique() if sel(d)]); w=.5**(age(days)/hl); ww=dict(zip(days,w)); x=W[(W.iso==iso)&W.d.isin(ww)]; return (x.v*x.d.map(ww)).groupby(x.n).sum()/w.sum()
L={i:daily(i,lambda d:d in five,500) for i in ('CL','AR','PE','CO','MX')}; H={i:daily(i,lambda d:d>='2026-12-01',12) for i in ('CL','AR','PE','CO','MX')}
size={'CL':1,'AR':2.6,'PE':.72,'CO':1.6,'MX':5} # visitas totales comparadas con Chile
def mix(X): return .7*X['CL'].reindex(cat,fill_value=0)+.3*sum(X[i].reindex(cat,fill_value=0)/size[i] for i in size if i!='CL')/4*1.0
wl,wh=mix(L),mix(H)
by=collections.defaultdict(set)
for n,d in cat.items():
    for x in {norm(y) for y in [d['n'],d.get('dt') or '']+(d['names'] or '').split(' | ')}:
        if x: by[(n%2,x)].add(n)
N=collections.Counter(); NH=collections.Counter(); miss=collections.Counter(); wc={'CL':.7,'AR':.075,'PE':.075,'CO':.075,'MX':.075}
IM=json.load(open('nfmap.json')) if __import__('os').path.exists('nfmap.json') else {}
for r in csv.DictReader(open('nf.tsv'),delimiter='\t'):
    c=wc.get(r['country_iso2']); 
    if not c: continue
    k=int(r['category']=='TV'); t=r['show_title']; g=by.get((k,norm(t)))
    n=IM.get(f'{k}|{t}') or (max(g,key=lambda x:cat[x]['pop'] or 0) if g else None); p=c*(11-int(r['weekly_rank'])); a=(today-pd.Timestamp(r['week'])).days
    if not n or n not in cat: miss[(k,t)]+=p; continue
    N[n]+=p*.5**(a/700); NH[n]+=p*.5**(a/10) if a<45 else 0
nl=pd.Series(N).reindex(cat,fill_value=0.); nh=pd.Series(NH).reindex(cat,fill_value=0.)
if __name__=='__main__':
    print('wiki títulos',(wl>0).sum(),'netflix',(nl>0).sum()); 
    for nm,x in (('wiki',wl),('netflix',nl),('wiki ahora',wh),('netflix ahora',nh)):
        for k in (1,0): s=x[[n for n in x.index if n%2==k]].sort_values(ascending=False); print(nm,'series' if k else 'pelis',[(cat[n].get('dt') or cat[n]['n'],round(v,1),cat[n]['ok']) for n,v in s.head(22).items()])
    json.dump([[k,t,round(v)] for (k,t),v in miss.most_common(500)],open('miss.json','w')); print(miss.most_common(25))
