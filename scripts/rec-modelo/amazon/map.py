import pickle,re,json,unicodedata,gzip,collections
def norm(s):
    s=unicodedata.normalize('NFD',s.lower()); s=''.join(ch for ch in s if not('\u0300'<=ch<='\u036f') and ch not in "'’`´"); return re.sub(r'[^a-z0-9]+',' ',s).strip()
V={}
for l in gzip.open('../title.ratings.tsv.gz','rt'):
    a=l.split('\t')
    if a[0]!='tconst': V[a[0]]=int(a[2])
D=json.load(open('../dump.json')); N={'movie':collections.defaultdict(list),'series':collections.defaultdict(list)}
for r in D:
    if not r['id'].startswith('tt'): continue
    for n in {norm(r['n'] or ''),norm(r['dt'] or ''),*str(r['names'] or '').split(' | ')}:
        if n: N[r['t']][n].append((V.get(r['id'],0),r['y'] or 0,r['id']))
for t in N.values():
    for l in t.values(): l.sort(reverse=True)
SER=re.compile(r'\b(seasons?|series|episodes?|complete collection|miniseries|mini series|temporadas?|staffel|saison|volume \d+ episodes)\b',re.I)
CUT=re.compile(r'\b(the )?(complete )?(the )?(\w+ )?(seasons?|series|episodes?|mini ?series|staffel|saison|temporadas?)\b.*$',re.I)
JUNK=re.compile(r'\b(dvd|blu ?ray|bluray|4k|uhd|ultra hd|vhs|3d|hd|digital|region free|region \d|import|widescreen|full ?screen|(special|collectors?|extended|limited|anniversary|deluxe|unrated|steelbook|ultimate|theatrical|happy|\w+ disc) (edition|cut|version)|edition|unrated|directors cut|steelbook|boxset|box set|set|new|exclusive|amazon|disney|ntsc|pal|copy|combo|pack|by|starring).*$',re.I)
def pick(t,n,y):
    l=N[t].get(n)
    if not l: return None
    if y:
        for v,yy,i in l:
            if abs(yy-y)<=1: return i
        if t=='movie': return None
    return l[0][2]
out={}; R=pickle.load(open('meta.pkl','rb')); ex=[]
for asin,title,yr,ep,im,cat,rn in R:
    if not title: continue
    y=yr
    m=re.search(r'[\(\[]((?:19|20)\d\d)[\)\]]',title)
    if m: y=int(m.group(1))
    raw=title; t0=re.sub(r'[\(\[].*?[\)\]]',' ',title); isS=ep or bool(SER.search(title))
    base=norm(t0)
    got=None
    if isS:
        c=norm(CUT.sub('',re.split(r'\s[-–:]\s|:\s',t0)[0] if SER.search(re.split(r'\s[-–:]\s|:\s',t0)[0]) is None else t0)) or base
        for n in (norm(CUT.sub('',t0)),c,norm(JUNK.sub('',CUT.sub('',t0))),norm(re.split(r'[-–:]',t0)[0]),re.sub(r' \d+$','',c)):
            i=n and pick('series',n,0)
            if i: got='series:'+i; break
    else:
        for n in (base,norm(JUNK.sub('',base))):
            i=n and pick('movie',n,y)
            if i: got='movie:'+i; break
        if not got:
            n=norm(JUNK.sub('',base)); i=len(n)>2 and not N['movie'].get(n) and pick('series',n,0)
            if i: got='series:'+i
    if got: out[asin]=got; ex.append((rn,raw,got))
pickle.dump(out,open('map.pkl','wb')); s=set(out.values()); print(len(out),'pelis',sum(x[0]=='m' for x in s),'series',sum(x[0]=='s' for x in s))
import random; random.seed(1); nm={r['t']+':'+r['id']:r['n'] for r in D}; S=[e for e in ex if e[2][0]=='s']; print('\n'.join(f'{e[1][:70]} → {nm[e[2]]}' for e in random.sample(S,28))); print('---'); S=[e for e in ex if e[2][0]=='m' and e[0]>200]; print('\n'.join(f'{e[1][:70]} → {nm[e[2]]}' for e in random.sample(S,14)))
