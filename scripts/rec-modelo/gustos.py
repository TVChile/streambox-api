# Vectores de gusto: parecido entre películas (cuánta gente a la que le gustó una le gustó la otra) + EASE, a 96 números
import numpy as np
G=np.load('ml/G.npy'); N=len(G); d=np.diag(G).copy()
C=np.maximum(G/(np.sqrt(d)[:,None]*np.sqrt(d)[None,:]+20),0); C[np.diag_indices(N)]=0
A=G.copy(); A[np.diag_indices(N)]+=300; P=np.linalg.inv(A.astype('f8')).astype('f4'); B=-P/np.diag(P)[None,:]; B[np.diag_indices(N)]=0
nrm=lambda S:S/(np.sort(S,1)[:,-10:].mean(1,keepdims=True)+1e-6)
S=nrm(C)+.3*nrm(B); k=192
Q=np.random.default_rng(0).standard_normal((N,k+20)).astype('f4'); Y=S@Q
for _ in range(2): Y,_r=np.linalg.qr(Y); Z=S.T@Y; Z,_r=np.linalg.qr(Z); Y=S@Z
Q,_r=np.linalg.qr(Y); u,s,v=np.linalg.svd(Q.T@S,full_matrices=False); np.savez('ml/svd.npz',u=(Q@u)[:,:k],s=s[:k],v=v[:k])
