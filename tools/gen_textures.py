# Generates the mod's block textures. Run: python tools/gen_textures.py
import random
from PIL import Image

OUT = "src/main/resources/assets/bettersnow/textures/block/"
snow = Image.open("tools/vanilla/snow.png").convert("RGBA")
ice = Image.open("tools/vanilla/ice.png").convert("RGBA")
TIP = (196, 218, 246)


def blend(c, t, k):
    return tuple(int(c[i] * (1 - k) + t[i] * k) for i in range(3))


import math

# Palette in the spirit of vanilla snow, extended for a lit lip, shaded underside and ice drips.
LIP = (255, 255, 255)
BODY = ((0xf0, 0xfd, 0xfd), (0xf7, 0xfe, 0xfe), (0xff, 0xff, 0xff), (0xf3, 0xfb, 0xfd))
SHADE1 = (0xe2, 0xf2, 0xf6)
SHADE2 = (0xc9, 0xe4, 0xea)
TIP = (0xb2, 0xd5, 0xd9)
ICE = ((0xd4, 0xec, 0xf6), (0xb9, 0xdc, 0xee), (0x9f, 0xcb, 0xe4))
EDGE_LEN = 4  # every variant hangs exactly this far at u=0 and u=15, so variants tile seamlessly


def fringe(seed):
    """Overhanging snow seen from the side: rounded lobes, lit lip, blue shade, a few ice drips."""
    rnd = random.Random(seed)
    prof = [3.6] * 16
    for _ in range(rnd.randint(3, 4)):
        c = rnd.uniform(1.5, 14.5)
        w = rnd.uniform(2.5, 5.0)
        d = rnd.uniform(1.2, 3.0)
        for u in range(16):
            t = (u + 0.5 - c) / w
            if abs(t) < 1:
                prof[u] += d * math.cos(t * math.pi / 2) ** 2
    lengths = [max(3, min(7, round(p))) for p in prof]
    lengths[0] = lengths[15] = EDGE_LEN
    lengths[1] = max(3, min(5, lengths[1]))
    lengths[14] = max(3, min(5, lengths[14]))
    img = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    for u in range(16):
        n = lengths[u]
        for v in range(n):
            k = n - 1 - v  # distance from the tip
            if v == 0:
                c = LIP if rnd.random() < 0.75 else BODY[1]
            elif k == 0:
                c = TIP
            elif k == 1 and n >= 4:
                c = SHADE2
            elif k == 2:
                c = SHADE1 if rnd.random() < 0.6 else BODY[0]
            else:
                c = rnd.choice(BODY)
            img.putpixel((u, v), c + (255,))
    # Meltwater drips refrozen into tiny icicles, hanging from the deepest lobes.
    cand = sorted(range(3, 13), key=lambda u: -lengths[u])[:4]
    for u in rnd.sample(cand, rnd.choice((0, 1, 1, 2))):
        n = lengths[u]
        for i in range(rnd.randint(2, 4)):
            if n + i < 16:
                img.putpixel((u, n + i), ICE[min(i, 2)] + (255,))
    return img


for i in range(4):
    fringe(4242 + i * 101).save(OUT + f"snow_fringe_{i}.png")

# Frost in 4 growth stages. Each stage contains every crystal of the stage before plus new
# ones, so frost builds up crystal by crystal instead of popping in.
rnd = random.Random(7)
CRYSTAL = ((242, 248, 255), (214, 232, 250))
crystals = []
for _ in range(14):
    x, y = rnd.randrange(16), rnd.randrange(16)
    shape = rnd.choice(("cross", "diag", "dot", "dash"))
    arms = {"cross": ((1, 0), (-1, 0), (0, 1), (0, -1)), "diag": ((1, 1), (-1, -1)),
            "dot": (), "dash": ((1, 0),)}[shape]
    crystals.append((x, y, arms))
for stage in range(4):
    frost = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    for x, y, arms in crystals[: round(len(crystals) * (stage + 1) / 4)]:
        frost.putpixel((x, y), CRYSTAL[0] + (255,))
        for dx, dy in arms:
            frost.putpixel(((x + dx) % 16, (y + dy) % 16), CRYSTAL[1] + (255,))
    frost.save(OUT + f"frost_{stage}.png")

# Icicles: flat cross-sprites in the 26.4 spirit. Blue ice palette, lit left edge,
# shaded right edge, a bright core streak, tapering to a 1px tip. Shapes are random.
ICE_PAL = [(116, 145, 227), (124, 165, 244), (133, 173, 248), (146, 185, 254), (161, 195, 255),
           (188, 212, 255), (216, 230, 255), (252, 253, 255)]


def icicle_sprite(seed):
    rnd = random.Random(seed)
    img = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    count = rnd.choice((1, 2, 2, 3))
    slots = {1: [8], 2: [5, 11], 3: [3, 8, 13]}[count]
    main = rnd.randrange(count)
    for i, base in enumerate(slots):
        cx = base + rnd.choice((-1, 0, 0, 1)) + 0.5
        length = rnd.randint(13, 16) if i == main else rnd.randint(6, 12)
        width = rnd.randint(5, 7) if i == main else rnd.randint(4, 5)
        for v in range(length):
            t = v / max(1, length - 1)
            half = max(0.5, width / 2 * (1 - t) ** 0.75)
            x0, x1 = int(round(cx - half)), int(round(cx + half)) - 1
            x1 = max(x0, x1)
            for u in range(max(0, x0), min(15, x1) + 1):
                rel = (u - x0) / max(1, x1 - x0)
                # Mass is mid blue; lit left edge, darker right edge, deeper blue near the tip.
                k = 4 + (2 if rel < 0.25 else 0) - (2 if rel > 0.75 else 0) - int(t * 1.6)
                k += rnd.choice((0, 0, 0, 1, -1))
                if u == x0 + 1 and x1 - x0 >= 2 and v < length * 0.7:
                    k = 7  # bright highlight streak
                img.putpixel((u, v), ICE_PAL[max(0, min(7, k))] + (255,))
    # Frozen sheet along the top edge where the icicles hang from.
    for u in range(16):
        if not img.getpixel((u, 0))[3] and rnd.random() < 0.7:
            img.putpixel((u, 0), ICE_PAL[rnd.choice((4, 5, 6))] + (255,))
    return img


for i in range(4):
    icicle_sprite(2600 + i * 77).save(OUT + f"icicle_{i}.png")

# Footprints: a pressed-in print is shadowed snow, darker blue-grey with a deeper core.
DENT = (176, 196, 218)
DEEP = (156, 178, 204)
RIM = (236, 244, 252)


def stamp(rows):
    img = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    oy = (16 - len(rows)) // 2
    for j, row in enumerate(rows):
        ox = (16 - len(row)) // 2
        for i, ch in enumerate(row):
            c = {"#": DENT, "@": DEEP, "+": RIM}.get(ch)
            if c:
                img.putpixel((ox + i, oy + j), c + (255,))
    return img


# Boot sole (toe up), heel apart, a little rim of pushed-up snow.
stamp([
    " +++ ",
    "+###+",
    "#@@@#",
    "#@@@#",
    "#@@@#",
    "+###+",
    " +#+ ",
    "     ",
    " +++ ",
    "+#@#+",
    "+###+",
    " +++ ",
]).save(OUT + "footprint_boot.png")
# Animal paw: four toes and a pad.
stamp([
    " # # ",
    "#   #",
    "     ",
    " ### ",
    "#@@@#",
    " ### ",
]).save(OUT + "footprint_paw.png")
print("ok")


def leaves_snow(seed):
    """Snow clumps caught on foliage: dense at the top, thinning to nothing about 2/3 down."""
    rnd = random.Random(seed)
    img = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    # Smooth random field so snow forms clumps rather than single pixels.
    grid = [[rnd.random() for _ in range(18)] for _ in range(18)]
    for v in range(16):
        for u in range(16):
            n = sum(grid[v + dy][u + dx] for dy in range(3) for dx in range(3)) / 9.0
            limit = 0.95 if v < 2 else max(0.0, 0.95 - (v - 1) * 0.07)
            if n + rnd.uniform(-0.15, 0.15) < limit * 0.72:
                below_free = v == 15
                c = rnd.choice(BODY) if v < 3 or rnd.random() < 0.7 else SHADE1
                img.putpixel((u, v), c + (255,))
    # Shade the underside of each clump.
    for v in range(15, 0, -1):
        for u in range(16):
            if img.getpixel((u, v))[3] and not img.getpixel((u, min(15, v + 1)))[3] and v > 1:
                img.putpixel((u, v), SHADE2 + (255,))
    for u in range(16):  # top row always covered so it meets the snow above
        img.putpixel((u, 0), rnd.choice(BODY) + (255,))
    return img


for i in range(2):
    leaves_snow(900 + i * 31).save(OUT + f"leaves_snow_{i}.png")
print("leaves ok")
