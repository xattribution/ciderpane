"""Draws the icon for both apps: python desktop/icons/draw.py. Needs Pillow, and Edge to turn the vector into pixels."""
import subprocess, sys, tempfile
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[2]
EDGE = "C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe"
TILE = ("#A52A1D", "#7C170F")
CIDER = ("#E0432F", "#A81F16")
GLASS, GLASS_SHADE, FOAM, FOAM_SHADE, SHINE = "#FCEBE7", "#E9BDB4", "#FFFFFF", "#F3D3CC", "#F08877"


def box(x, y, w, h, r):
    return f"M{x + r} {y} H{x + w - r} A{r} {r} 0 0 1 {x + w} {y + r} V{y + h - r} A{r} {r} 0 0 1 {x + w - r} {y + h} H{x + r} A{r} {r} 0 0 1 {x} {y + h - r} V{y + r} A{r} {r} 0 0 1 {x + r} {y} Z"


def dot(x, y, r):
    return f"M{x - r} {y} A{r} {r} 0 1 1 {x + r} {y} A{r} {r} 0 1 1 {x - r} {y} Z"


# On Android's grid of 108, where the middle 66 is always seen.
BODY = box(33, 42, 31, 36, 5)
HANDLE = "M64 48 H68.5 A9.5 9.5 0 0 1 78 57.5 V62.5 A9.5 9.5 0 0 1 68.5 72 H64 V66.4 H68 A4.4 4.4 0 0 0 72.4 62 V58 A4.4 4.4 0 0 0 68 53.6 H64 Z"
PANES = [box(x, y, 10.75, 12, 2.4) for y in (47.5, 62) for x in (36.75, 49.5)]
FOAM_TOP = "M34.5 47.5 A5.6 5.6 0 0 1 31.6 37.4 A6.6 6.6 0 0 1 39.6 31.6 A8.6 8.6 0 0 1 54 30.2 A7 7 0 0 1 64.6 35.6 A5.9 5.9 0 0 1 63 47 A3.2 3.2 0 0 1 58.8 46.4 A4.6 4.6 0 0 1 52 46.6 V52.2 A2.9 2.9 0 0 1 46.2 52.2 V47 A5 5 0 0 1 40 46.6 A5 5 0 0 1 34.5 47.5 Z"

FULL = [
    (HANDLE, GLASS), ("M64 66.4 H68 A4.4 4.4 0 0 0 72.4 62 V60 H78 V62.5 A9.5 9.5 0 0 1 68.5 72 H64 Z", GLASS_SHADE),
    (BODY, GLASS), ("M33 73 H64 A5 5 0 0 1 59 78 H38 A5 5 0 0 1 33 73 Z", GLASS_SHADE),
    *[(p, CIDER) for p in PANES],
    *[(f"M{x} {y + 5.6} L{x + 4.6} {y} H{x + 7} L{x} {y + 8.6} Z", SHINE) for x, y in ((38.2, 63.4), (50.9, 63.4), (50.9, 50.6))],
    (dot(44.6, 70.6, 1), SHINE), (dot(57.4, 71, 1), SHINE), (dot(56.6, 55.6, .8), SHINE), (dot(41.2, 56.4, .8), SHINE),
    ("M34.5 49.4 A5.6 5.6 0 0 1 30.4 43 H66.6 A5.9 5.9 0 0 1 63 48.9 A3.2 3.2 0 0 1 58.8 48.3 A4.6 4.6 0 0 1 53 49 V54 A3.6 3.6 0 0 1 45.4 54 V49 A5 5 0 0 1 40 48.5 A5 5 0 0 1 34.5 49.4 Z", FOAM_SHADE),
    (FOAM_TOP, FOAM),
    ("M41.5 36.6 A6.4 6.4 0 0 1 50.6 34.6 A1 1 0 0 1 49.8 36.5 A4.4 4.4 0 0 0 43.4 37.8 A1 1 0 0 1 41.5 36.6 Z", FOAM_SHADE), (dot(57.6, 39.4, 1.3), FOAM_SHADE), (dot(37.4, 40.4, 1), FOAM_SHADE),
]
# For the smallest sizes, only what still reads: a mug, its handle, its panes.
SMALL_FOAM = "M35 46 A6.5 6.5 0 0 1 34 33.4 A9 9 0 0 1 49 29.6 A8.4 8.4 0 0 1 63.4 33.6 A6.4 6.4 0 0 1 62 46 Z"
SMALL = [(HANDLE, FOAM), (box(33, 42, 31, 36, 4), FOAM), *[(box(x, y, 10, 11.5, 1.2), CIDER[0]) for y in (49, 63) for x in (37, 50)], (SMALL_FOAM, FOAM)]


def svg(shapes, view, tile):
    x, y, size = view
    ramp = lambda name, c: f'<linearGradient id="{name}" x1="0" y1="0" x2="0" y2="1"><stop stop-color="{c[0]}"/><stop offset="1" stop-color="{c[1]}"/></linearGradient>'
    back = f'<rect x="{x + size * .035}" y="{y + size * .035}" width="{size * .93}" height="{size * .93}" rx="{size * .21}" fill="url(#t)"/>' if tile else ""
    body = "".join(f'<path d="{d}" fill="{"url(#c)" if isinstance(c, tuple) else c}"/>' for d, c in shapes)
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{x} {y} {size} {size}" width="1024" height="1024"><defs>{ramp("t", TILE)}{ramp("c", CIDER)}</defs>{back}{body}</svg>'


def pixels(text):
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as folder:
        page, shot = Path(folder, "a.html"), Path(folder, "a.png")
        page.write_text(f'<body style="margin:0">{text}', encoding="utf8")
        subprocess.run([EDGE, "--headless", "--disable-gpu", f"--user-data-dir={folder}/e", "--default-background-color=00000000", "--window-size=1024,1024", f"--screenshot={shot}", page.as_uri()], check=True, capture_output=True, timeout=60)
        return Image.open(shot).convert("RGBA").copy()


def android(shapes):
    out = ['<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt" android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">', '    <group android:translateX=".8" android:translateY="2.6">']
    for d, c in shapes:
        if isinstance(c, tuple):
            top = float(d.split()[1]); bottom = top + 12
            out.append(f'    <path android:pathData="{d}"><aapt:attr name="android:fillColor"><gradient android:type="linear" android:startX="0" android:startY="{top}" android:endX="0" android:endY="{bottom}" android:startColor="{c[0]}" android:endColor="{c[1]}" /></aapt:attr></path>')
        else:
            out.append(f'    <path android:fillColor="{c}" android:pathData="{d}" />')
    return "\n".join(out + ["    </group>", "</vector>", ""])


full, small = pixels(svg(FULL, (20.2, 18.4, 66), True)), pixels(svg(SMALL, (20.6, 19.6, 64), True))
at = lambda s: (full if s >= 40 else small).resize((s, s), Image.LANCZOS)
sizes = [16, 20, 24, 32, 40, 48, 64, 128, 256]
at(256).save(ROOT / "desktop/src/main/resources/icon.png")
at(256).save(ROOT / "desktop/icons/ciderpane.ico", sizes=[(s, s) for s in sizes], append_images=[at(s) for s in sizes[:-1]])
# The side of the installer's last page, at twice its size for sharp screens.
side = Image.new("RGB", (328, 628)); top, end = ([int(c[i:i + 2], 16) for i in (1, 3, 5)] for c in TILE)
for y in range(628): side.paste(tuple(round(a + (b - a) * y / 627) for a, b in zip(top, end)), (0, y, 328, y + 1))
mug = pixels(svg(FULL, (22.7, 22.6, 60), False)).resize((236, 236), Image.LANCZOS)
side.paste(mug, (46, 196), mug); side.save(ROOT / "desktop/icons/setup.bmp")
(ROOT / "desktop/icons/ciderpane.svg").write_text(svg(FULL, (20.2, 18.4, 66), True), encoding="utf8", newline="\n")
res = ROOT / "android/src/main/res/drawable"
(res / "ic_mug.xml").write_text(android(FULL), encoding="utf8", newline="\n")
# One color, for themed icons: the panes are holes.
holes = box(33, 42, 31, 36, 5) + " " + " ".join(box(x, y, 10.75, 12, 2.4) for y in (49.5, 63) for x in (36.75, 49.5))
(res / "ic_mug_plain.xml").write_text(f'''<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
    <group android:translateX=".8" android:translateY="1.8">
    <path android:fillColor="#FFFFFF" android:fillType="evenOdd" android:pathData="{holes}" />
    <path android:fillColor="#FFFFFF" android:pathData="{HANDLE}" />
    <path android:fillColor="#FFFFFF" android:pathData="{SMALL_FOAM}" />
    </group>
</vector>
''', encoding="utf8", newline="\n")
if len(sys.argv) > 1:
    sheet = Image.new("RGB", (1180, 540), "#EDEDED"); sheet.paste("#1C1C1E", (0, 440, 1180, 540))
    big = full.resize((430, 430), Image.LANCZOS); sheet.paste(big, (5, 5), big)
    x = 450
    for s in (256, 128, 64, 48, 40, 32, 24, 20, 16):
        for y in (20, 450) if s <= 64 else (20,): sheet.paste(at(s), (x, y), at(s))
        x += s + 14
    x = 450
    for s in (32, 24, 16): z = at(s).resize((s * 5, s * 5), Image.NEAREST) if s < 32 else at(s).resize((128, 128), Image.NEAREST); sheet.paste(z, (x, 290), z); x += z.width + 14
    sheet.save(sys.argv[1])
# What a TV's home screen shows.
banner = side.crop((0, 0, 1, 628)).resize((640, 360)); banner.paste(mug, (32, 62), mug)
ImageDraw.Draw(banner).text((272, 180), "Ciderpane", font=ImageFont.truetype("seguisb.ttf", 68), fill=FOAM, anchor="lm")
(res.parent / "drawable-xxxhdpi").mkdir(exist_ok=True); banner.save(res.parent / "drawable-xxxhdpi/banner.png", optimize=True)
