package io.github.w133y.bettersnow.core;

/**
 * Continuous snow-depth field (pure math, shared by every Minecraft version).
 *
 * <p>Coordinates are world pixels (1/16 block). A fractal value-noise field says how early each
 * spot gathers snow; for an accumulation level the depth ramps from 0 at the edge of a patch to
 * 1 inside it. As the level rises, patches appear spot by spot, grow, and merge smoothly into
 * each other; as it falls they shrink back the same way. Nothing is laid out by hand.
 */
public final class SnowField {
	/** Fraction of the noise range over which depth ramps from 0 to 1 (edge softness). */
	private static final float RAMP = 0.25f;
	/** Depth below which a spot counts as bare. */
	public static final float MIN_DEPTH = 0.03f;

	private SnowField() {
	}

	/** How early snow gathers at a spot: 0 first, 1 last. */
	public static float onset(float px, float pz) {
		float a = Noise.value2(px / 48f, pz / 48f, 501);
		float b = Noise.value2(px / 18f, pz / 18f, 502);
		float c = Noise.value2(px / 8f, pz / 8f, 503);
		float n = 0.62f * a + 0.30f * b + 0.08f * c;
		return Math.clamp((n - 0.18f) / 0.64f, 0f, 1f);
	}

	/** Snow depth 0..1 at a world pixel for an accumulation level 0..1. */
	public static float depth(float px, float pz, float level) {
		if (level <= 0f) {
			return 0f;
		}
		return Math.clamp((level * (1f + RAMP) - onset(px, pz)) / RAMP, 0f, 1f);
	}

	public static boolean covered(float px, float pz, float level) {
		return depth(px, pz, level) > MIN_DEPTH;
	}

	/** Whether any part of block column (x, z) has snow at this level (4x4 samples). */
	public static boolean columnCovered(int x, int z, float level) {
		if (level <= 0f) {
			return false;
		}
		for (int i = 0; i < 4; i++) {
			for (int j = 0; j < 4; j++) {
				if (covered(x * 16f + 2f + i * 4f, z * 16f + 2f + j * 4f, level)) {
					return true;
				}
			}
		}
		return false;
	}
}
