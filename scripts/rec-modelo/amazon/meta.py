import json,re,os,sys,multiprocessing as mp
F='meta.jsonl'; N=os.path.getsize(F)
def part(k):
    a,b=N*k//4,N*(k+1)//4; o=[]
    with open(F,'rb') as f:
        if a: f.seek(a-1); f.readline()
        while f.tell()<b:
            l=f.readline()
            if not l: break
            try: x=json.loads(l)
            except Exception: continue
            fe=[str(y) for y in x.get('features') or []]; yr=next((int(y) for y in fe if re.fullmatch(r'(19|20)\d\d',y)),0); ep=any('episode' in y for y in fe); im=next((y[5:] for y in fe if y.startswith('IMDb ')),'')
            o.append((x['parent_asin'],x.get('title') or '',yr,ep,im,x.get('main_category') or '',x.get('rating_number') or 0))
    return o
if __name__=='__main__':
    with mp.Pool(4) as p: R=sum(p.map(part,range(4)),[])
    import pickle; pickle.dump(R,open('meta.pkl','wb')); print(len(R),sum(r[3] for r in R)); 
    import random; random.seed(2); S=sorted(R,key=lambda r:-r[6])[:4000]; print('\n'.join(str(x) for x in random.sample(S,45)))
