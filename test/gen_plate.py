# Licence-plate-like burst at extreme zoom: realistic phone frames (noise, denoise, sharpening), several hand-shake regimes.
import numpy as np, cv2, os, shutil, sys
S=8; LW,LH=320,240
def scene():
    im=np.full((LH*S,LW*S,3),70,np.uint8)
    cv2.rectangle(im,(120*S,95*S),(215*S,135*S),(235,235,232),-1); cv2.rectangle(im,(120*S,95*S),(133*S,135*S),(200,120,20),-1)
    cv2.putText(im,"EB 4R7",(137*S,125*S),cv2.FONT_HERSHEY_SIMPLEX,0.72*S,(40,40,40),int(2.2*S),cv2.LINE_AA)
    cv2.putText(im,"zoom SR 0123456789 resolution",(100*S,150*S),cv2.FONT_HERSHEY_SIMPLEX,0.16*S,(230,230,230),int(0.5*S),cv2.LINE_AA)
    for k in range(9): cv2.line(im,(140*S+k*int(1.5*S),70*S),(175*S+k*int(1.5*S),90*S),(220,220,220),int(0.6*S),cv2.LINE_AA)
    return im.astype(np.float32)
def write(name,frames,crop,up=1):
    d='/tmp/uzt/'+name; shutil.rmtree(d,ignore_errors=True); os.makedirs(d)
    for i,f in enumerate(frames):
        f=np.clip(f,0,255).astype(np.uint8); yuv=cv2.cvtColor(f,cv2.COLOR_BGR2YUV_I420); open('%s/f%05d.raw'%(d,i),'wb').write(yuv.tobytes())
    h,w=frames[0].shape[:2]
    open(d+'/meta.properties','w').write("type=0\nw=%d\nh=%d\nn=%d\ncrop=%d,%d,%d,%d\nup=%g\n"%(w,h,len(frames),crop[0],crop[1],crop[2],crop[3],up))
def burst(name,n,amp,seed,crop,up=1,rot=0.0):
    hr=scene(); rng=np.random.default_rng(seed); fr=[]
    for k in range(n):
        dx,dy=(0,0) if k==0 else rng.uniform(-amp,amp,2)*S
        M=cv2.getRotationMatrix2D((LW*S/2,LH*S/2),0 if k==0 else rng.uniform(-rot,rot),1); M[0,2]+=dx; M[1,2]+=dy
        w=cv2.warpAffine(hr,M,(LW*S,LH*S),flags=cv2.INTER_LINEAR,borderMode=cv2.BORDER_REFLECT)
        w=cv2.GaussianBlur(w,(0,0),0.55*S); f=cv2.resize(w,(LW,LH),interpolation=cv2.INTER_AREA)
        f+=rng.normal(0,2.5,f.shape).astype(np.float32)
        f=cv2.bilateralFilter(f,5,10,1.5); f=f+1.0*(f-cv2.GaussianBlur(f,(0,0),0.9))        # phone ISP: denoise + sharpen
        if up>1:
            x,y,cw,ch=crop; m=24; c=f[y-m:y+ch+m,x-m:x+cw+m]; f=cv2.resize(c,None,fx=up,fy=up,interpolation=cv2.INTER_CUBIC); f=f+0.5*(f-cv2.GaussianBlur(f,(0,0),up*0.45))
        fr.append(f)
    write(name,fr,crop if up==1 else (24*up,24*up,crop[2]*up,crop[3]*up),up)
if __name__=='__main__':
    C=(132,100,40,30)
    burst('p_one',1,0,3,C); burst('p_stat',10,0.01,1,C); burst('p_small',10,0.12,5,C); burst('p_hand',10,1.6,2,C,rot=0.15)
    burst('p_hal',10,1.6,2,C,up=8,rot=0.15); burst('p_hal1',1,0,3,C,up=8)
    hr=scene(); x,y,cw,ch=C; cv2.imwrite('/tmp/uzt/p_gt.png',np.clip(cv2.GaussianBlur(hr,(0,0),1.5)[y*S:(y+ch)*S,x*S:(x+cw)*S],0,255).astype(np.uint8))
