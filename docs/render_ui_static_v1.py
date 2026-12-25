#!/usr/bin/env python3
"""Render the Lynk & Co 03 cluster static UI v1 at 1920x720 (2x supersampled)."""
import math
import random
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path.home() / "workspace/projects/lynk03-dashboard"
OUT = ROOT / "docs/ui-static-v1.png"
CAR = ROOT / "assets/car-model-main.webp"
SS = 2
W, H = 1920, 720

REG = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
BOLD = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"
SC_INDEX = 2  # Noto Sans CJK SC face inside both TTCs


def font(size, bold=False):
    return ImageFont.truetype(BOLD if bold else REG, int(size * SS), index=SC_INDEX)


def S(v):
    return v * SS


def box(x0, y0, x1, y1):
    return [S(x0), S(y0), S(x1), S(y1)]


def lerp(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))


def make_background():
    """Sunset album-theme background: indigo sky, orange horizon, road perspective."""
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    top = np.array([4, 7, 18], np.float32)
    mid = np.array([18, 18, 43], np.float32)
    horizon = np.array([116, 43, 32], np.float32)
    bottom = np.array([8, 6, 14], np.float32)
    img = np.zeros((H, W, 3), np.float32)
    t1 = np.clip(yy / 405, 0, 1)[..., None]
    img[:] = top * (1 - t1) + mid * t1
    t2 = np.clip((yy - 250) / 175, 0, 1)[..., None]
    img[:] = img * (1 - t2 * 0.72) + horizon * (t2 * 0.72)
    t3 = np.clip((yy - 425) / 295, 0, 1)[..., None]
    img[:] = img * (1 - t3) + bottom * t3
    # Radial sunset glow centred on the horizon behind the car.
    d = np.sqrt(((xx - 960) / 760) ** 2 + ((yy - 408) / 235) ** 2)
    glow = np.clip(1 - d, 0, 1) ** 1.7
    img += glow[..., None] * np.array([128, 52, 20], np.float32)
    d2 = np.sqrt(((xx - 960) / 390) ** 2 + ((yy - 412) / 130) ** 2)
    img += (np.clip(1 - d2, 0, 1) ** 2)[..., None] * np.array([104, 46, 14], np.float32)
    # Vignette.
    dv = np.sqrt(((xx - 960) / 1180) ** 2 + ((yy - 360) / 520) ** 2)
    img *= (1 - 0.42 * np.clip(dv - 0.45, 0, 1))[..., None]
    base = Image.fromarray(np.clip(img, 0, 255).astype(np.uint8)).resize(
        (W * SS, H * SS), Image.BICUBIC).convert("RGBA")

    # Cloud streaks near the horizon.
    clouds = Image.new("RGBA", base.size, (0, 0, 0, 0))
    cd = ImageDraw.Draw(clouds)
    rng = random.Random(20261224)
    for _ in range(170):
        y = rng.uniform(215, 428)
        x = rng.uniform(120, 1800)
        length = rng.uniform(90, 520) * (0.45 + (y - 215) / 260)
        thick = rng.uniform(2, 13)
        warm = rng.choice([(255, 116, 48), (255, 154, 64), (214, 74, 54), (255, 196, 110)])
        alpha = int(rng.uniform(26, 92) * (1 - abs(x - 960) / 1500))
        cd.line([S(x - length / 2), S(y), S(x + length / 2), S(y + rng.uniform(-3, 3))],
                fill=warm + (max(alpha, 0),), width=max(1, int(S(thick))))
    base.alpha_composite(clouds.filter(ImageFilter.GaussianBlur(S(3))))

    # Road surface + perspective streaks.
    road = Image.new("RGBA", base.size, (0, 0, 0, 0))
    rd = ImageDraw.Draw(road)
    rd.polygon([(S(455), S(720)), (S(800), S(420)), (S(1120), S(420)), (S(1510), S(720))],
               fill=(12, 8, 16, 168))
    for i in range(55):
        x_bottom = rng.uniform(-80, 2000)
        x_top = 960 + (x_bottom - 960) * rng.uniform(0.05, 0.16)
        y0 = rng.uniform(430, 690)
        y1 = min(720, y0 + rng.uniform(35, 190))
        x0 = x_top + (x_bottom - x_top) * ((y0 - 420) / 300)
        x1 = x_top + (x_bottom - x_top) * ((y1 - 420) / 300)
        col = rng.choice([(255, 104, 44), (255, 150, 62), (190, 70, 48), (255, 190, 105)])
        rd.line([S(x0), S(y0), S(x1), S(y1)], fill=col + (rng.randint(12, 44),),
                width=max(1, int(S(rng.uniform(1, 3.2)))))
    base.alpha_composite(road.filter(ImageFilter.GaussianBlur(S(1.6))))

    # Glowing lane lines curving to the vanishing point.
    for sign in (-1, 1):
        lane = Image.new("RGBA", base.size, (0, 0, 0, 0))
        ld = ImageDraw.Draw(lane)
        pts = []
        for i in range(61):
            t = i / 60
            x = 960 + sign * (355 * (1 - t) ** 1.55 + 118 * t)
            y = 720 - 292 * t
            pts.append((S(x), S(y)))
        for width, alpha in ((18, 52), (9, 120), (4, 255)):
            ld.line(pts, fill=(255, 112, 48, alpha), width=int(S(width)), joint="curve")
        base.alpha_composite(lane.filter(ImageFilter.GaussianBlur(S(2.2))))
    return base.convert("RGBA")


def arc_point(cx, cy, rx, ry, frac, side):
    theta = math.radians(90 + side * 180 * frac)  # side=+1 left arc, -1 right arc
    return cx + rx * math.cos(theta), cy + ry * math.sin(theta)


def draw_arc(img, cx, side, value, vmax, fill_color, labels, minor_step, label_fmt=str, red_from=None):
    cy, rx, ry = 362, 188, 258
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)

    def pts(f0, f1, n=90):
        return [(S(x), S(y)) for x, y in
                (arc_point(cx, cy, rx, ry, f0 + (f1 - f0) * i / n, side) for i in range(n + 1))]

    # Track + glow + fill.
    d.line(pts(0, 1), fill=(34, 54, 77, 235), width=int(S(9)), joint="curve")
    frac = value / vmax
    for width, alpha in ((24, 36), (15, 72)):
        d.line(pts(0, frac), fill=fill_color + (alpha,), width=int(S(width)), joint="curve")
    d.line(pts(0, frac), fill=fill_color + (255,), width=int(S(9)), joint="curve")
    if red_from is not None:
        d.line(pts(red_from / vmax, 1), fill=(255, 77, 77, 190), width=int(S(9)), joint="curve")
    # Ticks.
    v = 0.0
    while v <= vmax + 1e-6:
        f = v / vmax
        major = any(abs(v - lab) < 1e-6 for lab in labels)
        x, y = arc_point(cx, cy, rx, ry, f, side)
        xi, yi = arc_point(cx, cy, rx - (17 if major else 11), ry - (17 if major else 11), f, side)
        lit = v <= value
        col = fill_color if lit else (126, 150, 175)
        d.line([S(x), S(y), S(xi), S(yi)], fill=col + (235 if major else 165,),
               width=int(S(2.4 if major else 1.4)))
        v += minor_step
    # Bright tip.
    tx, ty = arc_point(cx, cy, rx, ry, frac, side)
    d.ellipse(box(tx - 7, ty - 7, tx + 7, ty + 7), fill=(255, 255, 255, 255))
    d.ellipse(box(tx - 4, ty - 4, tx + 4, ty + 4), fill=fill_color + (255,))
    img.alpha_composite(layer.filter(ImageFilter.GaussianBlur(S(0.7))))
    # Labels inside the arc.
    d = ImageDraw.Draw(img)
    for lab in labels:
        f = lab / vmax
        x, y = arc_point(cx, cy, rx - 48, ry - 48, f, side)
        d.text((S(x), S(y)), label_fmt(lab), font=font(30, bold=True),
               fill=(205, 220, 235, 255), anchor="mm")


def rounded_card(img, x0, y0, x1, y1):
    # Frosted-glass approximation: blurred backdrop patch + translucent fill + border.
    patch = img.crop((int(S(x0)), int(S(y0)), int(S(x1)), int(S(y1)))).filter(
        ImageFilter.GaussianBlur(S(14)))
    mask = Image.new("L", patch.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, patch.width - 1, patch.height - 1],
                                           radius=int(S(20)), fill=255)
    img.paste(patch, (int(S(x0)), int(S(y0))), mask)
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    d.rounded_rectangle(box(x0, y0, x1, y1), radius=S(20), fill=(16, 30, 46, 132),
                        outline=(120, 170, 215, 105), width=max(1, int(S(1.2))))
    # Top edge highlight.
    d.line([S(x0 + 24), S(y0 + 1.5), S(x1 - 24), S(y0 + 1.5)], fill=(255, 255, 255, 52),
           width=max(1, int(S(1.2))))
    img.alpha_composite(layer)


def progress_bar(d, x0, x1, y, frac, color):
    d.rounded_rectangle(box(x0, y, x1, y + 5), radius=S(2.5), fill=(120, 140, 160, 90))
    d.rounded_rectangle(box(x0, y, x0 + (x1 - x0) * frac, y + 5), radius=S(2.5),
                        fill=color + (255,))
    kx = x0 + (x1 - x0) * frac
    d.ellipse(box(kx - 6, y - 3.5, kx + 6, y + 8.5), fill=(235, 245, 255, 255))


def paste_car(img):
    car = Image.open(CAR).convert("RGB")
    crop = car.crop((228, 234, 1686, 896))  # tight bbox of the model on black
    target_w = 576
    target_h = round(target_w * crop.height / crop.width)
    crop = crop.resize((int(S(target_w)), int(S(target_h))), Image.LANCZOS)
    arr = np.asarray(crop).astype(np.float32)
    lum = arr.max(axis=2)
    # Silhouette key: flood-fill the black background from the borders so dark
    # windows/body panels inside the silhouette stay opaque (no see-through glass).
    from scipy import ndimage
    dark = lum < 16
    labels, _ = ndimage.label(dark)
    border = set(np.unique(np.concatenate(
        [labels[0, :], labels[-1, :], labels[:, 0], labels[:, -1]]))) - {0}
    background = np.isin(labels, list(border))
    alpha = np.where(background, 0, 255).astype(np.uint8)
    alpha = np.asarray(Image.fromarray(alpha).filter(ImageFilter.GaussianBlur(1.6)))
    rgba = np.dstack([arr.astype(np.uint8), alpha])
    car_rgba = Image.fromarray(rgba, "RGBA")
    # Soft shadow under the car.
    shadow = Image.new("RGBA", img.size, (0, 0, 0, 0))
    sd = ImageDraw.Draw(shadow)
    sd.ellipse(box(706, 558, 1228, 622), fill=(0, 0, 0, 150))
    img.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(S(16))))
    x = int(S(960 - target_w / 2))
    y = int(S(604 - target_h))
    img.alpha_composite(car_rgba, (x, y))


def turn_arrow(d, cx, cy, direction, color):
    # direction: -1 left, +1 right
    pts = [(cx - direction * 26, cy - 13), (cx + direction * 4, cy - 13),
           (cx + direction * 4, cy - 27), (cx + direction * 30, cy),
           (cx + direction * 4, cy + 27), (cx + direction * 4, cy + 13),
           (cx - direction * 26, cy + 13)]
    d.polygon([(S(x), S(y)) for x, y in pts], fill=color)


def main():
    img = make_background()
    d = ImageDraw.Draw(img)

    # --- Arcs (behind cards / fuel) ---
    draw_arc(img, 372, +1, 86, 240, (46, 168, 255), [0, 60, 120, 180, 240], 10)
    draw_arc(img, 1548, -1, 2.4, 8, (255, 180, 84), list(range(9)), 0.5, red_from=6.5)
    d = ImageDraw.Draw(img)
    d.text((S(1768), S(505)), "x1000", font=font(22), fill=(150, 170, 192, 255), anchor="lm")
    d.text((S(1768), S(533)), "r/min", font=font(22), fill=(150, 170, 192, 255), anchor="lm")

    # --- Cards ---
    rounded_card(img, 308, 252, 712, 462)
    rounded_card(img, 1196, 252, 1628, 462)
    d = ImageDraw.Draw(img)

    # Navigation card content.
    arrow_layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ad = ImageDraw.Draw(arrow_layer)
    ad.line([(S(372), S(408)), (S(372), S(330)), (S(428), S(330))],
            fill=(62, 207, 142, 255), width=int(S(17)), joint="curve")
    ad.polygon([(S(414), S(300)), (S(466), S(330)), (S(414), S(360))], fill=(62, 207, 142, 255))
    img.alpha_composite(arrow_layer.filter(ImageFilter.GaussianBlur(S(0.6))))
    d = ImageDraw.Draw(img)
    d.text((S(492), S(296)), "300", font=font(64, bold=True), fill=(255, 255, 255, 255), anchor="lm")
    d.text((S(612), S(306)), "m", font=font(38), fill=(220, 232, 244, 255), anchor="lm")
    d.text((S(492), S(356)), "滨江大道", font=font(32), fill=(205, 220, 235, 255), anchor="lm")
    d.text((S(492), S(396)), "Binjiang Ave", font=font(27), fill=(150, 172, 196, 255), anchor="lm")
    progress_bar(d, 492, 676, 430, 0.62, (62, 207, 142))

    # Lyrics card content: album-cover sunset block.
    cover = Image.new("RGB", (int(S(96)), int(S(96))))
    ca = np.zeros((cover.height, cover.width, 3), np.float32)
    for j in range(cover.height):
        t = j / cover.height
        ca[j, :] = lerp((32, 28, 74), (255, 122, 48), t ** 1.4) if t < 0.72 else \
            lerp((255, 122, 48), (24, 34, 66), (t - 0.72) / 0.28)
    cover = Image.fromarray(ca.astype(np.uint8))
    cd = ImageDraw.Draw(cover)
    cd.ellipse(box(36, 50, 60, 74), fill=(255, 214, 140))
    cd.line([0, S(70), S(96), S(70)], fill=(255, 180, 110), width=max(1, int(S(1.5))))
    mask = Image.new("L", cover.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, cover.width - 1, cover.height - 1],
                                           radius=int(S(12)), fill=255)
    img.paste(cover, (int(S(1228)), int(S(288))), mask)
    d = ImageDraw.Draw(img)
    d.text((S(1348), S(314)), "海阔天空 — Beyond", font=font(28, bold=True),
           fill=(240, 246, 252, 255), anchor="lm")
    lyric_layer = Image.new("RGBA", (int(S(420)), int(S(44))), (0, 0, 0, 0))
    ImageDraw.Draw(lyric_layer).text((0, S(22)), "在人海之中，寻找那道属于自己的光",
                                     font=font(25), fill=(198, 214, 230, 255), anchor="lm")
    lyric_layer = lyric_layer.resize((int(S(252)), int(S(44))), Image.LANCZOS)
    img.alpha_composite(lyric_layer, (int(S(1348)), int(S(340))))
    d = ImageDraw.Draw(img)
    progress_bar(d, 1348, 1592, 420, 0.38, (170, 215, 255))

    # --- Car model ---
    paste_car(img)
    d = ImageDraw.Draw(img)

    # --- Speed / gear / mode / turn signals ---
    turn_arrow(d, 782, 128, -1, (30, 82, 58, 255))
    glow = Image.new("RGBA", img.size, (0, 0, 0, 0))
    turn_arrow(ImageDraw.Draw(glow), 1148, 112, +1, (62, 207, 142, 255))
    img.alpha_composite(glow.filter(ImageFilter.GaussianBlur(S(7))))
    d = ImageDraw.Draw(img)
    turn_arrow(d, 1148, 112, +1, (74, 230, 155, 255))

    d.text((S(768), S(252)), "舒适", font=font(30), fill=(220, 232, 244, 255), anchor="mm")
    # Soft glow behind the speed digits.
    glow = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(glow).text((S(958), S(272)), "86", font=font(220, bold=True),
                              fill=(120, 190, 255, 120), anchor="ms")
    img.alpha_composite(glow.filter(ImageFilter.GaussianBlur(S(16))))
    d = ImageDraw.Draw(img)
    d.text((S(958), S(272)), "86", font=font(220, bold=True), fill=(255, 255, 255, 255), anchor="ms")
    # Gear badge.
    badge = Image.new("RGBA", img.size, (0, 0, 0, 0))
    bd = ImageDraw.Draw(badge)
    bd.rounded_rectangle(box(1104, 142, 1196, 238), radius=S(16), fill=(29, 155, 240, 36),
                         outline=(77, 178, 255, 255), width=int(S(3)))
    img.alpha_composite(badge.filter(ImageFilter.GaussianBlur(S(1))))
    d = ImageDraw.Draw(img)
    d.text((S(1150), S(192)), "D", font=font(84, bold=True), fill=(77, 178, 255, 255), anchor="mm")
    d.text((S(1108), S(262)), "km/h", font=font(30), fill=(220, 232, 244, 255), anchor="lm")

    # --- Top-left time / temperature ---
    d.text((S(56), S(52)), "11:25", font=font(32, bold=True), fill=(235, 242, 250, 255), anchor="lm")
    d.line([S(172), S(34), S(172), S(70)], fill=(140, 160, 182, 160), width=max(1, int(S(1.5))))
    # Thermometer icon.
    d.line([S(214), S(36), S(214), S(58)], fill=(140, 205, 255, 255), width=int(S(4)))
    d.ellipse(box(206, 54, 222, 70), outline=(140, 205, 255, 255), width=int(S(3)))
    d.ellipse(box(211, 59, 217, 65), fill=(140, 205, 255, 255))
    d.text((S(238), S(52)), "18°C", font=font(32), fill=(205, 222, 238, 255), anchor="lm")

    # --- Fuel block (left) ---
    # Fuel-pump icon.
    fx, fy = 52, 420
    d.rounded_rectangle(box(fx, fy, fx + 34, fy + 46), radius=S(4),
                       outline=(240, 246, 252, 255), width=int(S(4)))
    d.rectangle(box(fx + 7, fy + 8, fx + 27, fy + 24), fill=(240, 246, 252, 255))
    d.line([(S(fx + 34), S(fy + 14)), (S(fx + 46), S(fy + 24)), (S(fx + 46), S(fy + 44))],
           fill=(240, 246, 252, 255), width=int(S(4)), joint="curve")
    d.text((S(112), S(442)), "68", font=font(64, bold=True), fill=(255, 255, 255, 255), anchor="lm")
    d.text((S(196), S(452)), "%", font=font(36, bold=True), fill=(220, 232, 244, 255), anchor="lm")
    # Segmented fuel bar (8 segments, 68% lit).
    for i in range(8):
        x0 = 44 + i * 23
        lit = i < 5 or (i == 5)
        col = (120, 215, 255, 255) if i < 5 else ((70, 150, 205, 255) if i == 5 else (52, 72, 94, 200))
        d.polygon([(S(x0 + 5), S(486)), (S(x0 + 22), S(486)), (S(x0 + 17), S(504)), (S(x0), S(504))],
                  fill=col)
    d.text((S(44), S(536)), "续航", font=font(26), fill=(185, 202, 220, 255), anchor="lm")
    d.text((S(112), S(536)), "412", font=font(44, bold=True), fill=(255, 255, 255, 255), anchor="lm")
    d.text((S(196), S(544)), "km", font=font(26), fill=(185, 202, 220, 255), anchor="lm")
    # Coolant temperature mini-bar.
    d.line([S(52), S(566), S(52), S(580)], fill=(160, 200, 235, 255), width=int(S(3.5)))
    d.ellipse(box(46, 578, 58, 590), outline=(160, 200, 235, 255), width=int(S(2.5)))
    for i in range(40):
        t = i / 39
        col = lerp((70, 160, 255), (255, 90, 70), t)
        x0 = 72 + i * 3.4
        d.line([S(x0), S(582), S(x0 + 3.4), S(582)], fill=col + (220,), width=int(S(5)))
    d.ellipse(box(132, 576, 144, 588), fill=(240, 248, 255, 255))

    # Speed-limit sign.
    d.ellipse(box(42, 604, 146, 708), fill=(248, 250, 252, 255), outline=(232, 38, 45, 255),
              width=int(S(11)))
    d.text((S(94), S(658)), "60", font=font(52, bold=True), fill=(18, 22, 30, 255), anchor="mm")
    d.text((S(168), S(636)), "限速", font=font(26), fill=(185, 202, 220, 255), anchor="lm")
    d.text((S(168), S(674)), "60 km/h", font=font(26), fill=(185, 202, 220, 255), anchor="lm")

    # --- Door-status top-down icon + telltale row ---
    dx, dy = 960, 630
    d.rounded_rectangle(box(dx - 17, dy - 34, dx + 17, dy + 34), radius=S(13),
                       outline=(150, 190, 165, 200), width=int(S(2.5)))
    d.rounded_rectangle(box(dx - 12, dy - 16, dx + 12, dy + 12), radius=S(6),
                       outline=(150, 190, 165, 150), width=int(S(2)))
    ty = 686
    # Seatbelt.
    sx = 786
    d.ellipse(box(sx - 7, ty - 24, sx + 7, ty - 10), fill=(255, 90, 90, 255))
    d.line([(S(sx), S(ty - 8)), (S(sx - 3), S(ty + 12))], fill=(255, 90, 90, 255), width=int(S(6)))
    d.line([(S(sx - 14), S(ty - 6)), (S(sx + 13), S(ty + 14))], fill=(255, 90, 90, 255), width=int(S(5)))
    d.line([(S(sx - 3), S(ty + 12)), (S(sx - 15), S(ty + 24))], fill=(255, 90, 90, 255), width=int(S(6)))
    d.line([(S(sx - 3), S(ty + 12)), (S(sx + 11), S(ty + 24))], fill=(255, 90, 90, 255), width=int(S(6)))
    # Parking brake.
    px = 882
    d.text((S(px - 26), S(ty)), "(", font=font(40, bold=True), fill=(255, 90, 90, 255), anchor="mm")
    d.ellipse(box(px - 15, ty - 16, px + 15, ty + 16), outline=(255, 90, 90, 255), width=int(S(3.5)))
    d.text((S(px), S(ty + 1)), "P", font=font(30, bold=True), fill=(255, 90, 90, 255), anchor="mm")
    d.text((S(px + 26), S(ty)), ")", font=font(40, bold=True), fill=(255, 90, 90, 255), anchor="mm")
    # Low beam.
    lx = 972
    for i in range(4):
        yy = ty - 14 + i * 9
        d.line([S(lx - 30), S(yy), S(lx - 8), S(yy + 5)], fill=(62, 207, 142, 255), width=int(S(4)))
    d.pieslice(box(lx - 8, ty - 19, lx + 30, ty + 19), start=270, end=90, fill=(62, 207, 142, 255))
    # Auto hold.
    ax = 1068
    d.text((S(ax), S(ty - 8)), "A HOLD", font=font(24, bold=True), fill=(62, 207, 142, 255), anchor="mm")
    d.text((S(ax), S(ty + 16)), "AUTO", font=font(19, bold=True), fill=(62, 207, 142, 255), anchor="mm")
    # Tire pressure.
    tx = 1152
    d.arc(box(tx - 20, ty - 20, tx + 20, ty + 22), start=305, end=235, fill=(255, 194, 77, 255),
          width=int(S(5)))
    for a in range(0, 360, 45):
        x0 = tx + 20 * math.cos(math.radians(a))
        y0 = ty + 1 + 21 * math.sin(math.radians(a))
        x1 = tx + 25 * math.cos(math.radians(a))
        y1 = ty + 1 + 26 * math.sin(math.radians(a))
        if y1 < ty + 20:
            d.line([S(x0), S(y0), S(x1), S(y1)], fill=(255, 194, 77, 255), width=int(S(3.5)))
    d.text((S(tx), S(ty + 1)), "!", font=font(32, bold=True), fill=(255, 194, 77, 255), anchor="mm")

    # --- Odometer (bottom right) ---
    d.text((S(1548), S(634)), "总里程", font=font(25), fill=(150, 180, 210, 255), anchor="lm")
    d.text((S(1548), S(676)), "28,436", font=font(36, bold=True), fill=(240, 246, 252, 255), anchor="lm")
    d.text((S(1708), S(684)), "km", font=font(24), fill=(185, 202, 220, 255), anchor="lm")
    d.line([S(1746), S(622), S(1746), S(694)], fill=(120, 150, 180, 170), width=max(1, int(S(1.5))))
    d.text((S(1772), S(634)), "Trip", font=font(25), fill=(150, 180, 210, 255), anchor="lm")
    d.text((S(1766), S(676)), "326.8", font=font(33, bold=True), fill=(240, 246, 252, 255), anchor="lm")
    d.text((S(1866), S(684)), "km", font=font(24), fill=(185, 202, 220, 255), anchor="lm")

    out = img.convert("RGB").resize((W, H), Image.LANCZOS)
    out.save(OUT)
    print(f"saved {OUT} {out.size}")


if __name__ == "__main__":
    main()
