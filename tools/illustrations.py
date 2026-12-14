"""Writes the app's small illustrations as Android vector drawables (day and night).

Run: python3 tools/illustrations.py   (from the repository root)
Shapes are kept simple so the drawables stay tiny and draw crisply at any size.
"""
import os

DAY = dict(back="#E2F2EF", back2="#CFE9E4", page="#FFFFFF", edge="#C9D6D4", line="#C2D0CE",
           teal="#1E8C7E", dark="#17393A", warm="#F2B544", ink="#2D58A8", screen="#0E1A1B", shadow="#1A17393A")
NIGHT = dict(back="#203836", back2="#264541", page="#F3F6F6", edge="#8FA3A0", line="#B7C6C4",
             teal="#3DB5A4", dark="#2F5556", warm="#F2B544", ink="#3C6CC4", screen="#081112", shadow="#33000000")
W, H = 240, 180


def rr(x, y, w, h, r):
    return (f"M{x+r},{y}h{w-2*r}a{r},{r} 0 0 1 {r},{r}v{h-2*r}a{r},{r} 0 0 1 -{r},{r}"
            f"h-{w-2*r}a{r},{r} 0 0 1 -{r},-{r}v-{h-2*r}a{r},{r} 0 0 1 {r},-{r}z")


def circle(cx, cy, r):
    return f"M{cx-r},{cy}a{r},{r} 0 1 0 {2*r},0a{r},{r} 0 1 0 -{2*r},0z"


def fill(d, c):
    return f'    <path android:fillColor="{c}" android:pathData="{d}"/>'


def stroke(d, c, w, cap="round"):
    return (f'    <path android:strokeColor="{c}" android:strokeWidth="{w}" android:strokeLineCap="{cap}" '
            f'android:strokeLineJoin="round" android:pathData="{d}"/>')


def page(p, x, y, w, h, lines=4):
    out = [fill(rr(x + 3, y + 4, w, h, 6), p["shadow"]), fill(rr(x, y, w, h, 6), p["page"]),
           stroke(rr(x, y, w, h, 6), p["edge"], 1.5)]
    for i in range(lines):
        lw = w - 24 if i % 3 != 2 else (w - 24) * 0.6
        out.append(stroke(f"M{x+12},{y+16+i*12}h{lw:.0f}", p["line"], 4))
    return out


def corners(p, x, y, w, h, s=14, c=None):
    c = c or p["teal"]
    d = (f"M{x},{y+s}V{y}H{x+s}M{x+w-s},{y}H{x+w}V{y+s}"
         f"M{x+w},{y+h-s}V{y+h}H{x+w-s}M{x+s},{y+h}H{x}V{y+h-s}")
    return [stroke(d, c, 5)]


def sparkle(p, cx, cy, r, c=None):
    c = c or p["warm"]
    d = f"M{cx},{cy-r}Q{cx+r*0.2},{cy-r*0.2} {cx+r},{cy}Q{cx+r*0.2},{cy+r*0.2} {cx},{cy+r}Q{cx-r*0.2},{cy+r*0.2} {cx-r},{cy}Q{cx-r*0.2},{cy-r*0.2} {cx},{cy-r}z"
    return [fill(d, c)]


def backdrop(p):
    return [fill(circle(120, 92, 78), p["back"]), fill(circle(178, 40, 14), p["back2"]), fill(circle(52, 150, 9), p["back2"])]


def empty(p):
    out = backdrop(p)
    out += [f'  <group android:rotation="-8" android:pivotX="100" android:pivotY="96">'] + page(p, 66, 40, 76, 100, 3) + ['  </group>']
    out += page(p, 96, 44, 76, 100, 5)
    out += corners(p, 86, 34, 96, 120)
    out += sparkle(p, 190, 70, 9) + sparkle(p, 58, 52, 6)
    return out


def scan(p):
    out = backdrop(p)
    out += [fill(rr(78, 18, 84, 150, 14), p["dark"]), fill(rr(84, 30, 72, 124, 6), p["screen"])]
    out += page(p, 94, 44, 52, 72, 4)
    out += corners(p, 89, 39, 62, 82, 10)
    out += [fill(rr(88, 86, 64, 4, 2), p["teal"]), fill(rr(88, 80, 64, 16, 6), "#331E8C7E")]
    out += [fill(circle(120, 140, 7), p["page"]), stroke(circle(120, 140, 7), p["teal"], 2)]
    out += sparkle(p, 182, 64, 9) + sparkle(p, 56, 112, 6)
    return out


def arrange(p):
    out = backdrop(p)
    for (x, y) in [(64, 40), (128, 40), (64, 104)]:
        out += page(p, x, y, 44, 56, 3)
    out += [fill(rr(132, 110, 44, 56, 6), p["shadow"])]
    out += page(p, 124, 98, 44, 56, 3)
    out += corners(p, 119, 93, 54, 66, 9)
    out += [stroke("M178,64C198,74 198,96 184,108", p["teal"], 4), fill("M176,102l12,10l2,-14z", p["teal"])]
    return out


def sign(p):
    out = backdrop(p)
    x, y, w, h = 70, 26, 100, 132
    out += [fill(rr(x + 3, y + 4, w, h, 6), p["shadow"]), fill(rr(x, y, w, h, 6), p["page"]), stroke(rr(x, y, w, h, 6), p["edge"], 1.5)]
    for i in range(3):
        out.append(stroke(f"M{x+12},{y+18+i*12}h{76 if i != 2 else 46}", p["line"], 4))
    out.append(stroke(rr(x + 12, y + 58, 76, 18, 4), p["teal"], 2))
    out.append(stroke(f"M{x+18},{y+67}h30", p["ink"], 3))
    out.append(stroke(f"M{x+12},{y+116}h76", p["line"], 2))
    out.append(stroke(f"M{x+16},{y+110}c6,-18 12,-18 10,0s6,-16 12,-6s4,8 10,-4s8,-4 12,2s6,0 14,-6", p["ink"], 3))
    out += [f'  <group android:rotation="35" android:pivotX="178" android:pivotY="108">',
            fill(rr(172, 52, 12, 56, 4), p["dark"]), fill(rr(172, 52, 12, 12, 4), p["teal"]),
            fill("M172,106h12l-6,14z", p["warm"]), '  </group>']
    out += sparkle(p, 58, 60, 7)
    return out


def private(p):
    out = backdrop(p)
    out.append(fill("M120,24L170,42V88C170,122 148,146 120,158C92,146 70,122 70,88V42Z", p["teal"]))
    out.append(fill("M120,36L160,50V88C160,116 143,136 120,146Z", "#22FFFFFF"))
    out.append(fill(rr(102, 86, 36, 30, 5), p["page"]))
    out.append(stroke("M108,86v-8a12,12 0 0 1 24,0v8", p["page"], 5))
    out.append(fill(circle(120, 99, 4), p["teal"]) )
    out.append(fill(rr(118, 100, 4, 9, 2), p["teal"]))
    out.append(stroke("M184,118a10,10 0 0 1 2,-20a13,13 0 0 1 24,4a8,8 0 0 1 0,16z", p["edge"], 3))
    out.append(stroke("M182,92l32,34", p["warm"], 4))
    out += sparkle(p, 56, 54, 7)
    return out


def text(p):
    """A scanned page whose words light up, with a magnifier: searchable text."""
    out = backdrop(p)
    out += page(p, 76, 30, 80, 108, 0)
    for i, (lw, hit) in enumerate(((52, False), (40, True), (56, False), (34, False), (48, True), (28, False))):
        y = 46 + i * 14
        if hit:
            out.append(fill(rr(84, y - 6, lw + 8, 12, 4), "#552EB0A0"))
        out.append(stroke(f"M88,{y}h{lw}", p["ink"] if hit else p["line"], 4))
    out.append(fill(circle(160, 112, 22), "#22FFFFFF"))
    out.append(stroke(circle(160, 112, 22), p["teal"], 6))
    out.append(stroke("M176,128l18,18", p["dark"], 9))
    out.append(stroke("M150,112h20", p["teal"], 4))
    out += sparkle(p, 58, 58, 7) + sparkle(p, 190, 62, 9)
    return out


def keep(p):
    """A folder on the phone holding a copy of each document."""
    out = backdrop(p)
    out.append(fill("M66,62a8,8 0 0 1 8,-8h30l10,10h52a8,8 0 0 1 8,8v66a8,8 0 0 1 -8,8h-92a8,8 0 0 1 -8,-8z", p["dark"]))
    out += page(p, 84, 40, 52, 66, 3)
    out += page(p, 104, 48, 52, 66, 3)
    out.append(fill("M66,82a8,8 0 0 1 8,-8h92a8,8 0 0 1 8,8v56a8,8 0 0 1 -8,8h-92a8,8 0 0 1 -8,-8z", p["teal"]))
    out.append(fill(circle(172, 128, 18), p["page"]))
    out.append(stroke("M163,128l6,6l12,-13", p["teal"], 5))
    out += sparkle(p, 56, 54, 7) + sparkle(p, 190, 70, 8)
    return out


def write(path, parts):
    head = ['<?xml version="1.0" encoding="utf-8"?>',
            '<!-- Made by tools/illustrations.py. Edit that script, not this file. -->',
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
            f'    android:width="{W}dp" android:height="{H}dp"',
            f'    android:viewportWidth="{W}" android:viewportHeight="{H}">']
    with open(path, "w") as f:
        f.write("\n".join(head + parts + ["</vector>"]) + "\n")


if __name__ == "__main__":
    for folder, pal in (("drawable", DAY), ("drawable-night", NIGHT)):
        d = os.path.join("app", "src", "main", "res", folder)
        os.makedirs(d, exist_ok=True)
        for name, fn in (("ill_empty", empty), ("ill_scan", scan), ("ill_arrange", arrange),
                         ("ill_sign", sign), ("ill_private", private),
                         ("ill_text", text), ("ill_keep", keep)):
            write(os.path.join(d, name + ".xml"), fn(pal))
    print("written")
