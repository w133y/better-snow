# Turns the frame sequences shot by `gradlew runClientGameTest -Pgif` (gif_<scene>_NNN.png) into
# GIFs for the mod page. Run: python tools/make_gifs.py [frames dir] [out dir] [width]
import glob
import os
import re
import sys

from PIL import Image

SRC = sys.argv[1] if len(sys.argv) > 1 else "build/gif-frames"
OUT = sys.argv[2] if len(sys.argv) > 2 else "build/gifs"
WIDTH = int(sys.argv[3]) if len(sys.argv) > 3 else 560
# Milliseconds per frame: frames are 2 game ticks apart (100 ms), snowfall frames 8 ticks.
FRAME_MS = {"winter": 70, "settle": 80, "snowfall": 150}
# Use every n-th frame: snow in the snowfall clip changes slowly, so half the frames keep it smooth.
STEP = {"snowfall": 2}

scenes = {}
for f in sorted(glob.glob(os.path.join(SRC, "gif_*_*.png"))):
    m = re.match(r"gif_(.+)_(\d+)\.png$", os.path.basename(f))
    if m:
        scenes.setdefault(m.group(1), []).append(f)

os.makedirs(OUT, exist_ok=True)
for scene, files in scenes.items():
    frames = [Image.open(f).convert("RGB") for f in files[:: STEP.get(scene, 1)]]
    h = round(frames[0].height * WIDTH / frames[0].width)
    frames = [im.resize((WIDTH, h), Image.LANCZOS) for im in frames]
    # One palette for the whole clip, from frames spread over it, so colours do not flicker.
    picks = frames[:: max(1, len(frames) // 6)][:6]
    sample = Image.new("RGB", (WIDTH, h * len(picks)))
    for k, im in enumerate(picks):
        sample.paste(im, (0, h * k))
    palette = sample.quantize(colors=255, method=Image.Quantize.MEDIANCUT)
    out = [im.quantize(palette=palette, dither=Image.Dither.NONE) for im in frames]
    path = os.path.join(OUT, scene + ".gif")
    out[0].save(path, save_all=True, append_images=out[1:], duration=FRAME_MS.get(scene, 80), loop=0, optimize=True)
    print(f"{scene}: {len(out)} frames, {os.path.getsize(path) / 1e6:.1f} MB -> {path}")
