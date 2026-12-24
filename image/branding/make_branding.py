"""EMBER branding for the Rabbit R1: MTK logo partition, boot and shutdown animations.

Same look as the launcher's boot screen: Void background, three dashed SIGNAL rings around «R1», EMBER//OS in Tektur.
    python make_branding.py [<stock logo.bin>] <out dir>
Writes bootanimation.zip and shutdownanimation.zip; with the stock logo partition also logo.bin (same layout as
stock: 60 images, only the Rabbit ones replaced) and preview.png.
"""
import math
import struct
import sys
import zipfile
import zlib
from io import BytesIO
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

W, H = 480, 640
# The launcher's palette (ui/OsTheme.kt) and its boot screen (ui/Boot.kt: RingLogo + EMBER//OS), drawn at the R1's
# 480×640; the launcher lays out a 360×480 canvas, so 1 dp there is 4/3 px here.
BG = (5, 4, 3)            # Void
SIGNAL = (255, 90, 31)    # Signal
BONE = (243, 233, 223)    # Bone
ASH = (160, 122, 102)     # Ash
EMBER = (42, 24, 16)      # Ember
DP = 4 / 3
SS = 3                    # supersampling for smooth rings
FONT = Path(__file__).with_name("fonts") / "Tektur-ExtraBold.ttf"


def font(size_px):
    return ImageFont.truetype(str(FONT), int(round(size_px)))


def mix(c, a):
    return tuple(int(BG[i] + (c[i] - BG[i]) * a) for i in range(3))


# Rings as in RingLogo: radius, width, dash pattern (dp), alpha. Dashes start at 3 o'clock, clockwise (as Android).
RINGS = [(80, 2, [120, 18, 6, 18], 1.0), (64, 8, [4, 6], .45), (48, 3, [70, 232], 1.0)]
# One loop of the boot animation: 7.2 s at 25 fps; turns per loop (outer, middle backwards, inner).
LOOP, FPS, TURNS = 180, 25, (1, -2, 3)


def rings_layer(cx, cy, angles, alpha=1.0, scale=1.0):
    """The three dashed rings, rotated by [angles] (degrees), on a transparent RGBA layer (downsampled)."""
    big = Image.new("RGBA", (W * SS, H * SS), (0, 0, 0, 0))
    d = ImageDraw.Draw(big)
    for (r_dp, w_dp, dash, a), rot in zip(RINGS, angles):
        r = r_dp * DP * scale * SS
        w = max(1, int(round(w_dp * DP * scale * SS)))
        circ = 2 * math.pi * r
        pat = [x * DP * scale * SS for x in dash]
        col = mix(SIGNAL, a * alpha) + (255,)
        s, k = 0.0, 0
        box = (cx * SS - r, cy * SS - r, cx * SS + r, cy * SS + r)
        while s < circ:
            seg = min(pat[k % len(pat)], circ - s)
            if k % 2 == 0:
                a0 = s / r * 180 / math.pi + rot
                a1 = (s + seg) / r * 180 / math.pi + rot
                d.arc(box, a0, a1, fill=col, width=w)
            s += seg
            k += 1
    return big.resize((W, H), Image.LANCZOS)


def logo(img, cy, angles=(0, 0, 0), alpha=1.0, glitch=0):
    """RingLogo with «R1», then EMBER//OS 22 dp below — the launcher's boot screen without the log."""
    cx = W // 2
    layer = rings_layer(cx, cy, angles, alpha)
    img.paste(layer, (0, 0), layer)
    d = ImageDraw.Draw(img)
    d.text((cx, cy), "R1", font=font(40 * DP), fill=mix(BONE, alpha), anchor="mm")
    word(d, cx, cy + (90 + 22 + 20) * DP, alpha, glitch)


def word(d, cx, cy, alpha=1.0, glitch=0, size_dp=30):
    """EMBER//OS, letter-spaced .18 em; [glitch] 1/2 — the launcher's two glitch frames (a shifted fringe)."""
    f = font(size_dp * DP)
    text = "EMBER//OS"
    sp = .18 * size_dp * DP
    widths = [d.textlength(ch, font=f) for ch in text]
    total = sum(widths) + sp * (len(text) - 1)
    def draw(x0, col):
        x = x0
        for ch, w in zip(text, widths):
            d.text((x, cy), ch, font=f, fill=col, anchor="lm")
            x += w + sp
    x0 = cx - total / 2
    if glitch == 1:
        draw(x0 - 2 * DP + 2 * DP, mix(BONE, alpha)); x0 -= 2 * DP
    elif glitch == 2:
        draw(x0 + 3 * DP - 3 * DP, mix(SIGNAL, alpha * .7)); x0 += 3 * DP
    draw(x0, mix(SIGNAL, alpha))


LOGO_Y = 212  # where the launcher draws it (rings centre), so the handover does not jump


def boot_logo():
    img = Image.new("RGB", (W, H), BG)
    logo(img, LOGO_Y)
    return img


def ring(level, label=None, low=False):
    """Off-mode charging: a ring of 60 ticks that light up with the battery (as «Фокус»), the bolt, EMBER//OS small."""
    img = Image.new("RGB", (W, H), BG)
    big = Image.new("RGB", (W * SS, H * SS), BG)
    d = ImageDraw.Draw(big)
    cx, cy, r = W // 2 * SS, 280 * SS, 130 * SS
    lit = math.ceil(level * 60)
    for i in range(60):
        a = math.radians(i * 6 - 90)
        r0 = r - (14 if i % 5 == 0 else 10) * SS
        col = (SIGNAL if not low else SIGNAL) if i < lit else EMBER
        d.line((cx + r0 * math.cos(a), cy + r0 * math.sin(a), cx + r * math.cos(a), cy + r * math.sin(a)),
               fill=col, width=(4 if i % 5 == 0 else 3) * SS)
    s = SS
    bolt = [(cx + 8 * s, cy - 46 * s), (cx - 26 * s, cy + 8 * s), (cx - 2 * s, cy + 8 * s), (cx - 10 * s, cy + 46 * s),
            (cx + 26 * s, cy - 8 * s), (cx + 2 * s, cy - 8 * s)]
    d.polygon(bolt, fill=SIGNAL if low else BONE)
    img = big.resize((W, H), Image.LANCZOS)
    d = ImageDraw.Draw(img)
    if label:
        d.text((W // 2, 280 + 130 + 50), label, font=font(32), fill=BONE, anchor="mm")
    word(d, W // 2, H - 70, alpha=.55, size_dp=16)
    return img


def to_bgra(img):
    r, g, b = img.split()
    a = Image.new("L", img.size, 255)
    return Image.merge("RGBA", (b, g, r, a)).tobytes()


def build_logo(stock: bytes):
    size = struct.unpack_from("<I", stock, 4)[0]
    body = stock[512:512 + size]
    count, total = struct.unpack_from("<II", body, 0)
    offs = struct.unpack_from("<%dI" % count, body, 8)
    images = []
    for i, o in enumerate(offs):
        end = offs[i + 1] if i + 1 < count else total
        images.append(zlib.decompress(body[o:end]))
    # Rabbit art → ours. Indexes from the stock layout (see preview of the dump):
    #   0, 37: «rabbit» boot logo; 2, 15-35, 38-42: rabbit-in-wheel charging frames; 43: «100%» full.
    # Kept: 1 and 44-48 (MTK battery art, unused), 3 (charger error), digits, % and bars.
    repl = {0: boot_logo(), 37: boot_logo(), 43: ring(1.0, "100%")}
    frames = [2] + list(range(15, 36)) + list(range(38, 43))
    for k, idx in enumerate(frames):
        repl[idx] = ring((k + 1) / len(frames), low=idx in (2, 38, 39, 40, 41, 42) and False)
    for idx, img in repl.items():
        assert len(images[idx]) == W * H * 4, idx
        images[idx] = to_bgra(img)
    blobs = [zlib.compress(x, 9) for x in images]
    table = 8 + 4 * count
    offsets, pos = [], table
    for bl in blobs:
        offsets.append(pos); pos += len(bl)
    newbody = struct.pack("<II", count, pos) + struct.pack("<%dI" % count, *offsets) + b"".join(blobs)
    header = bytearray(stock[:512])
    struct.pack_into("<I", header, 4, len(newbody))
    out = bytes(header) + newbody
    assert len(out) <= len(stock), "does not fit the logo partition"
    return out + b"\0" * (len(stock) - len(out)), repl


def png(img):
    b = BytesIO(); img.save(b, "PNG", optimize=True); return b.getvalue()


def animations():
    """Boot: the logo fades in, then the rings turn (one seamless 7.2 s loop) until Android is up. Shutdown: fades out."""
    boot, shut = BytesIO(), BytesIO()
    def frame(k, alpha=1.0, glitch=0):
        img = Image.new("RGB", (W, H), BG)
        angles = tuple(360 * t * k / LOOP for t in TURNS)
        logo(img, LOGO_Y, angles, alpha, glitch)
        return img
    with zipfile.ZipFile(boot, "w", zipfile.ZIP_STORED) as z:
        z.writestr("desc.txt", f"{W} {H} {FPS}\np 1 0 part0\np 0 0 part1\n")
        for k in range(15):  # fade in
            e = (k + 1) / 15
            z.writestr(f"part0/{k:03d}.png", png(frame(0, 1 - (1 - e) ** 3)))
        for k in range(LOOP):  # the launcher's glitch: two short frames every 4 s
            g = 2 if k in (93, 94) else 1 if k == 95 else 0
            z.writestr(f"part1/{k:03d}.png", png(frame(k, 1.0, g)))
    with zipfile.ZipFile(shut, "w", zipfile.ZIP_STORED) as z:
        z.writestr("desc.txt", f"{W} {H} {FPS}\np 1 0 part1\n")
        for k in range(25):  # fade out
            z.writestr(f"part1/{k:03d}.png", png(frame(k, 1 - k / 24)))
    return boot.getvalue(), shut.getvalue()


def main():
    out = Path(sys.argv[-1])
    out.mkdir(parents=True, exist_ok=True)
    boot, shut = animations()
    (out / "bootanimation.zip").write_bytes(boot)
    (out / "shutdownanimation.zip").write_bytes(shut)
    if len(sys.argv) < 3:  # no stock logo partition: the animations only
        print("ok", out)
        return
    logo, repl = build_logo(Path(sys.argv[1]).read_bytes())
    (out / "logo.bin").write_bytes(logo)
    picks = [repl[0], repl[2], repl[25], repl[43]]
    sheet = Image.new("RGB", (W * 4 + 30, H + 20), (60, 60, 60))
    for i, im in enumerate(picks):
        sheet.paste(im, (10 + i * (W + 3), 10))
    sheet.resize((sheet.width // 2, sheet.height // 2)).save(out / "preview.png")
    print("ok", out)


if __name__ == "__main__":
    main()
