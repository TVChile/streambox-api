# Textos cortos en español para enseñarle a la tabla de palabras a apuntar igual que el modelo grande
import json,re,random,unicodedata,collections
random.seed(3)
def norm(s):
    s=unicodedata.normalize('NFD',s.lower()); s=''.join(ch for ch in s if not('\u0300'<=ch<='\u036f') and ch not in "'’`´"); return re.sub(r'[^a-z0-9]+',' ',s).strip()
D=json.load(open('dump.json')); C=json.load(open('cine.json')); T=[]
ES=set(norm(l.split(' ')[0]) for l in open('es50k.txt').read().split('\n')[:8000])
isES=lambda t:sum(w in ES for w in norm(t).split())/max(1,len(norm(t).split()))>.62
sents=[]
for d in D:
    ov=d['ov'] or (C.get(d['t']+':'+d['id']) or {}).get('ov') or ''
    es=isES(ov)
    for s in re.split(r'(?<=[.!?])\s+',ov):
        w=s.split()
        if len(w)<4: continue
        sents.append((es,' '.join(w[:28])))
        if len(w)>9:
            a=random.randrange(0,len(w)-6); sents.append((es,' '.join(w[a:a+random.randint(4,9)])))
random.shuffle(sents); es=[s for e,s in sents if e]; en=[s for e,s in sents if not e]
print('frases es',len(es),'en',len(en))
T+=es[:26000]+en[:9000]
gen=['accion','comedia','terror','suspenso','drama','romance','ciencia ficcion','fantasia','animacion','crimen','misterio','aventura','documental','guerra','western','musical','familiar','anime']
G=['pelicula de {}','peliculas de {}','la de {}','la del {}','serie de {}','una sobre {}','esa donde {}','trata de {}','la que sale {}','algo con {}','una historia de {}']
tags=collections.Counter(t for d in D for t in d['tags'].split(' | ') if t); tl=[t for t,n in tags.most_common(2500)]
for t in tl: T.append(random.choice(G).format(t)); T.append(t)
for _ in range(6000): T.append(random.choice(G).format(random.choice(es)[:70].lower()))
for _ in range(3000): T.append(f"{random.choice(G).format(random.choice(gen))} {random.choice(tl)}")
names=[d['dt'] or d['n'] for d in D[:]]; random.shuffle(names); T+=[n for n in names if n][:7000]
ppl=collections.Counter(p for d in D for p in d['people'].split(' | ') if p); T+=[p for p,n in ppl.most_common(4000)]
T=[t for t in dict.fromkeys(t.strip() for t in T) if t]
# vocabulario: palabras frecuentes en español + las del catálogo que salen 2+ veces
voc=collections.Counter()
for l in open('es50k.txt'):
    w=norm(l.split(' ')[0]); 
    if w and ' ' not in w: voc[w]+=3
for d in D:
    c=C.get(d['t']+':'+d['id']) or {}
    for w in set(norm(' '.join([d['names'],d['people'],d['tags'],d['ov'] or c.get('ov') or '',' '.join(d['g']+c.get('g',[]))])).split()): voc[w]+=1
for t in T:
    for w in set(norm(t).split()): voc[w]+=.5
V=[w for w,n in voc.items() if n>=2 and len(w)<=24]
print('textos',len(T),'palabras',len(V)); json.dump({'T':T,'V':V},open('textos.json','w'))
