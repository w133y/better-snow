package io.github.w133y.bettersnow.core;

/**
 * Continuous snow-depth field (pure math, shared by every Minecraft version).
 *
 * <p>Coordinates are world pixels (1/16 block). A fractal value-noise field says how early each
 * spot gathers snow; for an accumulation level the depth ramps from 0 at the edge of a patch to
 * 1 inside it. As the level rises, patches appear spot by spot, grow, and merge smoothly into
 * each other; as it falls they shrink back the same way. Nothing is laid out by hand.
 *
 * <p>Each snow pixel can have a random part in its onset ({@link #SPECKLE}; none now: single
 * pixels flipping at a patch edge stood out as specks). Before a spot is covered it is dusted
 * ({@link #dustStage}): flakes on the bare ground that thicken in a few stages until the snow
 * closes over them - snow does not appear as a sheet, it lands.
 *
 * <p>Snow that fell in a steady wind lies in patches stretched along it ({@link #setWind}): the
 * field is then sampled in a frame turned to the wind and stretched along it.
 */
public final class SnowField {
	/** Fraction of the noise range over which depth ramps from 0 to 1 (edge softness). */
	private static final float RAMP = 0.25f;
	/** Depth below which a spot counts as bare. */
	public static final float MIN_DEPTH = 0.03f;
	/** Weight of each snow pixel's own random value in its onset (the rest is the smooth field). */
	public static final float SPECKLE = 0f;
	/** Dust stages before the snow covers a spot (0 = bare ground). */
	public static final int DUST_STAGES = 5;
	/** Fraction of the way to a spot's cover at which each dust stage begins. */
	private static final float[] DUST_AT = {0.3f, 0.48f, 0.64f, 0.78f, 0.9f};
	/**
	 * How far a pixel's own random value shifts its dust stage boundaries. None: dithered stage
	 * borders cut the dust into many small pieces (slow to mesh); the grains themselves are random.
	 */
	private static final float DUST_JITTER = 0f;

	private SnowField() {
	}

	/** How much longer patches are along a steady wind than across it. */
	private static final float WIND_STRETCH = 1.8f;
	/** The field's frame: cos and sin of the wind's angle and the stretch along it (1: round patches). */
	private static volatile float[] frame = {1f, 0f, 1f};
	private static volatile int frameVersion;
	private static volatile int[] windDir;
	/** Most a spot's onset is brought forward in the lee of an obstacle (see SnowRules#leeBias). */
	public static final float MAX_LEE = 0.14f;

	/**
	 * Turns the field to a wind direction {x, z} (8 compass steps) or back to round patches (null).
	 * Every onset changes: only call it while no snow from the field lies anywhere.
	 */
	public static void setWind(int[] dir) {
		float[] f = {1f, 0f, 1f};
		if (dir != null) {
			float len = (float) Math.sqrt(dir[0] * dir[0] + dir[1] * dir[1]);
			f = new float[]{dir[0] / len, dir[1] / len, WIND_STRETCH};
		}
		float[] old = frame;
		if (old[0] != f[0] || old[1] != f[1] || old[2] != f[2]) {
			frame = f;
			windDir = dir == null ? null : dir.clone();
			frameVersion++;
		}
	}

	/** The wind the field is turned to (8 compass steps {x, z}), or null for round patches. */
	public static int[] windDir() {
		return windDir;
	}

	/** Changes whenever {@link #setWind} turns the field (cached onsets are then stale). */
	public static int frameVersion() {
		return frameVersion;
	}

	/** How early snow gathers at a spot: 0 first, 1 last. */
	public static float onset(float px, float pz) {
		float[] f = frame;
		if (f[2] != 1f) {
			float u = (px * f[0] + pz * f[1]) / f[2], v = -px * f[1] + pz * f[0];
			return mixOctaves(Noise.value2(u / 48f, v / 48f, 501), Noise.value2(u / 18f, v / 18f, 502), Noise.value2(u / 8f, v / 8f, 503));
		}
		return mixOctaves(Noise.value2(px / 48f, pz / 48f, 501), Noise.value2(px / 18f, pz / 18f, 502), Noise.value2(px / 8f, pz / 8f, 503));
	}

	private static float mixOctaves(float a, float b, float c) {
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

	/** Whether a spot (or snow pixel) with this onset has snow at this level. */
	public static boolean coveredAt(float onset, float level) {
		return depthAt(onset, level) > MIN_DEPTH;
	}

	/**
	 * Onset of snow pixel (px, pz) of a world grid with {@code res} pixels per block, from the
	 * smooth onset at its centre.
	 */
	public static float pixelOnset(float smooth, int px, int pz, int res) {
		return (1f - SPECKLE) * smooth + SPECKLE * Noise.hash01(px, res, pz, 509);
	}

	/** Lowest pixel onset possible where the smooth onset is at least {@code smoothLo}. */
	public static float pixelLow(float smoothLo) {
		return (1f - SPECKLE) * smoothLo;
	}

	/** Highest pixel onset possible where the smooth onset is at most {@code smoothHi}. */
	public static float pixelHigh(float smoothHi) {
		return (1f - SPECKLE) * smoothHi + SPECKLE;
	}

	/**
	 * Smooth onset at the centre of pixel (x, z) of a block with {@code res} pixels per side, from
	 * its {@link #onsetGrid}: the mean of the four corners at 16, bilinear on finer grids.
	 */
	public static float smoothAtPixel(float[] grid, int x, int z, int res) {
		if (res == 16) {
			return (grid[x + z * GRID] + grid[x + 1 + z * GRID] + grid[x + (z + 1) * GRID] + grid[x + 1 + (z + 1) * GRID]) * 0.25f;
		}
		float px = (x + 0.5f) * 16f / res, pz = (z + 0.5f) * 16f / res;
		int ix = Math.min((int) px, GRID - 2), iz = Math.min((int) pz, GRID - 2);
		float fx = px - ix, fz = pz - iz;
		float a = grid[ix + iz * GRID], b = grid[ix + 1 + iz * GRID], c = grid[ix + (iz + 1) * GRID], d = grid[ix + 1 + (iz + 1) * GRID];
		float ab = a + (b - a) * fx, cd = c + (d - c) * fx;
		return ab + (cd - ab) * fz;
	}

	/** The level at which a spot with this smooth onset is typically covered. */
	private static float coverLevel(float smooth) {
		return Math.max(1e-3f, coveredLevel((1f - SPECKLE) * smooth + SPECKLE * 0.5f));
	}

	/**
	 * Dust stage 0..{@link #DUST_STAGES} of a bare pixel: how far the level has come towards
	 * covering the spot. {@code rand} is the pixel's own random value 0..1 (dithers the stages).
	 */
	public static int dustStage(float smooth, float level, float rand) {
		float r = level / coverLevel(smooth) + (rand - 0.5f) * DUST_JITTER;
		int k = 0;
		while (k < DUST_STAGES && r >= DUST_AT[k]) {
			k++;
		}
		return k;
	}

	/**
	 * The same as {@link #coveredAt} for many pixels: a pixel onset is covered at this level
	 * exactly when it is below this.
	 */
	public static float coverThreshold(float level) {
		return level * (1f + RAMP) - MIN_DEPTH * RAMP;
	}

	/**
	 * {@link #dustStage} for many pixels (without jitter): a bare pixel's stage is the number of
	 * these smooth-onset thresholds its smooth onset is at or below.
	 */
	public static void dustThresholds(float level, float[] out) {
		for (int k = 0; k < DUST_STAGES; k++) {
			out[k] = ((level / DUST_AT[k]) * (1f + RAMP) - MIN_DEPTH * RAMP - SPECKLE * 0.5f) / (1f - SPECKLE);
		}
	}

	/** Below this level no pixel with a smooth onset of at least {@code smoothLo} is dusted. */
	public static float dustLevel(float smoothLo) {
		return (DUST_AT[0] - DUST_JITTER * 0.5f) * coverLevel(smoothLo);
	}

	/** A pixel's random value for its dust stage (independent of its onset's random part). */
	public static float dustRand(int px, int pz, int res) {
		return Noise.hash01(px, res, pz, 511);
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
		float[] f = frame;
		if (f[2] != 1f) {
			turned(g, bx * 16, bz * 16, 48f, 501, g.a, f);
			turned(g, bx * 16, bz * 16, 18f, 502, g.b, f);
			turned(g, bx * 16, bz * 16, 8f, 503, g.c, f);
		} else {
			octave(g, bx * 16, bz * 16, 48f, 501, g.a);
			octave(g, bx * 16, bz * 16, 18f, 502, g.b);
			octave(g, bx * 16, bz * 16, 8f, 503, g.c);
		}
		for (int i = 0; i < GRID * GRID; i++) {
			out[i] = mixOctaves(g.a[i], g.b[i], g.c[i]);
		}
	}

	/**
	 * {@link #octave} in a turned frame: {@link Noise#value2} of each grid point's frame
	 * coordinates, bit for bit, with the lattice values of the block's footprint hashed once.
	 */
	private static void turned(GridScratch s, int x0, int z0, float scale, int salt, float[] out, float[] f) {
		float c = f[0], sn = f[1], k = f[2];
		int[] box = s.box;
		footprint(x0, z0, scale, f, box);
		int bu = box[0], bv = box[2], w = box[1] - bu + 2, d = box[3] - bv + 2;
		float[] lattice = s.wide;
		for (int j = 0; j < d; j++) {
			for (int i = 0; i < w; i++) {
				lattice[i + j * w] = Noise.hash01(bu + i, 0, bv + j, salt);
			}
		}
		for (int gz = 0; gz < GRID; gz++) {
			for (int gx = 0; gx < GRID; gx++) {
				float px = x0 + gx, pz = z0 + gz;
				float u = (px * c + pz * sn) / k, v = -px * sn + pz * c;
				float x = u / scale, z = v / scale;
				int xi = (int) Math.floor(x), zi = (int) Math.floor(z);
				float fx = smooth(x - xi), fz = smooth(z - zi);
				int i = xi - bu, j = zi - bv;
				float va = lattice[i + j * w], vb = lattice[i + 1 + j * w];
				float vc = lattice[i + (j + 1) * w], vd = lattice[i + 1 + (j + 1) * w];
				float ab = va + (vb - va) * fx;
				float cd = vc + (vd - vc) * fx;
				out[gx + gz * GRID] = ab + (cd - ab) * fz;
			}
		}
	}

	/**
	 * Lattice cells {u0, u1, v0, v1} an octave samples over the block at pixel (x0, z0) in frame
	 * f (with one cell to spare against rounding at the edges).
	 */
	private static void footprint(int x0, int z0, float scale, float[] f, int[] box) {
		float c = f[0], sn = f[1], k = f[2];
		float umin = Float.MAX_VALUE, umax = -Float.MAX_VALUE, vmin = Float.MAX_VALUE, vmax = -Float.MAX_VALUE;
		for (int corner = 0; corner < 4; corner++) {
			float px = x0 + (corner & 1) * 16, pz = z0 + (corner >> 1) * 16;
			float u = (px * c + pz * sn) / k / scale, v = (-px * sn + pz * c) / scale;
			umin = Math.min(umin, u);
			umax = Math.max(umax, u);
			vmin = Math.min(vmin, v);
			vmax = Math.max(vmax, v);
		}
		box[0] = (int) Math.floor(umin) - 1;
		box[1] = (int) Math.floor(umax) + 1;
		box[2] = (int) Math.floor(vmin) - 1;
		box[3] = (int) Math.floor(vmax) + 1;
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
		float[] f = frame;
		int[] box = f[2] != 1f ? GRID_SCRATCH.get().box : null;
		for (int k = 0; k < 3; k++) {
			int x0 = (int) Math.floor(bx * 16 / scale[k]), x1 = (int) Math.floor((bx * 16 + 16) / scale[k]) + 1;
			int z0 = (int) Math.floor(bz * 16 / scale[k]), z1 = (int) Math.floor((bz * 16 + 16) / scale[k]) + 1;
			if (box != null) {
				footprint(bx * 16, bz * 16, scale[k], f, box);
				x0 = box[0];
				x1 = box[1] + 1;
				z0 = box[2];
				z1 = box[3] + 1;
			}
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
		/** Onset grid for columnCovered (separate: callers may hold their own grid from onsetGrid). */
		final float[] column = new float[GRID * GRID];
		/** Lattice of a turned octave over the block's footprint, and that footprint. */
		final float[] wide = new float[256];
		final int[] box = new int[4];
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

	/**
	 * Whether block column (x, z) may have snow at this level. Never false where a snow pixel is
	 * covered; may be true where none is yet (the mesher then finds no pixel to draw).
	 */
	public static boolean columnCovered(int x, int z, float level) {
		if (level <= 0f) {
			return false;
		}
		// The cheap lattice bounds settle most columns (see onsetRange).
		float[] range = RANGE.get();
		onsetRange(x, z, range);
		float lee = windDir != null ? -MAX_LEE : 0f;
		if (level <= firstSign(range[0] + lee)) {
			return false;
		}
		if (level > firstSign(range[1] + lee)) {
			return true;
		}
		return level > columnThreshold(x, z);
	}

	/** Level from which a spot with this smooth onset shows dust or snow. */
	private static float firstSign(float smooth) {
		return Math.min(dustLevel(smooth), coveredLevel(pixelLow(smooth)));
	}

	/**
	 * The level above which block column (x, z) may have snow or dust ({@link #columnCovered} is
	 * {@code level > columnThreshold}); in a wind, allowing for drifts in the lee of obstacles. It
	 * does not depend on the level, so callers can cache it (until {@link #frameVersion} changes).
	 */
	public static float columnThreshold(int x, int z) {
		return firstSign(columnLow(x, z));
	}

	/**
	 * The level above which block column (x, z) may have snow lying (not just dust): the same
	 * as {@link #columnThreshold} without the dust.
	 */
	public static float columnSnowThreshold(int x, int z) {
		return coveredLevel(pixelLow(columnLow(x, z)));
	}

	/** Lowest smooth onset of a column's pixels (allowing for lee drifts in a wind). */
	private static float columnLow(int x, int z) {
		// A pixel's smooth onset is never below the lowest of its corners.
		float[] grid = GRID_SCRATCH.get().column;
		onsetGrid(x, z, grid);
		float lo = 1f;
		for (float v : grid) {
			lo = Math.min(lo, v);
		}
		return lo + (windDir != null ? -MAX_LEE : 0f);
	}
}
