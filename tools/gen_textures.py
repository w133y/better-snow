# Generates the mod's snow masks at 16, 32 and 64 pixels. Run: python tools/gen_textures.py
#
# The masks give shape and light shading only; in game every snow mask is coloured by the
# snow texture of the active resource pack, at the pack's resolution (see SnowTextures). Shapes
# are laid out in 16-pixel units and drawn at the full resolution, so a 32 or 64 pixel pack
# gets the same clumps and fringes with edges as fine as its own pixels. At 16 pixels the
# output is exactly what the mod shipped before (same random draws in the same order).
import math
import random
from PIL import Image

ROOT = "src/main/resources/assets/bettersnow/textures/snowmask/"
SIZES = (16, 32, 64)

# Palette in the spirit of vanilla snow, extended for a lit lip, shaded underside and ice drips.
LIP = (255, 255, 255)
BODY = ((0xf0, 0xfd, 0xfd), (0xf7, 0xfe, 0xfe), (0xff, 0xff, 0xff), (0xf3, 0xfb, 0xfd))
SHADE1 = (0xe2, 0xf2, 0xf6)
SHADE2 = (0xc9, 0xe4, 0xea)
TIP = (0xb2, 0xd5, 0xd9)
ICE = ((0xd4, 0xec, 0xf6), (0xb9, 0xdc, 0xee), (0x9f, 0xcb, 0xe4))
EDGE_LEN = 4  # every variant hangs exactly this far at both ends, so variants tile seamlessly


def out(size):
    return ROOT if size == 16 else ROOT + f"{size}/"


def fringe(seed, size):
    """Overhanging snow seen from the side: rounded lobes, lit lip, blue shade, a few ice drips."""
    s = size // 16
    rnd = random.Random(seed)
    lobes = []
    for _ in range(rnd.randint(3, 4)):
        lobes.append((rnd.uniform(1.5, 14.5), rnd.uniform(2.5, 5.0), rnd.uniform(1.2, 3.0)))
    lengths = []
    for u in range(size):
        p = 3.6
        for c, w, d in lobes:
            t = ((u + 0.5) / s - c) / w
            if abs(t) < 1:
                p += d * math.cos(t * math.pi / 2) ** 2
        lengths.append(max(3 * s, min(7 * s, round(p * s))))
    for u in range(s):
        lengths[u] = lengths[size - 1 - u] = EDGE_LEN * s
        lengths[s + u] = max(3 * s, min(5 * s, lengths[s + u]))
        lengths[size - 2 * s + u] = max(3 * s, min(5 * s, lengths[size - 2 * s + u]))
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    tone = {}  # larger sizes: one random tone per 16-unit cell, so the shading is not pixel dust

    def pick(key, draw):
        if s == 1:
            return draw()
        if key not in tone:
            tone[key] = draw()
        return tone[key]

    for u in range(size):
        n = lengths[u]
        for v in range(n):
            k = n - 1 - v  # distance from the tip
            if v < s:
                c = pick(("lip", u // s), lambda: LIP if rnd.random() < 0.75 else BODY[1])
            elif k < s:
                c = TIP
            elif k < 2 * s and n >= 4 * s:
                c = SHADE2
            elif 2 * s <= k < 3 * s:
                c = pick(("shade", u // s), lambda: SHADE1 if rnd.random() < 0.6 else BODY[0])
            else:
                c = pick(("body", u // s, v // s), lambda: rnd.choice(BODY))
            img.putpixel((u, v), c + (255,))
    # Meltwater drips refrozen into tiny icicles, hanging from the deepest lobes.
    cand = sorted(range(3, 13), key=lambda u: -lengths[u * s])[:4]
    for u in rnd.sample(cand, rnd.choice((0, 1, 1, 2))):
        width = max(1, s // 2)
        x0 = u * s + (s - width) // 2
        for i in range(rnd.randint(2, 4) * s):
            for x in range(x0, x0 + width):
                n = lengths[x]
                if n + i < size:
                    img.putpixel((x, n + i), ICE[min(i // s, 2)] + (255,))
    return img


def frost(size):
    """Frost in 4 growth stages; each stage keeps every crystal of the one before and adds more."""
    s = size // 16
    px = max(1, s // 2)  # crystal pixel: 64-pixel packs get 32-pixel-sized crystals, not dust
    cells = size // px
    rnd = random.Random(7)
    crystal = ((242, 248, 255), (214, 232, 250))
    crystals = []
    for _ in range(14 * (cells // 16) ** 2):
        x, y = rnd.randrange(cells), rnd.randrange(cells)
        shape = rnd.choice(("cross", "diag", "dot", "dash"))
        arms = {"cross": ((1, 0), (-1, 0), (0, 1), (0, -1)), "diag": ((1, 1), (-1, -1)),
                "dot": (), "dash": ((1, 0),)}[shape]
        crystals.append((x, y, arms))
    stages = []
    for stage in range(4):
        img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        def dot(x, y, c):
            for i in range(px):
                for j in range(px):
                    img.putpixel(((x % cells) * px + i, (y % cells) * px + j), c + (255,))

        for x, y, arms in crystals[: round(len(crystals) * (stage + 1) / 4)]:
            dot(x, y, crystal[0])
            for dx, dy in arms:
                dot(x + dx, y + dy, crystal[1])
        stages.append(img)
    return stages


# Icicles: flat cross-sprites. Blue ice palette, lit left edge, shaded right edge, a bright
# core streak, tapering to a tip. They keep these colours in game (only the size follows the pack).
ICE_PAL = [(116, 145, 227), (124, 165, 244), (133, 173, 248), (146, 185, 254), (161, 195, 255),
           (188, 212, 255), (216, 230, 255), (252, 253, 255)]


def icicle_sprite(seed, size):
    s = size // 16
    rnd = random.Random(seed)
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    count = rnd.choice((1, 2, 2, 3))
    slots = {1: [8], 2: [5, 11], 3: [3, 8, 13]}[count]
    main = rnd.randrange(count)
    for i, base in enumerate(slots):
        cx = (base + rnd.choice((-1, 0, 0, 1)) + 0.5) * s
        length = (rnd.randint(13, 16) if i == main else rnd.randint(6, 12)) * s
        width = (rnd.randint(5, 7) if i == main else rnd.randint(4, 5)) * s
        for v in range(length):
            t = v / max(1, length - 1)
            half = max(0.5, width / 2 * (1 - t) ** 0.75)
            x0, x1 = int(round(cx - half)), int(round(cx + half)) - 1
            x1 = max(x0, x1)
            for u in range(max(0, x0), min(size - 1, x1) + 1):
                rel = (u - x0) / max(1, x1 - x0)
                # Mass is mid blue; lit left edge, darker right edge, deeper blue near the tip.
                k = 4 + (2 if rel < 0.25 else 0) - (2 if rel > 0.75 else 0) - int(t * 1.6)
                k += rnd.choice((0, 0, 0, 1, -1))
                if x0 + s <= u < x0 + 2 * s and x1 - x0 >= 2 * s and v < length * 0.7:
                    k = 7  # bright highlight streak
                img.putpixel((u, v), ICE_PAL[max(0, min(7, k))] + (255,))
    # Frozen sheet along the top edge where the icicles hang from.
    for u in range(size):
        if not img.getpixel((u, 0))[3] and rnd.random() < 0.7:
            for v in range(s):
                img.putpixel((u, v), ICE_PAL[rnd.choice((4, 5, 6))] + (255,))
    return img


def leaves_snow(seed, size):
    """Snow clumps caught on foliage: dense at the top, thinning to nothing about 2/3 down."""
    s = size // 16
    rnd = random.Random(seed)
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    # Smooth random field (in 16-pixel units) so snow forms clumps rather than single pixels.
    grid = [[rnd.random() for _ in range(18)] for _ in range(18)]
    field = [[sum(grid[v + dy][u + dx] for dy in range(3) for dx in range(3)) / 9.0 for u in range(16)] for v in range(16)]

    def smooth(v, u):
        # Bilinear between the 16-unit field values (exact at 16 pixels).
        fv, fu = max(0.0, min(15.0, (v + 0.5) / s - 0.5)), max(0.0, min(15.0, (u + 0.5) / s - 0.5))
        v0, u0 = min(14, int(fv)), min(14, int(fu))
        tv, tu = fv - v0, fu - u0
        a = field[v0][u0] + (field[v0][u0 + 1] - field[v0][u0]) * tu
        b = field[v0 + 1][u0] + (field[v0 + 1][u0 + 1] - field[v0 + 1][u0]) * tu
        return a + (b - a) * tv

    if s == 1:
        for v in range(size):
            for u in range(size):
                limit = 0.95 if v < 2 else max(0.0, 0.95 - (v - 1) * 0.07)
                if field[v][u] + rnd.uniform(-0.15, 0.15) < limit * 0.72:
                    c = rnd.choice(BODY) if v < 3 or rnd.random() < 0.7 else SHADE1
                    img.putpixel((u, v), c + (255,))
    else:
        # The same clumps as at 16 pixels (jitter per 16-unit cell, blended), with fine edges
        # and one tone per 16-unit cell.
        jit = [[rnd.uniform(-0.15, 0.15) for _ in range(16)] for _ in range(16)]
        tones = [[rnd.choice(BODY) if v < 3 or rnd.random() < 0.7 else SHADE1 for _ in range(16)] for v in range(16)]
        field = [[field[v][u] + jit[v][u] for u in range(16)] for v in range(16)]
        for v in range(size):
            for u in range(size):
                row = (v + 0.5) / s - 0.5
                limit = 0.95 if row < 2 else max(0.0, 0.95 - (row - 1) * 0.07)
                if smooth(v, u) + rnd.uniform(-0.03, 0.03) < limit * 0.72:
                    img.putpixel((u, v), tones[v // s][u // s] + (255,))
    # Shade the underside of each clump.
    for v in range(size - 1, 0, -1):
        for u in range(size):
            if img.getpixel((u, v))[3] and v > s and any(not img.getpixel((u, min(size - 1, v + d)))[3] for d in range(1, s + 1)):
                img.putpixel((u, v), SHADE2 + (255,))
    for u in range(size):  # top row always covered so it meets the snow above
        c = rnd.choice(BODY)
        for v in range(s):
            img.putpixel((u, v), c + (255,))
    return img


# Footprints: a pressed-in print is shadowed snow, darker blue-grey with a deeper core. They
# are stamps of pixel art: larger packs just scale them (SnowTextures falls back to 16 pixels).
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


if __name__ == "__main__":
    import os
    import sys
    root = sys.argv[1] if len(sys.argv) > 1 else None
    for size in SIZES:
        d = (root + f"/{size}/") if root else out(size)
        os.makedirs(d, exist_ok=True)
        for i in range(4):
            fringe(4242 + i * 101, size).save(d + f"snow_fringe_{i}.png")
        for stage, img in enumerate(frost(size)):
            img.save(d + f"frost_{stage}.png")
        for i in range(4):
            icicle_sprite(2600 + i * 77, size).save(d + f"icicle_{i}.png")
        for i in range(2):
            leaves_snow(900 + i * 31, size).save(d + f"leaves_snow_{i}.png")
        if size == 16:
            # Boot sole (toe up), heel apart, a little rim of pushed-up snow.
            stamp([" +++ ", "+###+", "#@@@#", "#@@@#", "#@@@#", "+###+", " +#+ ", "     ",
                   " +++ ", "+#@#+", "+###+", " +++ "]).save(d + "footprint_boot.png")
            # Animal paw: four toes and a pad.
            stamp([" # # ", "#   #", "     ", " ### ", "#@@@#", " ### "]).save(d + "footprint_paw.png")
    print("ok")
