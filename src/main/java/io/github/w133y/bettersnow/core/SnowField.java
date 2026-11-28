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
		return depthAt(onset(px, pz), level);
	}

	/** Snow depth 0..1 at a spot with this onset for an accumulation level 0..1. */
	public static float depthAt(float onset, float level) {
		if (level <= 0f) {
			return 0f;
		}
		return Math.clamp((level * (1f + RAMP) - onset) / RAMP, 0f, 1f);
	}

	/** Lowest level at which a spot with this onset has any snow (depth above 0). */
	public static float firstLevel(float onset) {
		return onset / (1f + RAMP);
	}

	/** Level from which a spot with this onset counts as covered (depth above {@link #MIN_DEPTH}). */
	public static float coveredLevel(float onset) {
		return (onset + MIN_DEPTH * RAMP) / (1f + RAMP);
	}

	/** Side of {@link #onsetGrid}: the 17 pixel corners along a block edge. */
	public static final int GRID = 17;

	/**
	 * Onsets at every pixel corner of block column (bx, bz): {@code out[gx + gz * GRID]} is
	 * exactly {@code onset(bx * 16 + gx, bz * 16 + gz)}, at a fraction of the cost (each noise
	 * octave's lattice values are hashed once for the whole block, not per sample).
	 */
	public static void onsetGrid(int bx, int bz, float[] out) {
		GridScratch g = GRID_SCRATCH.get();
		octave(g, bx * 16, bz * 16, 48f, 501, g.a);
		octave(g, bx * 16, bz * 16, 18f, 502, g.b);
		octave(g, bx * 16, bz * 16, 8f, 503, g.c);
		for (int i = 0; i < GRID * GRID; i++) {
			float n = 0.62f * g.a[i] + 0.30f * g.b[i] + 0.08f * g.c[i];
			out[i] = Math.clamp((n - 0.18f) / 0.64f, 0f, 1f);
		}
	}

	/**
	 * Bounds of the onsets over block column (bx, bz), from the noise lattice alone (value noise
	 * never leaves the range of its lattice values): every {@link #onsetGrid} value lies in
	 * {@code [out[0], out[1]]}. Much cheaper than the grid, enough to tell a block that is surely
	 * bare or surely covered.
	 */
	public static void onsetRange(int bx, int bz, float[] out) {
		float lo = 0f, hi = 0f;
		float[] w = {0.62f, 0.30f, 0.08f}, scale = {48f, 18f, 8f};
		for (int k = 0; k < 3; k++) {
			int x0 = (int) Math.floor(bx * 16 / scale[k]), x1 = (int) Math.floor((bx * 16 + 16) / scale[k]) + 1;
			int z0 = (int) Math.floor(bz * 16 / scale[k]), z1 = (int) Math.floor((bz * 16 + 16) / scale[k]) + 1;
			float mn = 1f, mx = 0f;
			for (int x = x0; x <= x1; x++) {
				for (int z = z0; z <= z1; z++) {
					float v = Noise.hash01(x, 0, z, 501 + k);
					mn = Math.min(mn, v);
					mx = Math.max(mx, v);
				}
			}
			lo += w[k] * mn;
			hi += w[k] * mx;
		}
		out[0] = Math.clamp((lo - 0.18f) / 0.64f, 0f, 1f) - 1e-5f;
		out[1] = Math.clamp((hi - 0.18f) / 0.64f, 0f, 1f) + 1e-5f;
	}

	private static final class GridScratch {
		final float[] a = new float[GRID * GRID], b = new float[GRID * GRID], c = new float[GRID * GRID];
		final int[] lx = new int[GRID], lz = new int[GRID];
		final float[] fx = new float[GRID], fz = new float[GRID];
		/** Lattice values of one octave over the block (at most 4 x 4 for the finest one). */
		final float[] lattice = new float[16];
	}

	private static final ThreadLocal<GridScratch> GRID_SCRATCH = ThreadLocal.withInitial(GridScratch::new);
	private static final ThreadLocal<float[]> RANGE = ThreadLocal.withInitial(() -> new float[2]);

	/** {@link Noise#value2} at (x0 + gx, z0 + gz) / scale for the whole grid, bit for bit. */
	private static void octave(GridScratch s, int x0, int z0, float scale, int salt, float[] out) {
		int[] lx = s.lx, lz = s.lz;
		float[] fx = s.fx, fz = s.fz;
		for (int g = 0; g < GRID; g++) {
			float x = (x0 + g) / scale, z = (z0 + g) / scale;
			lx[g] = (int) Math.floor(x);
			lz[g] = (int) Math.floor(z);
			fx[g] = smooth(x - lx[g]);
			fz[g] = smooth(z - lz[g]);
		}
		int bx = lx[0], bz = lz[0], w = lx[GRID - 1] - bx + 2, d = lz[GRID - 1] - bz + 2;
		float[] lattice = s.lattice;
		for (int j = 0; j < d; j++) {
			for (int i = 0; i < w; i++) {
				lattice[i + j * w] = Noise.hash01(bx + i, 0, bz + j, salt);
			}
		}
		for (int gz = 0; gz < GRID; gz++) {
			int j = lz[gz] - bz;
			for (int gx = 0; gx < GRID; gx++) {
				int i = lx[gx] - bx;
				float va = lattice[i + j * w], vb = lattice[i + 1 + j * w];
				float vc = lattice[i + (j + 1) * w], vd = lattice[i + 1 + (j + 1) * w];
				float ab = va + (vb - va) * fx[gx];
				float cd = vc + (vd - vc) * fx[gx];
				out[gx + gz * GRID] = ab + (cd - ab) * fz[gz];
			}
		}
	}

	private static float smooth(float t) {
		return t * t * (3 - 2 * t);
	}

	public static boolean covered(float px, float pz, float level) {
		return depth(px, pz, level) > MIN_DEPTH;
	}

	/** Whether any part of block column (x, z) has snow at this level (4x4 samples). */
	public static boolean columnCovered(int x, int z, float level) {
		if (level <= 0f) {
			return false;
		}
		// The cheap lattice bounds settle most columns (see onsetRange).
		float[] range = RANGE.get();
		onsetRange(x, z, range);
		if (level <= coveredLevel(range[0])) {
			return false;
		}
		if (level > coveredLevel(range[1]) + 1e-4f) {
			return true;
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
