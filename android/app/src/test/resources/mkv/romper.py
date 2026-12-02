import sys
b=bytearray(open(sys.argv[1],'rb').read())
def vint(b,p,keep=False):
    f=b[p]; l=1; m=0x80
    while not f&m: m>>=1; l+=1
    v=f if keep else f&(m-1)
    for i in range(1,l): v=(v<<8)|b[p+i]
    return v,l
def enc8(v): return bytes([1])+v.to_bytes(7,'big')
def void(n):
    if n-2<=126: return bytes([0xEC,0x80|(n-2)])+bytes(n-2)
    return bytes([0xEC])+enc8(n-9)+bytes(n-9)
p=0
i,l=vint(b,p,True);p+=l;s,l=vint(b,p);p+=l+s
segIdPos=p; i,l=vint(b,p,True);p+=l;segSizePos=p;s,sl=vint(b,p);p+=sl;seg=p
els=[]
while p<len(b):
    st=p;i,l=vint(b,p,True);p+=l;s,l=vint(b,p);p+=l;els.append((i,st,p+s));p+=s
E={i:(st,en) for i,st,en in els if i!=0xec and i!=0x1f43b675}
tr=E[0x1654ae6b]; tracks=bytes(b[tr[0]:tr[1]])
b[tr[0]:tr[1]]=void(tr[1]-tr[0])
newTracksRel=len(b)-seg
b+=tracks
# nuevo SeekHead con posiciones de 8 bytes, en el lugar de SeekHead+Void que lo sigue
sh=E[0x114d9b74]; nxt=[e for e in els if e[1]==sh[1]][0]
space_end=nxt[2] if nxt[0]==0xec else sh[1]
def seek(id_,pos):
    idb=id_.to_bytes(4,'big'); body=bytes([0x53,0xAB,0x84])+idb+bytes([0x53,0xAC,0x88])+pos.to_bytes(8,'big')
    return bytes([0x4D,0xBB,0x80|len(body)])+body
ents=b''.join(seek(i, (newTracksRel if i==0x1654ae6b else E[i][0]-seg)) for i in (0x1549a966,0x1654ae6b,0x1254c367,0x1c53bb6b) if i in E)
newsh=bytes([0x11,0x4D,0x9B,0x74])+enc8(len(ents))+ents
room=space_end-sh[0]
assert len(newsh)+2<=room, (len(newsh),room)
b[sh[0]:space_end]=newsh+void(room-len(newsh))
# tamaño del Segment
v,sl=vint(b,segSizePos)
assert sl==8
b[segSizePos:segSizePos+8]=enc8(len(b)-seg)
open(sys.argv[2],'wb').write(b)
print('ok', len(b), 'tracks en', seg+newTracksRel)
