#!/usr/bin/env python3
"""Render Lynk & Co 03 cluster static UI v10 at 1920x720 (2x supersampled).

v10 changes vs v9 (per user clarification):
- Gauges DO need real-time rendering; the baked pattern is only the
  background track/decoration. Base scene stays
  assets/scene-sport-gauges.webp (baked arc tracks, ticks, labels).
- NEW dynamic fill layer rendered procedurally on top of the baked
  arcs: left blue gradient fill to 86/240 (~36%), right orange
  gradient fill to 2.4/8 (~30%), multi-layer glow + bright core +
  glowing endpoint dot. Arc paths are polylines calibrated to the
  baked arc centrelines (measured from the background image), so the
  live fill hugs the baked track. Fill is markedly brighter than the
  baked fill to read as the real-time layer.
- APK architecture: background image carries the gauge track pattern;
  Canvas each frame draws only the dynamic fill segment + endpoint dot
  (+ big speedo and other live elements), parameterised by value.
- Vignette/top/bottom darkening is masked away from the baked gauge
  columns (x<~330 and x>~1590, y<~590) so the baked arc glow is not
  dimmed; darkening still applies to centre/top/bottom UI areas.
- All other UI identical to v8 (glass nav/lyrics cards, big speedo,
  gear badge, speed-limit sign below nav card, borderless fuel
  top-right, coolant lower-left, telltales, odometer, time/temp).
  Component positions checked against the baked arcs: nav card, fuel,
  coolant and odometer clear the arc tracks and labels.

v8 changes vs v7 (per user feedback):
- Navigation + music/lyrics cards use a real glass material: stronger
  backdrop blur, vertical light-transmission gradient (bright top, deep
  bottom), diagonal specular reflection band, bright top/left and dark
  bottom/right edge lighting for thickness, inner shadow, corner
  highlights and a deeper outer shadow. Identical glass parameters on
  both cards; album cover gets a glass gloss overlay.

v7 changes vs v6 (per user feedback):
- Coolant bar back to lower-left (thermometer icon + gradient bar + marker
  + label), below/inside the speed arc, clear of its labels.
- Top-right fuel component is now borderless: no frosted capsule border or
  background, contents float directly on the scene with soft text shadow;
  coolant mini-bar removed from it, fuel bar widened to fill the row.

v6 changes vs v5 (per user feedback):
- Fuel block removed from lower-left (left side now only the speed arc);
  redesigned as a compact frosted capsule in the top-right corner: pump
  icon + 68% + range on row 1, horizontal gradient fuel bar + slim coolant
  bar on row 2, sized to clear the tachometer 8/7 labels.

v5 changes vs v4 (per user feedback):
- Speed-limit sign moved from the bottom row to left of the car, directly
  below the shrunk navigation card (centred under it, label to its right);
  bottom telltale row stays centred.

v4 changes vs v3 (per user feedback):
- Navigation card shrunk ~28% (404x210 -> 292x151), contents scaled to match,
  still left of the car; lyrics card unchanged.
- Speed-limit sign moved from below the fuel block to the bottom row, left of
  the telltales; coolant mini-bar shifted down into the vacated space.

v2 changes vs v1 (per user feedback):
- Photorealistic sunset scene base (assets/scene-sunset.webp): car/road ~30 deg
  perspective, wet-road reflections, plate visible. No procedural background,
  no pasted car cutout.
- Gauge arcs: multi-stop gradient fill, layered glow + bright core, grooved
  track with inner shadow/highlight, graded ticks, glowing labels, lit tip.
- Frosted cards: real backdrop blur + vertical tint gradient + gradient border
  + top highlight + drop shadow.
- Speed digits with soft glow; gear badge gradient fill + glowing border.
- Fuel segments gradient + highlight; speed-limit sign shadow/highlight;
  telltales redrawn with rounded strokes + glow.
- Vignette + top/bottom darkening for text contrast.
"""
import math
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path.home() / "workspace/projects/lynk03-dashboard"
OUT = ROOT / "docs/gauge-symmetric-test.png"
SCENE = ROOT / "assets/scene-sunset-sport.webp"
SS = 2
W, H = 1920, 720

REG = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
BOLD = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"
SC_INDEX = 2


def font(size, bold=False):
    return ImageFont.truetype(BOLD if bold else REG, int(size * SS), index=SC_INDEX)


def S(v):
    return v * SS


def box(x0, y0, x1, y1):
    return [S(x0), S(y0), S(x1), S(y1)]


def lerp(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))


def gradient(stops, t):
    """stops: list of (pos, rgb)."""
    if t <= stops[0][0]:
        return stops[0][1]
    for (p0, c0), (p1, c1) in zip(stops, stops[1:]):
        if t <= p1:
            return lerp(c0, c1, (t - p0) / max(p1 - p0, 1e-6))
    return stops[-1][1]


def make_base():
    img = Image.open(SCENE).convert("RGB").resize((W * SS, H * SS), Image.LANCZOS)
    arr = np.asarray(img).astype(np.float32)
    yy, xx = np.mgrid[0:H * SS, 0:W * SS].astype(np.float32)
    yy /= SS
    xx /= SS
    # v9: protect the baked-in gauge arcs from darkening. Gauge columns
    # sit at x<~330 (left, blue) and x>~1590 (right, orange), y<~590;
    # feather the protection so there is no visible seam. Darkening
    # strength is scaled down to 12% inside the protected zones.
    def smoothstep(a, b, v):
        t = np.clip((v - a) / (b - a), 0, 1)
        return t * t * (3 - 2 * t)

    protect_x = np.maximum(1 - smoothstep(300, 430, xx),
                           smoothstep(1490, 1620, xx))
    protect_y = 1 - smoothstep(545, 625, yy)
    keep = 1 - 0.88 * protect_x * protect_y  # darkening scale factor

    # Top darkening (behind speedo) and bottom darkening (telltales/odometer).
    top = np.clip(1 - yy / 330, 0, 1) ** 1.35
    arr *= (1 - 0.58 * top * keep)[..., None]
    bot = np.clip((yy - 545) / 175, 0, 1) ** 1.2
    arr *= (1 - 0.62 * bot * keep)[..., None]
    # Side vignette (also masked off the baked gauge glow).
    dv = np.sqrt(((xx - 960) / 1150) ** 2 + ((yy - 350) / 560) ** 2)
    arr *= (1 - 0.52 * np.clip(dv - 0.42, 0, 1) ** 1.3 * keep)[..., None]
    # Slight cool grade in shadows for UI cohesion.
    arr[..., 2] *= 1.04
    return Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8)).convert("RGBA")


def rounded_mask(w, h, r):
    m = Image.new("L", (w, h), 0)
    ImageDraw.Draw(m).rounded_rectangle([0, 0, w - 1, h - 1], radius=r, fill=255)
    return m



def frosted_card(img, x0, y0, x1, y1, radius=20):
    """Real glass material (v8), identical parameters for both cards.

    Strong backdrop blur + saturation lift, vertical light-transmission
    gradient (bright translucent top -> deep bottom), diagonal specular
    reflection band, bright top/left + dark bottom/right edge lighting
    (glass thickness), inner shadow, corner highlights, outer shadow.
    """
    w, h = int(S(x1 - x0)), int(S(y1 - y0))
    mask = rounded_mask(w, h, int(S(radius)))
    mask_arr = np.asarray(mask).astype(np.float32) / 255.0

    # --- Outer shadow: deep, soft, slightly warm-dark. ---
    shadow = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle(box(x0, y0 + 14, x1, y1 + 14),
                                             radius=S(radius), fill=(0, 0, 0, 190))
    img.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(S(16))))
    contact = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(contact).rounded_rectangle(box(x0 + 4, y0 + 5, x1 - 4, y1 + 5),
                                              radius=S(radius), fill=(0, 0, 0, 120))
    img.alpha_composite(contact.filter(ImageFilter.GaussianBlur(S(6))))

    # --- Backdrop: strong blur, saturation + slight brightness lift. ---
    patch = img.crop((int(S(x0)), int(S(y0)), int(S(x1)), int(S(y1))))
    patch = patch.filter(ImageFilter.GaussianBlur(S(30)))
    arr = np.asarray(patch.convert("RGB")).astype(np.float32)
    grey = arr.mean(axis=2, keepdims=True)
    arr = np.clip((grey + (arr - grey) * 1.28) * 1.06 + 4, 0, 255)

    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    ty = yy / max(h - 1, 1)          # 0 top -> 1 bottom
    tx = xx / max(w - 1, 1)

    # Vertical tint: cool bright glass at top, deep navy at bottom.
    tint_top = np.array([52, 78, 108], np.float32)
    tint_mid = np.array([22, 38, 60], np.float32)
    tint_bot = np.array([6, 12, 24], np.float32)
    tint = np.where((ty < 0.45)[..., None],
                    tint_top * (1 - ty[..., None] / 0.45) + tint_mid * (ty[..., None] / 0.45),
                    tint_mid * (1 - (ty[..., None] - 0.45) / 0.55)
                    + tint_bot * ((ty[..., None] - 0.45) / 0.55))
    alpha = 0.20 + 0.30 * ty ** 1.25   # more transparent at top (light through)
    arr = arr * (1 - alpha[..., None]) + tint * alpha[..., None]

    # Top light wash: white glow falling off from the top edge.
    wash = np.clip(1 - ty / 0.42, 0, 1) ** 1.7 * 58
    arr += wash[..., None] * np.array([0.92, 0.97, 1.0], np.float32)
    # Bottom depth: darken lower third.
    arr *= (1 - 0.20 * np.clip((ty - 0.62) / 0.38, 0, 1) ** 1.4)[..., None]

    # Diagonal specular reflection band (glass sheen), soft-edged,
    # plus a fainter parallel band.
    diag = tx * 0.72 + (1 - ty) * 0.55
    band = np.exp(-((diag - 0.62) ** 2) / (2 * 0.085 ** 2)) * 66
    band += np.exp(-((diag - 0.94) ** 2) / (2 * 0.05 ** 2)) * 26
    band *= (1 - 0.45 * ty)
    arr += band[..., None] * np.array([0.90, 0.96, 1.0], np.float32)

    # Inner shadow: darkened rim just inside the border (glass depth),
    # stronger at bottom/right, with a lit inner lip at top/left.
    edge_dist = np.minimum(np.minimum(xx, w - 1 - xx), np.minimum(yy, h - 1 - yy)) / SS
    inner = np.clip(1 - edge_dist / 13.0, 0, 1) ** 1.6
    shade_dir = 0.35 + 0.65 * (0.55 * ty + 0.45 * tx)   # bottom/right darker
    arr *= (1 - 0.34 * inner * shade_dir)[..., None]
    lip = np.clip(1 - edge_dist / 4.5, 0, 1) ** 1.3
    lip_dir = np.clip(1.15 - (0.65 * ty + 0.55 * tx), 0, 1)  # top/left lit
    arr += (lip * lip_dir * 58)[..., None] * np.array([0.88, 0.95, 1.0], np.float32)

    patch = Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8)).convert("RGBA")
    img.paste(patch, (int(S(x0)), int(S(y0))), mask)

    # --- Edge lighting: bright top/left, dark bottom/right (thickness). ---
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    # Base hairline all around.
    d.rounded_rectangle(box(x0, y0, x1, y1), radius=S(radius),
                        outline=(190, 224, 252, 120), width=max(1, int(S(1.2))))
    # Bright top edge (specular rim), fading look via two passes.
    for inset, a, wd in ((0.4, 215, 1.9), (1.8, 90, 1.3)):
        d.line([S(x0 + radius * 0.72), S(y0 + inset), S(x1 - radius * 0.72), S(y0 + inset)],
               fill=(255, 255, 255, a), width=max(1, int(S(wd))))
        d.line([S(x0 + inset), S(y0 + radius * 0.72), S(x0 + inset), S(y1 - radius * 0.9)],
               fill=(225, 244, 255, int(a * 0.72)), width=max(1, int(S(wd))))
    # Dark bottom/right edges.
    d.line([S(x0 + radius * 0.72), S(y1 - 0.5), S(x1 - radius * 0.72), S(y1 - 0.5)],
           fill=(2, 6, 12, 185), width=max(1, int(S(1.9))))
    d.line([S(x1 - 0.5), S(y0 + radius * 0.9), S(x1 - 0.5), S(y1 - radius * 0.72)],
           fill=(4, 10, 18, 150), width=max(1, int(S(1.7))))
    # Corner highlights: bright arcs on top corners, dim on bottom.
    r = radius
    d.arc(box(x0 + 0.6, y0 + 0.6, x0 + 2 * r - 0.6, y0 + 2 * r - 0.6),
          start=180, end=270, fill=(255, 255, 255, 235), width=max(1, int(S(2.1))))
    d.arc(box(x1 - 2 * r + 0.6, y0 + 0.6, x1 - 0.6, y0 + 2 * r - 0.6),
          start=270, end=345, fill=(255, 255, 255, 175), width=max(1, int(S(2.1))))
    d.arc(box(x0 + 0.6, y1 - 2 * r + 0.6, x0 + 2 * r - 0.6, y1 - 0.6),
          start=95, end=180, fill=(200, 228, 252, 80), width=max(1, int(S(1.7))))
    img.alpha_composite(layer.filter(ImageFilter.GaussianBlur(S(0.55))))
    img.alpha_composite(layer)

    # Specular hotspot: soft white bloom near top-left inside the glass.
    hot = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    hd = ImageDraw.Draw(hot)
    hd.ellipse([w * 0.02, -h * 0.30, w * 0.52, h * 0.34], fill=(255, 255, 255, 46))
    hot = hot.filter(ImageFilter.GaussianBlur(S(17)))
    hot_arr = np.asarray(hot).astype(np.float32)
    hot_arr[..., 3] *= mask_arr
    img.alpha_composite(Image.fromarray(hot_arr.astype(np.uint8), "RGBA"),
                        (int(S(x0)), int(S(y0))))

def progress_bar(img, x0, x1, y, frac, stops):
    # Soft glow under the filled portion (glass-card light bleed).
    glow = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(glow).rounded_rectangle(
        box(x0, y - 2, x0 + (x1 - x0) * frac, y + 7), radius=S(4.5),
        fill=gradient(stops, 0.6) + (120,))
    img.alpha_composite(glow.filter(ImageFilter.GaussianBlur(S(6))))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle(box(x0, y, x1, y + 5), radius=S(2.5), fill=(110, 132, 155, 86))
    segs = 48
    for i in range(segs):
        t0, t1 = i / segs, (i + 1) / segs
        if t0 >= frac:
            break
        t1 = min(t1, frac)
        col = gradient(stops, t0 / max(frac, 1e-6))
        d.rectangle(box(x0 + (x1 - x0) * t0, y, x0 + (x1 - x0) * t1 + 1, y + 5),
                    fill=col + (255,))
    kx = x0 + (x1 - x0) * frac
    glow = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(glow).ellipse(box(kx - 11, y - 8, kx + 11, y + 13),
                                 fill=gradient(stops, 1) + (160,))
    img.alpha_composite(glow.filter(ImageFilter.GaussianBlur(S(5))))
    d = ImageDraw.Draw(img)
    d.ellipse(box(kx - 6, y - 3.5, kx + 6, y + 8.5), fill=(240, 248, 255, 255))


def turn_arrow(d, cx, cy, direction, color):
    pts = [(cx - direction * 26, cy - 13), (cx + direction * 4, cy - 13),
           (cx + direction * 4, cy - 27), (cx + direction * 30, cy),
           (cx + direction * 4, cy + 27), (cx + direction * 4, cy + 13),
           (cx - direction * 26, cy + 13)]
    d.polygon([(S(x), S(y)) for x, y in pts], fill=color)


def glow_text(img, xy, text, fnt, fill, anchor, glow_color, blur=9, glow_alpha=130):
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(layer).text((S(xy[0]), S(xy[1])), text, font=fnt,
                               fill=glow_color + (glow_alpha,), anchor=anchor)
    img.alpha_composite(layer.filter(ImageFilter.GaussianBlur(S(blur))))
    ImageDraw.Draw(img).text((S(xy[0]), S(xy[1])), text, font=fnt, fill=fill, anchor=anchor)


def draw_telltales(img):
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    ty = 686
    RED, GREEN, AMBER = (255, 92, 92, 255), (66, 224, 152, 255), (255, 196, 82, 255)
    # Seatbelt: head, torso, diagonal belt, legs — rounded strokes.
    sx = 786
    d.ellipse(box(sx - 7.5, ty - 25, sx + 7.5, ty - 10), fill=RED)
    d.line([(S(sx - 1), S(ty - 7)), (S(sx - 4), S(ty + 11))], fill=RED, width=int(S(7)))
    d.line([(S(sx - 15), S(ty - 7)), (S(sx + 14), S(ty + 15))], fill=RED, width=int(S(5.5)))
    d.line([(S(sx - 4), S(ty + 11)), (S(sx - 16), S(ty + 24))], fill=RED, width=int(S(6.5)))
    d.line([(S(sx - 4), S(ty + 11)), (S(sx + 12), S(ty + 24))], fill=RED, width=int(S(6.5)))
    d.ellipse(box(sx - 19.5, ty + 20.5, sx - 12.5, ty + 27.5), fill=RED)
    d.ellipse(box(sx + 8.5, ty + 20.5, sx + 15.5, ty + 27.5), fill=RED)
    # Parking brake: arcs + circle + P.
    px = 882
    d.arc(box(px - 34, ty - 21, px - 6, ty + 21), start=100, end=260, fill=RED, width=int(S(4.5)))
    d.arc(box(px + 6, ty - 21, px + 34, ty + 21), start=280, end=80, fill=RED, width=int(S(4.5)))
    d.ellipse(box(px - 15.5, ty - 16.5, px + 15.5, ty + 16.5), outline=RED, width=int(S(4)))
    d.text((S(px), S(ty + 1)), "P", font=font(29, bold=True), fill=RED, anchor="mm")
    # Low beam: slanted rays + D lens.
    lx = 972
    for i in range(4):
        yy = ty - 15 + i * 9.5
        d.line([S(lx - 31), S(yy), S(lx - 9), S(yy + 5.5)], fill=GREEN, width=int(S(4.5)))
    d.pieslice(box(lx - 9, ty - 20, lx + 31, ty + 20), start=270, end=90, fill=GREEN)
    d.line([S(lx - 9), S(ty - 20), S(lx - 9), S(ty + 20)], fill=GREEN, width=int(S(4)))
    # Auto hold.
    ax = 1068
    d.text((S(ax), S(ty - 8)), "A HOLD", font=font(24, bold=True), fill=GREEN, anchor="mm")
    d.text((S(ax), S(ty + 16)), "AUTO", font=font(19, bold=True), fill=GREEN, anchor="mm")
    # Tire pressure: horseshoe with tread ticks + !.
    tx = 1152
    d.arc(box(tx - 20, ty - 20, tx + 20, ty + 23), start=300, end=240, fill=AMBER, width=int(S(6)))
    for a in range(0, 360, 36):
        if 55 < a < 125:
            continue
        x0 = tx + 20.5 * math.cos(math.radians(a))
        y0 = ty + 1.5 + 21.5 * math.sin(math.radians(a))
        x1 = tx + 26 * math.cos(math.radians(a))
        y1 = ty + 1.5 + 27 * math.sin(math.radians(a))
        d.line([S(x0), S(y0), S(x1), S(y1)], fill=AMBER, width=int(S(4)))
    d.text((S(tx), S(ty + 1)), "!", font=font(33, bold=True), fill=AMBER, anchor="mm")
    # Glow pass + sharp pass.
    img.alpha_composite(layer.filter(ImageFilter.GaussianBlur(S(5.5))))
    img.alpha_composite(layer)



# --- Symmetric program-rendered gauges (v11) ---
# AI-baked gauge tracks were asymmetric with nonlinear spacing and a
# mis-anchored zero, so gauges are now fully program-rendered:
# left/right are strict mirror images about x=960 (same ellipse a/b,
# same 80-degree sweep, same track/fill widths, same tick lengths).
# Method follows anastr/SpeedView (Apache-2.0) PointerSpeedometer:
# ellipse arc + constant stroke width + gradient, reimplemented here.
G_CY, G_A, G_B, G_D = 345.0, 260.0, 334.0, 550.0
G_SWEEP = 80.0          # degrees, both sides
G_TRACK_W, G_FILL_W = 46.0, 36.0

def g_point(side, f):
    """side=-1 left, +1 right; f=value fraction 0..1 (linear)."""
    cx = 960 + side * G_D
    phi = math.radians(40 - G_SWEEP * f)          # right-side angle
    theta = phi if side > 0 else math.pi - phi    # mirrored left angle
    x = cx + G_A * math.cos(theta)
    y = G_CY + G_B * math.sin(theta)
    # inward unit normal (negative ellipse gradient direction)
    gx, gy = (x - cx) / G_A**2, (y - G_CY) / G_B**2
    n = math.hypot(gx, gy)
    return x, y, -gx / n, -gy / n

def g_arc(img, side, f0, f1, width, color, blur=0, dy=0.0, butt_start=True):
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    n = max(2, int(abs(f1 - f0) * 220))
    pts = []
    for i in range(n + 1):
        x, y, _, _ = g_point(side, f0 + (f1 - f0) * i / n)
        pts.append((S(x), S(y + dy)))
    d.line(pts, fill=color, width=max(1, int(S(width))), joint="curve")
    if blur:
        layer = layer.filter(ImageFilter.GaussianBlur(S(blur)))
    img.alpha_composite(layer)

def g_offset_arc(img, side, offset, width, color):
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    pts = []
    for i in range(221):
        x, y, nx, ny = g_point(side, i / 220)
        pts.append((S(x + nx * offset), S(y + ny * offset)))
    d.line(pts, fill=color, width=max(1, int(S(width))), joint="curve")
    img.alpha_composite(layer)

def draw_gauge(img, side, value, vmax, labels, minor, mid, stops, core_stops,
               red_from=None):
    # Track: shadow, rim, dark groove, edge highlights (constant width).
    g_arc(img, side, 0, 1, G_TRACK_W + 10, (0, 0, 0, 130), blur=7, dy=5)
    g_arc(img, side, 0, 1, G_TRACK_W + 4, (110, 135, 160, 95))
    g_arc(img, side, 0, 1, G_TRACK_W, (9, 15, 25, 238))
    if red_from is not None:  # red zone segment on the track
        g_arc(img, side, red_from / vmax, 1, G_TRACK_W, (96, 20, 26, 225))
    g_offset_arc(img, side, G_TRACK_W / 2 - 1.5, 2.2, (190, 215, 240, 70))
    g_offset_arc(img, side, -G_TRACK_W / 2 + 1.5, 2.2, (200, 228, 255, 110))
    # Ticks: three grades, evenly spaced in value (= angle, linear).
    d = ImageDraw.Draw(img)
    steps = int(round(vmax / minor))
    for i in range(steps + 1):
        v = i * minor
        if abs(v / mid - round(v / mid)) < 1e-6 and any(abs(v - l) < 1e-6 for l in labels):
            ln, w, a = 22, 4.2, 240
        elif abs(v / mid - round(v / mid)) < 1e-6:
            ln, w, a = 15, 3.2, 200
        else:
            ln, w, a = 9, 2.2, 150
        x, y, nx, ny = g_point(side, v / vmax)
        col = (255, 84, 84, 255) if (red_from is not None and v >= red_from) else (235, 244, 252, a)
        x0, y0 = x + nx * (G_TRACK_W / 2 + 3), y + ny * (G_TRACK_W / 2 + 3)
        x1, y1 = x + nx * (G_TRACK_W / 2 + 3 + ln), y + ny * (G_TRACK_W / 2 + 3 + ln)
        d.line([S(x0), S(y0), S(x1), S(y1)], fill=col, width=max(1, int(S(w))))
    # Numbers: mirrored positions, identical font size both sides.
    for v in labels:
        x, y, nx, ny = g_point(side, v / vmax)
        lx, ly = x + nx * 78, y + ny * 78
        col = (255, 110, 110, 255) if (red_from is not None and v >= red_from) else (240, 247, 253, 255)
        d.text((S(lx), S(ly)), str(int(v)), font=font(30, bold=True),
               fill=col, anchor="mm")
    # Dynamic fill: butt start exactly at the 0 tick, constant width.
    f1 = max(0.0, min(1.0, value / vmax))
    if f1 > 0:
        for width, alpha, blur, st in ((50, 55, 9, stops),
                                       (G_FILL_W, 255, 0, stops),
                                       (7, 160, 0, core_stops)):
            layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
            ld = ImageDraw.Draw(layer)
            n = max(2, int(f1 * 220))
            for i in range(n):
                fa, fb = f1 * i / n, f1 * (i + 1) / n
                t = (i + 0.5) / n
                col = gradient(st, t)
                v = vmax * (fa + fb) / 2
                if red_from is not None and v > red_from:
                    col = lerp(col, (255, 45, 45), min(1.0, (v - red_from) / 1.5))
                xa, ya, _, _ = g_point(side, fa)
                xb, yb, _, _ = g_point(side, min(f1, fb + 0.006))  # overlap: no segment gaps
                ld.line([S(xa), S(ya), S(xb), S(yb)], fill=col + (alpha,),
                        width=max(1, int(S(width))))
            # round end cap only (start stays butt at 0)
            ex, ey, _, _ = g_point(side, f1)
            end_col = gradient(st, 1)
            if red_from is not None and value > red_from:
                end_col = lerp(end_col, (255, 45, 45), min(1.0, (value - red_from) / 1.5))
            r = width / 2
            ld.ellipse(box(ex - r, ey - r, ex + r, ey + r), fill=end_col + (alpha,))
            if blur:
                layer = layer.filter(ImageFilter.GaussianBlur(S(blur)))
                # clip glow leak below the 0 tick: erase past start plane
                x0, y0, nx, ny = g_point(side, 0)
                # tangent at start points toward increasing f; keep dot>=0 side
                xa, ya, _, _ = g_point(side, 0.01)
                tx, ty = xa - x0, ya - y0
                tn = math.hypot(tx, ty); tx, ty = tx / tn, ty / tn
                arr = np.asarray(layer).copy()
                yy, xx = np.mgrid[0:layer.height, 0:layer.width].astype(np.float32)
                dist = (xx / SS - x0) * tx + (yy / SS - y0) * ty
                arr[dist < 0] = 0
                layer = Image.fromarray(arr)
            img.alpha_composite(layer)
        # Glowing endpoint dot.
        ex, ey, _, _ = g_point(side, f1)
        halo = Image.new("RGBA", img.size, (0, 0, 0, 0))
        ImageDraw.Draw(halo).ellipse(box(ex - 24, ey - 24, ex + 24, ey + 24),
                                     fill=gradient(stops, 1) + (170,))
        img.alpha_composite(halo.filter(ImageFilter.GaussianBlur(S(10))))
        d = ImageDraw.Draw(img)
        d.ellipse(box(ex - 10, ey - 10, ex + 10, ey + 10),
                  fill=gradient(core_stops, 1) + (255,))
        d.ellipse(box(ex - 4.5, ey - 4.5, ex + 4.5, ey + 4.5),
                  fill=(255, 255, 255, 255))


def main():
    img = make_base()

    # --- Symmetric program-rendered gauges: left 86 km/h, right 2.4.
    draw_gauge(img, -1, 86, 240, [0, 60, 120, 180, 240], 10, 30,
               [(0, (10, 90, 255)), (0.55, (30, 170, 255)), (1, (90, 235, 255))],
               [(0, (120, 210, 255)), (1, (225, 252, 255))])
    draw_gauge(img, 1, 2.4, 8, list(range(9)), 0.25, 0.5,
               [(0, (255, 110, 0)), (0.55, (255, 165, 10)), (1, (255, 215, 60))],
               [(0, (255, 190, 90)), (1, (255, 246, 205))], red_from=6.5)
    _d = ImageDraw.Draw(img)
    _x, _y, _nx, _ny = g_point(1, 0)
    _d.text((S(_x + _nx * 78), S(_y + _ny * 78 + 44)), "x1000 r/min",
            font=font(19), fill=(196, 214, 232, 255), anchor="mm")
    # --- Cards ---
    # v4: nav card shrunk ~28% (404x210 -> 292x151), vertically centred on the
    # lyrics card; lyrics card unchanged.
    frosted_card(img, 312, 270, 604, 421)
    frosted_card(img, 1256, 240, 1652, 450)  # right of car, plate stays visible

    # Navigation content with glowing arrow (scaled 0.72 vs v3).
    for width, alpha, blur in ((22, 70, 6), (12, 255, 0.6)):
        layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
        ad = ImageDraw.Draw(layer)
        ad.line([(S(358), S(382)), (S(358), S(326)), (S(398), S(326))],
                fill=(62, 222, 150, alpha), width=int(S(width)), joint="curve")
        ad.polygon([(S(388), S(303)), (S(429), S(326)), (S(388), S(349))],
                   fill=(62, 222, 150, alpha))
        img.alpha_composite(layer.filter(ImageFilter.GaussianBlur(S(blur))))
    glow_text(img, (444, 302), "300", font(46, bold=True), (255, 255, 255, 255), "lm",
              (150, 210, 255), blur=6, glow_alpha=90)
    d = ImageDraw.Draw(img)
    d.text((S(532), S(310)), "m", font=font(27), fill=(224, 236, 248, 255), anchor="lm")
    d.text((S(444), S(346)), "滨江大道", font=font(23), fill=(214, 228, 242, 255), anchor="lm")
    d.text((S(444), S(374)), "Binjiang Ave", font=font(19), fill=(158, 180, 204, 255), anchor="lm")
    progress_bar(img, 444, 577, 398, 0.62,
                 [(0, (24, 160, 104)), (1, (96, 240, 168))])

    # Lyrics card: richer cover art (sunset sea) with glow sun.
    cw = int(S(96))
    cover = Image.new("RGB", (cw, cw))
    ca = np.zeros((cw, cw, 3), np.float32)
    for j in range(cw):
        t = j / cw
        ca[j, :] = gradient([(0, (22, 24, 68)), (0.42, (122, 52, 84)),
                             (0.68, (255, 122, 48)), (0.74, (255, 168, 84)),
                             (0.78, (52, 52, 96)), (1, (14, 22, 52))], t)
    yy, xx = np.mgrid[0:cw, 0:cw].astype(np.float32)
    sun = np.clip(1 - np.sqrt((xx - cw * 0.5) ** 2 + (yy - cw * 0.70) ** 2) / (cw * 0.30), 0, 1)
    ca += (sun ** 2)[..., None] * np.array([120, 70, 18], np.float32)
    cover = Image.fromarray(np.clip(ca, 0, 255).astype(np.uint8))
    cd = ImageDraw.Draw(cover)
    cd.ellipse(box(37, 56, 59, 78), fill=(255, 226, 166))
    cd.line([0, S(72), S(96), S(72)], fill=(255, 196, 130), width=max(1, int(S(1.6))))
    for i, wlen in enumerate((30, 20, 34, 16)):
        yy2 = 79 + i * 4.5
        cd.line([S(48 - wlen / 2), S(yy2), S(48 + wlen / 2), S(yy2)],
                fill=(255, 170, 96), width=max(1, int(S(1.6))))
    img.paste(cover, (int(S(1284)), int(S(276))), rounded_mask(cw, cw, int(S(12))))
    # Glass gloss overlay on the cover: diagonal sheen + top light + rim.
    gloss = np.zeros((cw, cw, 4), np.float32)
    gy2, gx2 = np.mgrid[0:cw, 0:cw].astype(np.float32)
    gdiag = (gx2 / cw) * 0.72 + (1 - gy2 / cw) * 0.55
    gloss[..., 3] = (np.exp(-((gdiag - 0.66) ** 2) / (2 * 0.13 ** 2)) * 74
                     + np.clip(1 - (gy2 / cw) / 0.38, 0, 1) ** 1.6 * 52)
    gloss[..., :3] = 255
    gloss[..., 3] *= np.asarray(rounded_mask(cw, cw, int(S(12)))).astype(np.float32) / 255
    img.alpha_composite(Image.fromarray(np.clip(gloss, 0, 255).astype(np.uint8), "RGBA"),
                        (int(S(1284)), int(S(276))))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle(box(1284, 276, 1380, 372), radius=S(12),
                        outline=(255, 255, 255, 120), width=max(1, int(S(1.2))))
    d.line([S(1294), S(277.2), S(1370), S(277.2)], fill=(255, 255, 255, 190),
           width=max(1, int(S(1.5))))
    d.text((S(1396), S(302)), "海阔天空 — Beyond", font=font(26, bold=True),
           fill=(244, 248, 252, 255), anchor="lm")
    lyric_layer = Image.new("RGBA", (int(S(420)), int(S(44))), (0, 0, 0, 0))
    ImageDraw.Draw(lyric_layer).text((0, S(22)), "在人海之中，寻找那道属于自己的光",
                                     font=font(25), fill=(206, 222, 238, 255), anchor="lm")
    lyric_layer = lyric_layer.resize((int(S(228)), int(S(44))), Image.LANCZOS)
    img.alpha_composite(lyric_layer, (int(S(1400)), int(S(328))))
    progress_bar(img, 1400, 1624, 408, 0.38,
                 [(0, (96, 170, 250)), (1, (190, 232, 255))])

    # --- Speed / gear / mode / turn signals ---
    turn_arrow(ImageDraw.Draw(img), 782, 128, -1, (26, 74, 52, 220))
    glow = Image.new("RGBA", img.size, (0, 0, 0, 0))
    turn_arrow(ImageDraw.Draw(glow), 1148, 112, +1, (62, 230, 152, 255))
    img.alpha_composite(glow.filter(ImageFilter.GaussianBlur(S(8))))
    turn_arrow(ImageDraw.Draw(img), 1148, 112, +1, (84, 242, 166, 255))

    glow_text(img, (768, 252), "舒适", font(30), (228, 238, 248, 255), "mm",
              (140, 190, 240), blur=5, glow_alpha=80)
    glow_text(img, (958, 274), "86", font(220, bold=True), (255, 255, 255, 255), "ms",
              (130, 200, 255), blur=17, glow_alpha=125)

    # Gear badge: vertical gradient fill + glowing border.
    bx0, by0, bx1, by1 = 1104, 142, 1196, 238
    bw, bh = int(S(bx1 - bx0)), int(S(by1 - by0))
    badge_arr = np.zeros((bh, bw, 4), np.uint8)
    for j in range(bh):
        t = j / bh
        col = gradient([(0, (64, 170, 255)), (0.55, (29, 130, 235)), (1, (16, 84, 190))], t)
        badge_arr[j, :, :3] = col
        badge_arr[j, :, 3] = int(74 + 52 * (1 - t))
    badge = Image.fromarray(badge_arr, "RGBA")
    img.paste(badge, (int(S(bx0)), int(S(by0))), rounded_mask(bw, bh, int(S(16))))
    border = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(border).rounded_rectangle(box(bx0, by0, bx1, by1), radius=S(16),
                                             outline=(110, 200, 255, 255), width=int(S(3)))
    img.alpha_composite(border.filter(ImageFilter.GaussianBlur(S(5))))
    img.alpha_composite(border)
    glow_text(img, (1150, 192), "D", font(84, bold=True), (168, 222, 255, 255), "mm",
              (80, 180, 255), blur=8, glow_alpha=150)
    d = ImageDraw.Draw(img)
    d.text((S(1108), S(264)), "km/h", font=font(30), fill=(228, 238, 248, 255), anchor="lm")

    # --- Top-left time / temperature ---
    glow_text(img, (56, 52), "11:25", font(32, bold=True), (240, 246, 252, 255), "lm",
              (140, 190, 240), blur=5, glow_alpha=70)
    d = ImageDraw.Draw(img)
    d.line([S(172), S(34), S(172), S(70)], fill=(150, 172, 198, 170), width=max(1, int(S(1.5))))
    d.line([S(214), S(35), S(214), S(58)], fill=(150, 212, 255, 255), width=int(S(4.5)))
    d.ellipse(box(205, 53, 223, 71), outline=(150, 212, 255, 255), width=int(S(3.5)))
    d.ellipse(box(210.5, 58.5, 217.5, 65.5), fill=(150, 212, 255, 255))
    d.text((S(238), S(52)), "18°C", font=font(32), fill=(214, 230, 244, 255), anchor="lm")

    # --- Fuel component (v7: top-right, borderless) ---
    # No capsule border/background: contents float on the scene with soft
    # shadow/glow for readability, clear of tach 8/7 labels below.
    # Pump icon (small).
    icon = Image.new("RGBA", img.size, (0, 0, 0, 0))
    idr = ImageDraw.Draw(icon)
    ix, iy = 1612, 30
    idr.rounded_rectangle(box(ix, iy, ix + 23, iy + 31), radius=S(3),
                          outline=(244, 248, 252, 255), width=int(S(3.2)))
    idr.rectangle(box(ix + 5, iy + 5, ix + 18, iy + 15), fill=(244, 248, 252, 255))
    idr.line([(S(ix + 23), S(iy + 9)), (S(ix + 31), S(iy + 16)), (S(ix + 31), S(iy + 29))],
             fill=(244, 248, 252, 255), width=int(S(3.2)), joint="curve")
    img.alpha_composite(icon.filter(ImageFilter.GaussianBlur(S(3))))
    img.alpha_composite(icon)
    glow_text(img, (1656, 46), "68%", font(36, bold=True), (255, 255, 255, 255), "lm",
              (130, 205, 255), blur=7, glow_alpha=95)
    glow_text(img, (1866, 46), "续航 412 km", font(21), (222, 236, 250, 255), "rm",
              (10, 20, 40), blur=5, glow_alpha=170)
    d = ImageDraw.Draw(img)
    # Horizontal gradient fuel bar (68%) with highlight, ticks, glowing tip.
    # Widened to the full row now the coolant mini-bar is gone (v7).
    bx0, bx1, by = 1612, 1866, 74
    d.rounded_rectangle(box(bx0, by, bx1, by + 10), radius=S(5), fill=(52, 74, 98, 200))
    fill_end = bx0 + (bx1 - bx0) * 0.68
    bar = Image.new("RGBA", img.size, (0, 0, 0, 0))
    bd = ImageDraw.Draw(bar)
    segs = 64
    for i in range(segs):
        t0, t1 = i / segs, (i + 1) / segs
        col = gradient([(0, (24, 118, 220)), (0.55, (64, 188, 255)), (1, (150, 236, 255))], t0)
        bd.rectangle(box(bx0 + (fill_end - bx0) * t0, by,
                         bx0 + (fill_end - bx0) * t1 + 1, by + 10), fill=col + (255,))
    bd.line([S(bx0 + 5), S(by + 2.2), S(fill_end - 4), S(by + 2.2)],
            fill=(255, 255, 255, 175), width=max(1, int(S(1.8))))
    mask = Image.new("L", img.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle(box(bx0, by, bx1, by + 10), radius=S(5), fill=255)
    img.paste(bar, (0, 0), mask)
    d = ImageDraw.Draw(img)
    for t in (0.25, 0.5, 0.75):
        tx = bx0 + (bx1 - bx0) * t
        d.line([S(tx), S(by + 1.5), S(tx), S(by + 8.5)], fill=(10, 24, 40, 160),
               width=max(1, int(S(1.4))))
    tip = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(tip).ellipse(box(fill_end - 11, by - 6, fill_end + 11, by + 16),
                                 fill=(140, 226, 255, 170))
    img.alpha_composite(tip.filter(ImageFilter.GaussianBlur(S(5))))
    d = ImageDraw.Draw(img)
    d.ellipse(box(fill_end - 5, by, fill_end + 5, by + 10), fill=(245, 252, 255, 255))
    # --- Coolant bar (v7: back to lower-left, below/inside speed arc) ---
    # Arc bottom reaches ~y620 near x372; bar sits lower-left x56-300,
    # clear of the arc track and its 0/60 labels.
    glow_text(img, (56, 628), "水温", font(20), (196, 216, 238, 255), "lm",
              (10, 20, 40), blur=5, glow_alpha=150)
    d = ImageDraw.Draw(img)
    tx0 = 68
    d.line([S(tx0), S(650), S(tx0), S(668)], fill=(170, 208, 240, 255), width=int(S(4)))
    d.ellipse(box(tx0 - 7, 664, tx0 + 7, 678), outline=(170, 208, 240, 255),
              width=int(S(3)))
    d.ellipse(box(tx0 - 3.2, 667.8, tx0 + 3.2, 674.2), fill=(170, 208, 240, 255))
    # Gradient track blue -> teal -> red with groove + highlight.
    gx0, gx1, gy = 92, 300, 660
    d.rounded_rectangle(box(gx0, gy, gx1, gy + 9), radius=S(4.5), fill=(30, 44, 62, 200))
    cbar = Image.new("RGBA", img.size, (0, 0, 0, 0))
    cd = ImageDraw.Draw(cbar)
    for i in range(72):
        t = i / 71
        col = gradient([(0, (60, 155, 255)), (0.55, (120, 220, 210)), (1, (255, 84, 64))], t)
        x0 = gx0 + (gx1 - gx0) * t
        cd.rectangle(box(x0, gy, x0 + (gx1 - gx0) / 72 + 1, gy + 9), fill=col + (235,))
    cd.line([S(gx0 + 5), S(gy + 2), S(gx1 - 5), S(gy + 2)],
            fill=(255, 255, 255, 140), width=max(1, int(S(1.6))))
    cmask = Image.new("L", img.size, 0)
    ImageDraw.Draw(cmask).rounded_rectangle(box(gx0, gy, gx1, gy + 9), radius=S(4.5), fill=255)
    img.paste(cbar, (0, 0), cmask)
    # White marker at normal operating temperature (~55% of scale) + glow.
    mx = gx0 + (gx1 - gx0) * 0.55
    mtip = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(mtip).ellipse(box(mx - 10, gy - 6, mx + 10, gy + 15),
                                 fill=(180, 230, 225, 160))
    img.alpha_composite(mtip.filter(ImageFilter.GaussianBlur(S(5))))
    d = ImageDraw.Draw(img)
    d.ellipse(box(mx - 5, gy - 0.5, mx + 5, gy + 9.5), fill=(245, 252, 255, 255))
    glow_text(img, (314, 664), "90°C", font(20), (222, 236, 250, 255), "lm",
              (10, 20, 40), blur=5, glow_alpha=150)

    # Speed-limit sign (v5: left of the car, centred below the nav card
    # x312-604/y270-421; sign x416-500/y440-524, label to its right):
    # shadow, glossy face, highlight arc.
    sign_shadow = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(sign_shadow).ellipse(box(418, 446, 502, 530), fill=(0, 0, 0, 175))
    img.alpha_composite(sign_shadow.filter(ImageFilter.GaussianBlur(S(8))))
    d = ImageDraw.Draw(img)
    d.ellipse(box(416, 440, 500, 524), fill=(250, 252, 254, 255))
    d.ellipse(box(416, 440, 500, 524), outline=(236, 40, 48, 255), width=int(S(9)))
    d.arc(box(423, 447, 493, 517), start=115, end=215, fill=(255, 255, 255, 190), width=int(S(3.5)))
    d.text((S(458), S(483)), "60", font=font(42, bold=True), fill=(16, 20, 28, 255), anchor="mm")
    glow_text(img, (514, 482), "限速", font(24), (214, 230, 244, 255), "lm",
              (140, 190, 240), blur=5, glow_alpha=80)

    # --- Door top-down icon + telltales ---
    dx, dy = 960, 628
    door = Image.new("RGBA", img.size, (0, 0, 0, 0))
    dd = ImageDraw.Draw(door)
    dd.rounded_rectangle(box(dx - 17, dy - 34, dx + 17, dy + 34), radius=S(13),
                         fill=(10, 22, 30, 120), outline=(150, 220, 180, 225), width=int(S(2.5)))
    dd.rounded_rectangle(box(dx - 12, dy - 15, dx + 12, dy + 12), radius=S(6),
                         outline=(150, 220, 180, 165), width=int(S(2)))
    dd.line([S(dx - 17), S(dy - 2), S(dx - 12), S(dy - 2)], fill=(150, 220, 180, 165),
            width=int(S(2)))
    dd.line([S(dx + 12), S(dy - 2), S(dx + 17), S(dy - 2)], fill=(150, 220, 180, 165),
            width=int(S(2)))
    img.alpha_composite(door.filter(ImageFilter.GaussianBlur(S(3))))
    img.alpha_composite(door)
    draw_telltales(img)

    # --- Odometer ---
    d = ImageDraw.Draw(img)
    d.text((S(1548), S(634)), "总里程", font=font(25), fill=(164, 194, 222, 255), anchor="lm")
    glow_text(img, (1548, 676), "28,436", font(36, bold=True), (244, 248, 252, 255), "lm",
              (130, 195, 245), blur=5, glow_alpha=70)
    d = ImageDraw.Draw(img)
    d.text((S(1710), S(685)), "km", font=font(24), fill=(196, 212, 230, 255), anchor="lm")
    d.line([S(1748), S(622), S(1748), S(694)], fill=(135, 165, 195, 180), width=max(1, int(S(1.5))))
    d.text((S(1774), S(634)), "Trip", font=font(25), fill=(164, 194, 222, 255), anchor="lm")
    glow_text(img, (1768, 676), "326.8", font(33, bold=True), (244, 248, 252, 255), "lm",
              (130, 195, 245), blur=5, glow_alpha=70)
    d = ImageDraw.Draw(img)
    d.text((S(1868), S(685)), "km", font=font(24), fill=(196, 212, 230, 255), anchor="lm")

    full = img.convert("RGB").resize((W, H), Image.LANCZOS)
    strip_h = 300
    out = Image.new("RGB", (W, H + strip_h), (5, 8, 14))
    out.paste(full, (0, 0))
    # 0-start zooms: left crop and its exact mirror crop on the right.
    for j, (cx0, label) in enumerate(((70, "LEFT 0 START x2"), (1610, "RIGHT 0 START x2"))):
        crop = full.crop((cx0, 420, cx0 + 240, 620)).resize((480, 260), Image.LANCZOS)
        px = 240 + j * 720
        out.paste(crop, (px, H + 34))
        dd = ImageDraw.Draw(out)
        dd.rectangle([px, H + 34, px + 480, H + 294], outline=(120, 160, 200), width=2)
        dd.text((px, H + 8), label, font=ImageFont.truetype(BOLD, 22, index=SC_INDEX),
                fill=(220, 235, 250))
    out.save(OUT)
    print(f"saved {OUT} {out.size}")


if __name__ == "__main__":
    main()
