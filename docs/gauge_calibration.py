import numpy as np, math
from PIL import Image, ImageDraw, ImageFilter
base='/home/hatch/workspace/projects/lynk03-dashboard/'
im=Image.open(base+'assets/scene-track-empty.webp').convert('RGB')
# measured centerline bottom->top (x,y), horizontal band width
L=[(210,528,60),(198,510,58),(182,490,57),(168,470,56),(156,450,55),(146,430,54),(138,410,53),(132,390,52),(128,370,52),(125,350,52),(124,330,52),(124,310,52),(125,290,52),(127,270,52),(131,250,52),(136,230,52),(143,210,52),(153,190,51),(165,170,50),(175,150,48),(182,140,46)]
R=[(1682,528,60),(1696,510,58),(1714,490,57),(1730,470,56),(1743,450,55),(1754,430,54),(1764,410,53),(1771,390,52),(1777,370,52),(1781,350,52),(1783,330,52),(1783,310,52),(1782,290,52),(1780,270,52),(1776,250,52),(1770,230,52),(1761,210,52),(1750,190,51),(1737,170,50),(1722,150,48),(1712,140,46)]
# value anchors: value -> y of long tick
LA=[(0,518),(60,432),(120,322),(180,230),(240,145)]
RA=[(0,478),(1,438),(2,386),(3,330),(4,275),(5,228),(6,188),(7,155),(8,132)]
def densify(pts,n=400):
    # Catmull-Rom through pts, return arrays x,y,hwidth, arclen
    p=np.array(pts,float); ext=np.vstack([p[0],p,p[-1]])
    out=[]
    segs=len(p)-1
    for i in range(n):
        t=i/(n-1)*segs; k=min(int(t),segs-1); u=t-k
        p0,p1,p2,p3=ext[k],ext[k+1],ext[k+2],ext[k+3]
        out.append(0.5*((2*p1)+(-p0+p2)*u+(2*p0-5*p1+4*p2-p3)*u*u+(-p0+3*p1-3*p2+p3)*u**3))
    a=np.array(out); d=np.hypot(*np.diff(a[:,:2],axis=0).T); cum=np.r_[0,np.cumsum(d)]
    return a,cum
def y_to_s(a,cum,y): return float(np.interp(-y,-a[:,1],cum))
def value_s(anchors,a,cum,v):
    vs=[x[0] for x in anchors]; ss=[y_to_s(a,cum,x[1]) for x in anchors]
    return float(np.interp(v,vs,ss))
def mix(c0,c1,t): return tuple(int(c0[i]+(c1[i]-c0[i])*t) for i in range(3))
def grad(stops,t):
    for (p0,c0),(p1,c1) in zip(stops,stops[1:]):
        if t<=p1: return mix(c0,c1,(t-p0)/(p1-p0))
    return stops[-1][1]
def draw_fill(img,pts,anchors,value,stops,core,red_from=None):
    a,cum=densify(pts); s_end=value_s(anchors,a,cum,value); s0=0.0
    # perpendicular width: horiz width * dy/ds (cos of tilt from vertical)
    overlay=Image.new('RGBA',img.size,(0,0,0,0)); d=ImageDraw.Draw(overlay)
    idx=[i for i in range(len(a)) if s0<=cum[i]<=s_end]
    for layer,wscale,alpha in [('glow',1.22,55),('main',1.0,255),('core',0.18,150)]:
        for j in idx[:-1]:
            dx,dy=a[j+1,0]-a[j,0],a[j+1,1]-a[j,1]; ds=math.hypot(dx,dy) or 1
            perp=a[j,2]*abs(dy)/ds
            w=max(3,int((perp-12)*wscale))
            t=(cum[j]-s0)/max(s_end-s0,1)
            col=grad(core if layer=='core' else stops,t)
            if red_from is not None:
                # value at this s
                vs=[x[0] for x in anchors]; ss=[y_to_s(a,cum,x[1]) for x in anchors]
                v=float(np.interp(cum[j],ss,vs))
                if v>red_from: col=mix(col,(255,45,45),min(1,(v-red_from)/1.5))
            d.line([tuple(a[j,:2]),tuple(a[j+1,:2])],fill=col+(alpha,),width=w)
    if idx:
        ex,ey=a[idx[-1],:2]
        d.ellipse([ex-17,ey-17,ex+17,ey+17],fill=grad(stops,1)+(110,))
        d.ellipse([ex-9,ey-9,ex+9,ey+9],fill=grad(core,1)+(255,))
        d.ellipse([ex-4,ey-4,ex+4,ey+4],fill=(255,255,255,255))
    glow=overlay.filter(ImageFilter.GaussianBlur(4))
    img.paste(Image.alpha_composite(glow,overlay),(0,0),Image.alpha_composite(glow,overlay))
    return s0,s_end,cum[-1]
out=im.copy()
print('L',draw_fill(out,L,LA,86,[(0,(10,90,255)),(.55,(30,170,255)),(1,(90,235,255))],[(0,(120,210,255)),(1,(225,252,255))]))
print('R',draw_fill(out,R,RA,2.4,[(0,(255,110,0)),(.55,(255,165,10)),(1,(255,215,60))],[(0,(255,190,90)),(1,(255,246,205))],red_from=6.5))
out.save(base+'docs/gauge-calibration-test.png')
for name,box in [('left',(40,100,300,560)),('right',(1620,100,1880,560))]:
    c=out.crop(box); c=c.resize((c.width*3,c.height*3),Image.NEAREST); c.save(f'/tmp/gauge-{name}.png')
