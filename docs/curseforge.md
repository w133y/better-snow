# Winter Coat

Snow that settles on every block, not just on full ones.

![Snow on a fence, a lantern, stairs and a barrel](https://raw.githubusercontent.com/w133y/winter-coat/main/docs/settle.png)

## What it adds

- Snow on fences, walls, stairs, slabs, lanterns and any other block, shaped to fit it
- Ragged snow hanging over the edges of snowy blocks
- Icicles under snowy roofs, dripping in the sun
- No holes in the snow around plants and fences
- Snowy trees turn grey, the whole tree, with snow on the ground under them
- Snow that settles and melts smoothly, pixel by pixel
- Footprints in the snow
- A faint frost on grass on cold nights

![A snowy village](https://raw.githubusercontent.com/w133y/winter-coat/main/docs/winter.png)

## Snow in any biome (optional)

Turn on *Virtual Snow* and rain falls as snow anywhere: first a dusting of flakes, then patches that grow and join, melting in the sun. Only you can see it. It's off by default.

![Snow falling over a plains village](https://raw.githubusercontent.com/w133y/winter-coat/main/docs/snowfall.png)

## Good to know

- **Client-side only.** Works on any server. Doesn't change gameplay.
- **Resource packs:** the snow uses your pack's snow texture, including 32× and 64× packs.
- **Settings:** in Mod Menu or Sodium. Each option says how much it affects performance.
- **Works with:** Sodium, Iris shaders, Distant Horizons, Voxy, ImmersiveVFX.
- **[Residuum](https://github.com/w133y/living-glass):** made to go with it, and each works without the other. With both installed, Residuum's footprints sink into Winter Coat's snow (fence caps, snow among layers, virtual snow) instead of two sets of prints, and Winter Coat's snow textures can be redrawn in Residuum's texture editor and shared in its packs.
- **Wind:** with Particle Rain or WindLink, snow drifts with the wind, piles up behind fences and walls, and sticks to the windward side of things.

## Requirements

Minecraft 26.1–26.1.2, 26.2 or 26.3 (a separate file for each), Fabric Loader 0.20.1+, Fabric API.

---

Made by w1z4r_d. Shaders in the pictures: Complementary Reimagined.

---

## Patch notes: 1.0.1

**New**
- Works together with Residuum: its footprints sink into Winter Coat's snow, and Winter Coat's snow textures show in its texture editor. Without Residuum nothing changes.

**Fixed**
- A possible crash while building chunks alongside mods that change plant models, such as Residuum.
