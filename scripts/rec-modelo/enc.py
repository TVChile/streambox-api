import onnxruntime as ort, numpy as np, time, sys
from tokenizers import Tokenizer
tok=Tokenizer.from_file('bge/tokenizer.json'); 
def mk(th=4):
    o=ort.SessionOptions(); o.intra_op_num_threads=th; return ort.InferenceSession('bge/model.onnx',o,providers=['CPUExecutionProvider'])
def encode(ss,texts,maxlen=256,bs=32,log=None,deadline=None):
    enc=[(lambda i:i if len(i)<=maxlen else i[:maxlen-1]+i[-1:])(tok.encode(t).ids) for t in texts]; o=np.argsort([-len(e) for e in enc]); out=np.zeros((len(texts),1024),'f4'); names=[i.name for i in ss.get_inputs()]; t0=time.time()
    for a in range(0,len(o),bs):
        b=o[a:a+bs]; L=max(len(enc[i]) for i in b); ids=np.ones((len(b),L),'i8'); m=np.zeros((len(b),L),'i8')
        for k,i in enumerate(b): ids[k,:len(enc[i])]=enc[i]; m[k,:len(enc[i])]=1
        f={'input_ids':ids,'attention_mask':m}
        r=ss.run(None,{k:v for k,v in f.items() if k in names})
        x=r[0]; x=x[:,0] if x.ndim==3 else x
        out[b]=x/np.linalg.norm(x,axis=1,keepdims=True)
        if log and (a//bs)%log==0: print(a,len(o),round(time.time()-t0),flush=True)
    return out
if __name__=='__main__':
    ss=mk(); print([ (i.name,i.shape) for i in ss.get_inputs()],[(o.name,o.shape) for o in ss.get_outputs()])
    T=['Titanic. Un barco enorme choca con un iceberg y se hunde mientras dos jóvenes se enamoran','la del barco que se hunde','Un robot limpia la Tierra solo','película de un robot solitario']*16
    t=time.time(); v=encode(ss,T); print(len(T)/(time.time()-t),'textos cortos/s'); print(np.round(v[:4]@v[:4].T,2))
    T=[('Película: Titanic / titanic (1997). Drama, Romance. '+'El romance florece entre Jack Dawson y Rose DeWitt Bukater en el esplendoroso transatlántico RMS Titanic. Su amor, como el barco, desafía las olas del destino. '*3)]*64
    t=time.time(); v=encode(ss,T); print(len(T)/(time.time()-t),'fichas/s')
