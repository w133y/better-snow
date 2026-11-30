package io.github.w133y.bettersnow.snow;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.serialization.MapCodec;
import io.github.w133y.bettersnow.BetterSnow;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

/**
 * Block-atlas sprite source that makes Better Snow's textures out of the snow texture actually
 * in use, so a resource pack's snow look (and its resolution: 16, 32 or 64 pixels) carries over
 * to the fringe, snowy leaf clumps, footprints and frost; icicles follow its resolution.
 *
 * <p>The shipped pictures in {@code textures/snowmask/} only give the shape (alpha) and a light
 * shading; the colour comes from the pack's snow, pixel for pixel, at its size. The masks exist
 * at 16, 32 and 64 pixels (made by {@code tools/gen_textures.py}), so a 32 or 64 pixel pack gets
 * a fringe and snow clumps drawn at its own resolution, not 16 pixel shapes scaled up.
 */
public final class SnowTextures implements SpriteSource {
	public static final SnowTextures INSTANCE = new SnowTextures();
	public static final MapCodec<SnowTextures> CODEC = MapCodec.unit(INSTANCE);

	private static final String[] FROM_SNOW = {
		"snow_fringe_0", "snow_fringe_1", "snow_fringe_2", "snow_fringe_3", "leaves_snow_0", "leaves_snow_1",
		"footprint_boot", "footprint_paw", "frost_0", "frost_1", "frost_2", "frost_3"};
	private static final String[] FROM_ICE = {"icicle_0", "icicle_1", "icicle_2", "icicle_3"};

	private SnowTextures() {
	}

	/** Grid size for a snow texture of this width: 16, 32 or 64. */
	public static int gridFor(int width) {
		return Math.clamp(Integer.highestOneBit(Math.max(1, width)), 16, 64);
	}

	@Override
	public void run(ResourceManager resources, Output out) {
		try (NativeImage snow = frame(resources, Identifier.withDefaultNamespace("textures/block/snow.png"))) {
			int size = gridFor(snow == null ? 16 : snow.getWidth());
			for (String name : FROM_SNOW) {
				add(resources, out, name, snow, size);
			}
			// Icicles keep their own ice colours (ice packs are often see-through blue), only the size follows.
			for (String name : FROM_ICE) {
				add(resources, out, name, null, size);
			}
			// Dust: scattered snow grains, each stage keeping the grains of the one before.
			for (int stage = 1; stage <= io.github.w133y.bettersnow.core.SnowField.DUST_STAGES; stage++) {
				for (int variant = 0; variant < 2; variant++) {
					put(out, BetterSnow.id("block/snow_dust_" + stage + "_" + variant), dust(snow, size, stage, variant), size);
				}
			}
		} catch (IOException | RuntimeException e) {
			BetterSnow.LOGGER.warn("Could not build snow textures from the current resource packs", e);
		}
	}

	private static void add(ResourceManager resources, Output out, String name, NativeImage base, int size) throws IOException {
		// Drawn at the pack's resolution where there is a mask for it (textures/snowmask/32/, /64/),
		// so the fringe edge and the clumps are as fine as the pack's pixels; else the 16 pixel one, scaled.
		NativeImage mask = size > 16 ? read(resources, BetterSnow.id("textures/snowmask/" + size + "/" + name + ".png")) : null;
		if (mask == null) {
			mask = read(resources, BetterSnow.id("textures/snowmask/" + name + ".png"));
		}
		if (mask == null) {
			return;
		}
		NativeImage image;
		try (NativeImage m = mask) {
			image = derive(m, base, size);
		}
		put(out, BetterSnow.id("block/" + name), image, size);
	}

	/** Adds a generated square image to the atlas under {@code id}. */
	private static void put(Output out, Identifier id, NativeImage image, int size) {
		out.add(id, new DiscardableLoader() {
			private NativeImage pending = image;

			@Override
			public SpriteContents get(net.minecraft.client.renderer.texture.atlas.SpriteResourceLoader loader) {
				NativeImage img = pending;
				pending = null;
				return img == null ? null : new SpriteContents(id, new FrameSize(size, size), img);
			}

			@Override
			public void discard() {
				if (pending != null) {
					pending.close();
					pending = null;
				}
			}
		});
	}

	/**
	 * The mask's shape at {@code size} pixels, coloured by the base texture: each opaque mask
	 * pixel takes the base pixel at the same place, shaded by the mask's own brightness.
	 */
	static NativeImage derive(NativeImage mask, NativeImage base, int size) {
		NativeImage out = new NativeImage(size, size, true);
		int mw = mask.getWidth(), mh = mask.getHeight();
		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				int m = mask.getPixel(x * mw / size, y * mh / size);
				int a = m >>> 24;
				if (a == 0) {
					out.setPixel(x, y, 0);
					continue;
				}
				int b = base == null ? 0xFFFFFFFF : base.getPixel(x * base.getWidth() / size, y * base.getWidth() / size);
				int r = ((b >> 16) & 0xFF) * ((m >> 16) & 0xFF) / 255;
				int g = ((b >> 8) & 0xFF) * ((m >> 8) & 0xFF) / 255;
				int bl = (b & 0xFF) * (m & 0xFF) / 255;
				out.setPixel(x, y, a << 24 | r << 16 | g << 8 | bl);
			}
		}
		return out;
	}

	/** Share of the pixels that are snow grains at each dust stage. */
	private static final float[] DUST_DENSITY = {0.1f, 0.2f, 0.32f, 0.46f, 0.6f};
	/** Opacity of the grains (from, to) at each stage: thin powder first, firmer later. */
	private static final float[][] DUST_GRAIN = {{0.25f, 0.55f}, {0.3f, 0.65f}, {0.4f, 0.8f}, {0.55f, 0.9f}, {0.75f, 1f}};
	/**
	 * Even veil of snow over the whole texture at each stage: the ground pales over, and the last
	 * stage is nearly white, so the step to solid snow is barely there.
	 */
	private static final float[] DUST_VEIL = {0f, 0.1f, 0.24f, 0.42f, 0.64f};

	/**
	 * Powder snow over bare ground, drawn see-through: scattered grains of varying opacity over a
	 * faint veil, both growing with the stage, so the ground pales gradually into snow instead of
	 * filling up with hard white dots. Each stage keeps the grains of the stages before it.
	 * Coloured like the snow texture at each pixel, so it matches the snow it turns into.
	 */
	static NativeImage dust(NativeImage snow, int size, int stage, int variant) {
		NativeImage out = new NativeImage(size, size, true);
		int k = stage - 1;
		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				float r = io.github.w133y.bettersnow.core.Noise.hash01(x, variant, y, 521 + size);
				float a = DUST_VEIL[k];
				if (r < DUST_DENSITY[k]) {
					float t = io.github.w133y.bettersnow.core.Noise.hash01(x, variant, y, 522 + size);
					a = Math.max(a, DUST_GRAIN[k][0] + (DUST_GRAIN[k][1] - DUST_GRAIN[k][0]) * t);
				}
				int alpha = Math.round(a * 255f);
				if (alpha == 0) {
					out.setPixel(x, y, 0);
					continue;
				}
				int s = snow == null ? 0xFFFFFFFF : snow.getPixel(x * snow.getWidth() / size, y * snow.getWidth() / size);
				out.setPixel(x, y, alpha << 24 | (s & 0xFFFFFF));
			}
		}
		return out;
	}

	/** The first square frame of a texture (animated textures are a vertical strip), or null. */
	private static NativeImage frame(ResourceManager resources, Identifier id) throws IOException {
		NativeImage full = read(resources, id);
		if (full == null || full.getHeight() <= full.getWidth()) {
			return full;
		}
		NativeImage first = new NativeImage(full.getWidth(), full.getWidth(), true);
		try (full) {
			for (int y = 0; y < first.getHeight(); y++) {
				for (int x = 0; x < first.getWidth(); x++) {
					first.setPixel(x, y, full.getPixel(x, y));
				}
			}
		}
		return first;
	}

	private static NativeImage read(ResourceManager resources, Identifier id) throws IOException {
		Optional<net.minecraft.server.packs.resources.Resource> res = resources.getResource(id);
		if (res.isEmpty()) {
			return null;
		}
		try (InputStream in = res.get().open()) {
			return NativeImage.read(in);
		}
	}

	@Override
	public MapCodec<SnowTextures> codec() {
		return CODEC;
	}
}
