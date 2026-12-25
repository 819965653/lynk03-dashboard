#!/usr/bin/env python3
"""UI v11 质感升级静态稿：布局不变，光影/材质/字体精修。
- 背景：场景压暗+顶部渐变+暗角，中央光晕聚焦码表
- 刻度弧：凹槽轨道多层（外阴影/rim/槽/内高光），填充渐变+光晕+芯线+端点光点
- 玻璃卡：真模糊背景+透光渐变+斜向高光带+边缘光+内阴影
- 字体：数字加字距、标签弱化、层级拉开；码表加柔和投影
"""
import math
from PIL import Image, ImageDraw, ImageFilter, ImageFont, ImageEnhance

S = 2
W, H = 1920 * S, 720 * S
BASE = "/home/hatch/workspace/projects/lynk03-dashboard"

def font(size, bold=False, medium=False):
    if bold: p = "/usr/share/fonts/truetype/noto/NotoSans-ExtraBold.ttf"
    elif medium: p = "/usr/share/fonts/truetype/noto/NotoSans-SemiBold.ttf"
    else: p = "/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf"
    return ImageFont.truetype(p, int(size * S))

def cjk(size, bold=False):
    p = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc" if bold else \
        "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
    return ImageFont.truetype(p, int(size * S), index=2)

# ---- 背景 ----
bg = Image.open(f"{BASE}/assets/scene-sunset-sport.webp").convert("RGB").resize((W, H), Image.LANCZOS)
bg = ImageEnhance.Brightness(bg).enhance(0.82)
bg = ImageEnhance.Color(bg).enhance(1.05)
img = bg.convert("RGBA")

# 顶部/底部压暗渐变 + 暗角
grad = Image.new("L", (1, H))
for y in range(H):
    t = y / H
    v = int(150 * max(0, (0.32 - t)) / 0.32 + 170 * max(0, (t - 0.68)) / 0.32)
    grad.putpixel((0, y), min(255, v))
grad = grad.resize((W, H))
img.paste(Image.new("RGBA", (W, H), (4, 8, 16, 255)), (0, 0), grad)

vig = Image.new("L", (W, H), 0)
vd = ImageDraw.Draw(vig)
vd.ellipse([-W*0.25, -H*0.55, W*1.25, H*1.55], fill=255)
vig = vig.filter(ImageFilter.GaussianBlur(180*S))
dark = Image.new("RGBA", (W, H), (2, 5, 10, 255))
img = Image.composite(img, dark, vig)

# 中央码表光晕
glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
gd = ImageDraw.Draw(glow)
gd.ellipse([960*S-420*S, 60*S, 960*S+420*S, 420*S], fill=(70, 140, 220, 46))
glow = glow.filter(ImageFilter.GaussianBlur(90*S))
img.alpha_composite(glow)

d = ImageDraw.Draw(img, "RGBA")

def text(x, y, s, f, fill, anchor="la", shadow=0, spacing=0):
    if spacing:
        # 手工字距
        widths = [d.textlength(ch, font=f) for ch in s]
        total = sum(widths) + spacing * S * (len(s) - 1)
        cx = x * S - (total / 2 if anchor[0] == "m" else 0)
        for ch, w in zip(s, widths):
            if shadow: d.text((cx+shadow*S, y*S+shadow*S), ch, font=f, fill=(0,0,0,160), anchor="la")
            d.text((cx, y * S), ch, font=f, fill=fill, anchor="la")
            cx += w + spacing * S
        return
    if shadow:
        d.text(((x+shadow)*S, (y+shadow)*S), s, font=f, fill=(0,0,0,170), anchor=anchor)
    d.text((x*S, y*S), s, font=f, fill=fill, anchor=anchor)

# ---- 刻度弧（左右镜像）----
def gauge(cx, mirror, value_frac, c1, c2, labels, red_from=None):
    cy, a, b = 345, 260, 334
    sweep = 80.0
    def pt(frac, ra=a, rb=b):
        # 0 在底部, 满量程在顶部, 左右镜像
        ang = math.radians(140 + sweep * frac) if not mirror else math.radians(40 - sweep * frac)
        return (cx + ra * math.cos(ang), cy + rb * math.sin(ang))
    # 轨道多层
    for width, col in [(54, (0,0,0,140)), (48, (120,160,200,70)), (44, (14,22,36,235)), (40, (24,36,54,255))]:
        pts = [pt(i/120) for i in range(121)]
        d.line([(x*S, y*S) for x, y in pts], fill=col, width=int(width*S), joint="curve")
    # 红区
    if red_from is not None:
        pts = [pt(red_from + (1-red_from)*i/40) for i in range(41)]
        d.line([(x*S, y*S) for x, y in pts], fill=(120,30,30,200), width=int(40*S), joint="curve")
    # 刻度线
    n_major = len(labels) - 1
    for i in range(n_major * 4 + 1):
        frac = i / (n_major * 4)
        major = i % 4 == 0; mid = i % 2 == 0
        ln = 22 if major else (15 if mid else 9)
        p1 = pt(frac, a-30, b-30); p2 = pt(frac, a-30+ln, b-30+ln)
        col = (220,235,250,235) if major else (150,175,200,170)
        if red_from is not None and frac >= red_from: col = (255,110,110,240)
        d.line([(p1[0]*S, p1[1]*S), (p2[0]*S, p2[1]*S)], fill=col, width=int((3 if major else 2)*S))
    # 填充渐变
    steps = 90
    for layer_w, alpha in [(46, 60), (36, 255)]:
        for i in range(steps):
            f0 = value_frac * i / steps; f1 = value_frac * (i+1) / steps
            t = i / steps
            col = tuple(int(c1[k] + (c2[k]-c1[k]) * t) for k in range(3)) + (alpha,)
            p0, p1 = pt(f0), pt(f1)
            d.line([(p0[0]*S, p0[1]*S), (p1[0]*S, p1[1]*S)], fill=col, width=int(layer_w*S))
    # 芯线
    pts = [pt(value_frac*i/60) for i in range(61)]
    d.line([(x*S, y*S) for x, y in pts], fill=(255,255,255,90), width=int(6*S), joint="curve")
    # 端点光点
    ex, ey = pt(value_frac)
    for r, alpha in [(26, 70), (15, 160), (9, 255)]:
        d.ellipse([(ex-r)*S, (ey-r)*S, (ex+r)*S, (ey+r)*S], fill=c2 + (alpha,))
    d.ellipse([(ex-4)*S, (ey-4)*S, (ex+4)*S, (ey+4)*S], fill=(255,255,255,255))
    # 数字
    for i, lab in enumerate(labels):
        frac = i / n_major
        x, y = pt(frac, a-78, b-78)
        col = (255,120,120,255) if (red_from is not None and frac >= red_from) else (225,238,250,255)
        text(x, y-16, lab, font(30, medium=True), col, anchor="ma", shadow=2)

gauge(410, False, 86/240, (30,110,220), (90,200,255), ["0","60","120","180","240"])
gauge(1510, True, 2.4/8, (230,130,40), (255,190,90), [str(i) for i in range(9)], red_from=6.5/8)
text(1660, 600, "x1000 r/min", font(22), (160,180,200,220), anchor="ma")

# ---- 玻璃卡 ----
def glass(x0, y0, x1, y1, r=22):
    box = (int(x0*S), int(y0*S), int(x1*S), int(y1*S))
    crop = img.crop(box).filter(ImageFilter.GaussianBlur(14*S))
    # 透光渐变
    ov = Image.new("RGBA", crop.size)
    od = ImageDraw.Draw(ov)
    for yy in range(crop.size[1]):
        t = yy / crop.size[1]
        od.line([(0, yy), (crop.size[0], yy)], fill=(30, 52, 80, int(120 + 90*t)))
    crop.alpha_composite(ov)
    # 斜向高光带
    hl = Image.new("RGBA", crop.size, (0,0,0,0))
    hd = ImageDraw.Draw(hl)
    w, h = crop.size
    hd.polygon([(w*0.05,0),(w*0.45,0),(w*0.15,h),(0,h),(0,h*0.3)], fill=(255,255,255,26))
    hl = hl.filter(ImageFilter.GaussianBlur(18*S))
    crop.alpha_composite(hl)
    mask = Image.new("L", crop.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle([0,0,w-1,h-1], radius=int(r*S), fill=255)
    # 外阴影
    sh = Image.new("RGBA", (W, H), (0,0,0,0))
    ImageDraw.Draw(sh).rounded_rectangle([box[0], box[1]+10*S, box[2], box[3]+10*S],
                                         radius=int(r*S), fill=(0,0,0,150))
    img.alpha_composite(sh.filter(ImageFilter.GaussianBlur(16*S)))
    img.paste(crop, box[:2], mask)
    dd = ImageDraw.Draw(img, "RGBA")
    dd.rounded_rectangle(box, radius=int(r*S), outline=(150,195,235,110), width=int(1.5*S))
    # 顶部边缘光
    dd.line([(box[0]+r*S, box[1]+1), (box[2]-r*S, box[1]+1)], fill=(255,255,255,120), width=int(2*S))
    return dd

d = glass(312, 270, 604, 421)
# 导航卡内容
d.polygon([(360*S,300*S),(392*S,332*S),(368*S,332*S),(368*S,372*S),(352*S,372*S),(352*S,332*S),(328*S,332*S)],
          fill=(62,207,142,255))
text(420, 292, "300", font(56, bold=True), (255,255,255,255), shadow=2)
text(512, 322, "m", font(28, medium=True), (185,203,221,255))
text(340, 368, "滨江大道", cjk(30), (225,238,250,255), shadow=1)
d.rounded_rectangle([340*S,404*S,576*S,410*S], radius=3*S, fill=(255,255,255,50))
d.rounded_rectangle([340*S,404*S,470*S,410*S], radius=3*S, fill=(62,207,142,255))

# 限速标志
cx, cy, r = 458, 482, 42
d.ellipse([(cx-r)*S,(cy-r)*S,(cx+r)*S,(cy+r)*S], fill=(245,248,252,255), outline=(220,40,40,255), width=int(11*S))
text(cx, cy-26, "60", font(44, bold=True), (20,24,32,255), anchor="ma")

d = glass(1256, 240, 1652, 450)
# 封面
cov = Image.new("RGBA", (int(120*S), int(120*S)))
cd = ImageDraw.Draw(cov)
for yy in range(cov.size[1]):
    t = yy / cov.size[1]
    cd.line([(0,yy),(cov.size[0],yy)], fill=(int(240-90*t), int(140-40*t), int(70+60*t), 255))
cd.ellipse([30*S,30*S,90*S,90*S], fill=(20,20,26,255))
cd.ellipse([52*S,52*S,68*S,68*S], fill=(240,240,245,255))
img.paste(cov, (int(1284*S), int(268*S)))
d = ImageDraw.Draw(img, "RGBA")
text(1432, 272, "海阔天空", cjk(34, bold=True), (255,255,255,255), shadow=2)
text(1432, 322, "Beyond", font(28, medium=True), (185,203,221,255))
text(1284, 404, "原谅我这一生不羁放纵爱自由", cjk(25), (225,238,250,235), shadow=1)
d.rounded_rectangle([1284*S,438*S,1624*S,444*S], radius=3*S, fill=(255,255,255,50))
d.rounded_rectangle([1284*S,438*S,1430*S,444*S], radius=3*S, fill=(255,180,84,255))

# ---- 中央码表 ----
text(960, 96, "86", font(220, bold=True), (255,255,255,255), anchor="ma", shadow=4, spacing=2)
text(960, 330, "km/h", font(30, medium=True), (170,190,212,255), anchor="ma", spacing=6)
text(790, 210, "舒适", cjk(30), (185,203,221,255), anchor="ma", shadow=2)
# 档位徽章
bx0, by0, bx1, by1 = 1104, 142, 1196, 238
sh = Image.new("RGBA", (W,H), (0,0,0,0))
ImageDraw.Draw(sh).rounded_rectangle([bx0*S,(by0+8)*S,bx1*S,(by1+8)*S], radius=20*S, fill=(0,0,0,160))
img.alpha_composite(sh.filter(ImageFilter.GaussianBlur(12*S)))
d = ImageDraw.Draw(img, "RGBA")
d.rounded_rectangle([bx0*S,by0*S,bx1*S,by1*S], radius=20*S, fill=(16,60,120,215), outline=(90,180,255,230), width=int(2.5*S))
d.line([(bx0+20)*S,(by0+2)*S,(bx1-20)*S,(by0+2)*S], fill=(255,255,255,140), width=int(2*S))
text(1150, 152, "D", font(76, bold=True), (255,255,255,255), anchor="ma", shadow=3)
# 转向箭头
for x0, flip in [(680, False), (1240, True)]:
    pts = [(x0,190),(x0+34,214),(x0,238),(x0+14,214)] if not flip else [(x0,190),(x0-34,214),(x0,238),(x0-14,214)]
    d.polygon([(x*S,y*S) for x,y in pts], fill=(120,230,160,235))

# ---- 油量无边界右上 ----
text(1612, 38, "油量", cjk(26), (185,203,221,255), shadow=2)
text(1676, 22, "68", font(58, bold=True), (255,255,255,255), shadow=3)
text(1764, 48, "%", font(30, medium=True), (185,203,221,255), shadow=2)
text(1796, 34, "续航 412 km", cjk(28), (225,238,250,255), shadow=2)
d.rounded_rectangle([1612*S,96*S,1866*S,104*S], radius=4*S, fill=(255,255,255,45))
for i in range(40):
    t = i/40
    col = (int(255-160*t), int(170+60*t), int(80+60*t), 255)
    d.rectangle([(1612+254*0.68*t)*S, 96*S, (1612+254*0.68*(t+1/40))*S, 104*S], fill=col)
ex = 1612 + 254*0.68
d.ellipse([(ex-8)*S,92*S,(ex+8)*S,108*S], fill=(140,230,170,255))

# ---- 水温左下 ----
text(120, 596, "水温", cjk(26), (185,203,221,255), shadow=2)
d.rounded_rectangle([196*S,606*S,420*S,614*S], radius=4*S, fill=(255,255,255,45))
for i in range(40):
    t = i/40
    col = (int(60+195*t), int(160-90*t), int(255-190*t), 255)
    d.rectangle([(196+224*t)*S, 606*S, (196+224*(t+1/40))*S, 614*S], fill=col)
mx = 196 + 224*0.62
d.polygon([(mx*S,596*S),((mx-8)*S,586*S),((mx+8)*S,586*S)], fill=(255,255,255,255))
text(436, 592, "90°C", font(32, medium=True), (255,255,255,255), shadow=2)

# ---- 顶部时间/温度 ----
text(70, 34, "16:52", font(34, medium=True), (255,255,255,255), shadow=2, spacing=2)
text(70, 78, "车外 24°C", cjk(26), (185,203,221,255), shadow=2)

# ---- 底部指示灯 + 里程 ----
labels = [("安全带", (255,90,90)), ("驻车", (255,90,90)), ("近光", (126,224,195)),
          ("自动驻车", (126,224,195)), ("胎压", (255,194,77))]
x = 960 - (len(labels)-1)*95
for lab, col in labels:
    d.ellipse([(x-7)*S,648*S,(x+7)*S,662*S], fill=col+(255,))
    text(x, 668, lab, cjk(22), (200,216,232,235), anchor="ma", shadow=1)
    x += 190
text(1866, 640, "总里程 12,480 km", cjk(28), (225,238,250,255), anchor="ra", shadow=2)
text(1866, 678, "Trip 326.5 km", font(26, medium=True), (170,190,212,255), anchor="ra", shadow=2)

out = img.convert("RGB").resize((1920, 720), Image.LANCZOS)
out.save(f"{BASE}/docs/ui-static-v11.png")
print("saved")
