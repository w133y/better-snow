# Isometric snow-covered grass block icon. Run: python tools/gen_icon.py
from PIL import Image

W = 112
side = Image.open("tools/vanilla/grass_block_snow.png").convert("RGBA")
fringe = Image.open("src/main/resources/assets/bettersnow/textures/block/snow_fringe_2.png").convert("RGBA")
top = Image.open("tools/vanilla/snow.png").convert("RGBA")
side = Image.alpha_composite(side, fringe)


def big(img, shade):
    img = img.resize((W, W), Image.NEAREST)
    px = img.load()
    for y in range(W):
        for x in range(W):
            r, g, b, a = px[x, y]
            px[x, y] = (int(r * shade), int(g * shade), int(b * shade), a)
    return img


canvas = Image.new("RGBA", (128, 128), (0, 0, 0, 0))
faces = [
    # (texture, shade, inverse affine: output (x, y) -> texture (u, v))
    (big(top, 1.0), lambda x, y: ((x - 64) + 2 * (y - 4), -(x - 64) + 2 * (y - 4))),
    (big(side, 0.82), lambda x, y: (2 * (x - 8), (y - 32 - 0.25 * 2 * (x - 8)) / (60 / W))),
    (big(side, 0.64), lambda x, y: (2 * (x - 64), (y - 60 + 0.25 * 2 * (x - 64)) / (60 / W))),
]
out = canvas.load()
for tex, inv in faces:
    t = tex.load()
    for y in range(128):
        for x in range(128):
            u, v = inv(x + 0.5, y + 0.5)
            if 0 <= u < W and 0 <= v < W:
                c = t[int(u), int(v)]
                if c[3]:
                    out[x, y] = c
canvas.save("src/main/resources/assets/bettersnow/icon.png")
print("ok")
