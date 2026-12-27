"""Draws the Android TV home-screen banner (320 x 180 at xhdpi) from the app icon's shapes.

Run:  python tools/make_tv_banner.py   (needs Pillow: pip install pillow)
Writes app/src/main/res/drawable-xhdpi/tv_banner.png
"""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "app/src/main/res/drawable-xhdpi/tv_banner.png"
W, H, S = 320, 180, 4                       # draw 4x larger, then shrink for smooth edges
BG = (22, 24, 34)                           # #161822, same as the icon background
TOP, BOTTOM = (255, 90, 60), (214, 31, 58)  # shield gradient, as in ic_launcher_foreground.xml


def bezier(p0, p1, p2, p3, steps=24):
    pts = []
    for i in range(steps + 1):
        t = i / steps
        u = 1 - t
        pts.append((u**3 * p0[0] + 3 * u * u * t * p1[0] + 3 * u * t * t * p2[0] + t**3 * p3[0],
                    u**3 * p0[1] + 3 * u * u * t * p1[1] + 3 * u * t * t * p2[1] + t**3 * p3[1]))
    return pts


def shield(scale, ox, oy):
    """The icon's shield path (108-unit canvas), as a polygon."""
    p = lambda x, y: (ox + x * scale, oy + y * scale)
    pts = [p(54, 25), p(79, 33.5), p(79, 51)]
    pts += bezier(p(79, 51), p(79, 66.5), p(68.5, 78.5), p(54, 84))
    pts += bezier(p(54, 84), p(39.5, 78.5), p(29, 66.5), p(29, 51))
    pts += [p(29, 33.5)]
    return pts


def main():
    img = Image.new("RGB", (W * S, H * S), BG)

    # Icon on the left: shield (vertical gradient) with a white play triangle
    scale = 1.8 * S
    ox = 16 * S - 29 * scale                        # shield's left edge 22px from the banner's
    oy = (H * S - 59 * scale) / 2 - 25 * scale      # centred vertically
    mask = Image.new("L", img.size, 0)
    ImageDraw.Draw(mask).polygon(shield(scale, ox, oy), fill=255)
    grad = Image.new("RGB", img.size)
    gd = ImageDraw.Draw(grad)
    y0, y1 = oy + 25 * scale, oy + 84 * scale
    for y in range(img.size[1]):
        t = min(max((y - y0) / (y1 - y0), 0), 1)
        gd.line([(0, y), (img.size[0], y)],
                fill=tuple(int(TOP[i] + (BOTTOM[i] - TOP[i]) * t) for i in range(3)))
    img.paste(grad, (0, 0), mask)
    d = ImageDraw.Draw(img)
    tri = [(ox + 48.5 * scale, oy + 40.8 * scale), (ox + 66.6 * scale, oy + 51.4 * scale),
           (ox + 48.5 * scale, oy + 62 * scale)]
    d.polygon(tri, fill=(255, 255, 255))

    # Name on the right of the icon
    font = ImageFont.truetype("C:/Windows/Fonts/segoeuib.ttf", 34 * S)
    text = "Streamline"
    box = d.textbbox((0, 0), text, font=font)
    tx = ox + 79 * scale + 12 * S
    ty = (H * S - (box[3] - box[1])) / 2 - box[1]
    d.text((tx, ty), text, font=font, fill=(255, 255, 255))

    OUT.parent.mkdir(parents=True, exist_ok=True)
    img.resize((W, H), Image.LANCZOS).save(OUT)
    print("wrote", OUT)


if __name__ == "__main__":
    main()
