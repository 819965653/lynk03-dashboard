"""Ellipse-fit gauge fill: constant stroke width along fitted ellipse (SpeedView-style drawArc).
Borrowed method (not code) from anastr/SpeedView PointerSpeedometer (Apache-2.0):
RectF oval + drawArc + constant strokeWidth + SweepGradient.
Ellipse params fitted by least squares (Sampson distance) to measured track centerlines
of assets/scene-track-empty.webp; mean residual <0.75px both sides.
"""
import numpy as np, math
from PIL import Image, ImageDraw, ImageFilter

base = '/home/hatch/workspace/projects/lynk03-dashboard/'
im = Image.open(base + 'assets/scene-track-empty.webp').convert('RGB')

# fitted ellipse: cx, cy, a (x radius), b (y radius); side -1 left / +1 right
LEFT  = dict(cx=607.3, cy=316.4, a=484.3, b=366.7, side=-1)
RIGHT = dict(cx=391.8, cy=314.8, a=1392.3, b=560.9, side=+1)
# value anchors: value -> y of long tick (baked scale is nonlinear)
LA = [(0,518),(60,432),(120,322),(180,230),(240,145)]
RA = [(0,478),(1,438),(2,386),(3,330),(4,275),(5,228),(6,188),(7,155),(8,132)]

def theta_of_y(g, y):
    s = max(-1.0, min(1.0, (y - g['cy']) / g['b']))
    c = g['side'] * math.sqrt(max(0.0, 1 - s * s))
    return math.degrees(math.atan2(s, c))  # parametric angle, deg, y down

def value_theta(g, anchors, v):
    vs = [a[0] for a in anchors]
    ts = [theta_of_y(g, a[1]) for a in anchors]
    # unwrap left side crossing +-180
    ts = list(np.unwrap(np.radians(ts)))
    ts = [math.degrees(t) for t in ts]
    return float(np.interp(v, vs, ts)), ts

def point(g, theta_deg):
    t = math.radians(theta_deg)
    return (g['cx'] + g['a'] * math.cos(t), g['cy'] + g['b'] * math.sin(t))

def mix(c0, c1, t): return tuple(int(c0[i] + (c1[i]-c0[i])*t) for i in range(3))
def grad(stops, t):
    for (p0,c0),(p1,c1) in zip(stops, stops[1:]):
        if t <= p1: return mix(c0, c1, (t-p0)/(p1-p0))
    return stops[-1][1]

WIDTH = 36  # constant stroke width everywhere (slot perp width ~52 mid / ~40 ends)

def draw_fill(img, g, anchors, value, stops, core, red_from=None):
    t0, anchor_thetas = value_theta(g, anchors, anchors[0][0])
    t1, _ = value_theta(g, anchors, value)
    overlay = Image.new('RGBA', img.size, (0,0,0,0))
    d = ImageDraw.Draw(overlay)
    n = 240
    pts = [point(g, t0 + (t1-t0)*i/n) for i in range(n+1)]
    # layers: (width, alpha, use_core) -- all constant width along whole arc
    for w, alpha, use_core in [(WIDTH+14, 50, False), (WIDTH, 255, False), (7, 150, True)]:
        for i in range(n):
            t = i / n
            col = grad(core if use_core else stops, t)
            if red_from is not None:
                v = anchors[0][0] + (value - anchors[0][0]) * t
                if v > red_from:
                    col = mix(col, (255,45,45), min(1.0, (v-red_from)/1.5))
            d.line([pts[i], pts[i+1]], fill=col+(alpha,), width=w)
        # round cap at END only; start is BUTT at exactly the 0 anchor (no cap circle),
        # so fill never extends below the 0 tick toward the track tip.
        p, t = pts[-1], 1.0
        col = grad(core if use_core else stops, t)
        r = w/2
        d.ellipse([p[0]-r, p[1]-r, p[0]+r, p[1]+r], fill=col+(alpha,))
    ex, ey = pts[-1]
    d.ellipse([ex-17,ey-17,ex+17,ey+17], fill=grad(stops,1)+(110,))
    d.ellipse([ex-9,ey-9,ex+9,ey+9], fill=grad(core,1)+(255,))
    d.ellipse([ex-4,ey-4,ex+4,ey+4], fill=(255,255,255,255))
    glow = overlay.filter(ImageFilter.GaussianBlur(3))
    comp = Image.alpha_composite(glow, overlay)
    # Precise butt clip: erase everything behind the plane through the 0-anchor point
    # perpendicular to the arc tangent there (kills glow blur bleed below 0 as well).
    sx, sy = pts[0]
    tx, ty = pts[4][0]-sx, pts[4][1]-sy
    tl = math.hypot(tx, ty); tx, ty = tx/tl, ty/tl
    arr = np.array(comp)
    yy, xx = np.mgrid[0:comp.height, 0:comp.width]
    behind = (xx-sx)*tx + (yy-sy)*ty < 0
    arr[behind] = 0
    comp = Image.fromarray(arr)
    img.paste(comp, (0,0), comp)
    print(f"value={value} theta {t0:.2f} -> {t1:.2f}  anchor thetas={[round(x,2) for x in anchor_thetas]} end=({ex:.0f},{ey:.0f})")
    return t0, t1, anchor_thetas

out = im.copy()
print('LEFT ', LEFT)
draw_fill(out, LEFT, LA, 86, [(0,(10,90,255)),(.55,(30,170,255)),(1,(90,235,255))],
          [(0,(120,210,255)),(1,(225,252,255))])
print('RIGHT', RIGHT)
draw_fill(out, RIGHT, RA, 2.4, [(0,(255,110,0)),(.55,(255,165,10)),(1,(255,215,60))],
          [(0,(255,190,90)),(1,(255,246,205))], red_from=6.5)
# low-value inset: right arc at 0.8, crop around 0 tick, 3x zoom
low = im.copy()
draw_fill(low, RIGHT, RA, 0.8, [(0,(255,110,0)),(.55,(255,165,10)),(1,(255,215,60))],
          [(0,(255,190,90)),(1,(255,246,205))], red_from=6.5)
inset = low.crop((1630,360,1880,560)).resize((500,400), Image.LANCZOS)
d = ImageDraw.Draw(out)
out.paste(inset, (700,300))
d.rectangle([700,300,1200,700], outline=(255,255,255), width=3)
d.rectangle([700,300,1010,336], fill=(0,0,0))
d.text((712,308), 'RIGHT 0.8 x2 zoom: start = 0 tick', fill=(255,255,255))
out.save(base + 'docs/gauge-calibration-test3.png')
for name, box in [('left',(40,100,320,600)), ('right',(1620,100,1880,580))]:
    c = out.crop(box); c = c.resize((c.width*3, c.height*3), Image.NEAREST)
    c.save(f'/tmp/gauge3-{name}.png')
print('saved docs/gauge-calibration-test3.png')
