package io.github.w133y.bettersnow.core;

/**
 * Deterministic hashing and value noise. Everything is keyed by world coordinates,
 * so geometry built from it is stable between chunk rebuilds (no flicker) and
 * continuous across block borders.
 */
public final class Noise {
	private Noise() {
	}

	public static long mix(long z) {
		z = (z ^ (z >>> 33)) * 0xff51afd7ed558ccdL;
		z = (z ^ (z >>> 33)) * 0xc4ceb9fe1a85ec53L;
		return z ^ (z >>> 33);
	}

	public static long hash(int x, int y, int z, int salt) {
		long h = x * 0x9E3779B97F4A7C15L;
		h ^= y * 0xC2B2AE3D27D4EB4FL;
		h ^= z * 0x165667B19E3779F9L;
		h ^= salt * 0x27D4EB2F165667C5L;
		return mix(h);
	}

	/** Uniform value in [0, 1). */
	public static float hash01(int x, int y, int z, int salt) {
		return (hash(x, y, z, salt) >>> 40) / (float) (1L << 24);
	}

	private static float smooth(float t) {
		return t * t * (3 - 2 * t);
	}

	/** Smooth 2D value noise in [0, 1); lattice spacing is 1 unit of the input. */
	public static float value2(float x, float z, int salt) {
		int x0 = (int) Math.floor(x);
		int z0 = (int) Math.floor(z);
		float fx = smooth(x - x0);
		float fz = smooth(z - z0);
		float a = hash01(x0, 0, z0, salt);
		float b = hash01(x0 + 1, 0, z0, salt);
		float c = hash01(x0, 0, z0 + 1, salt);
		float d = hash01(x0 + 1, 0, z0 + 1, salt);
		float ab = a + (b - a) * fx;
		float cd = c + (d - c) * fx;
		return ab + (cd - ab) * fz;
	}
}
