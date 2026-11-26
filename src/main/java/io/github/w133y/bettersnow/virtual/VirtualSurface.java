package io.github.w133y.bettersnow.virtual;

import io.github.w133y.bettersnow.core.SnowField;

/**
 * Virtual snow on top of a full block, in Minecraft's pixel style. Shared by the chunk mesh and
 * the live animation layer so both produce identical geometry.
 *
 * <p>The block top is a 16x16 pixel grid. Each pixel samples the noise depth field: below the
 * threshold it is bare, above it the snow is a flat layer whose height steps in half pixels
 * with the depth. Outlines therefore follow the pixel grid (like any Minecraft texture), and as
 * the level changes the snow creeps one pixel at a time instead of jumping in big squares.
 * Equal pixels are merged into rectangles, so a block costs only a handful of quads.
 */
public final class VirtualSurface {
	private static final int N = 16;
	/** Depth at which a pixel holds snow. */
	static final float THRESHOLD = 0.04f;
	/** Snow height levels: a thin dusting and the full layer. */
	private static final int LEVELS = 2;
	/** Depth at which the dusting becomes a full layer. */
	private static final float FULL_DEPTH = 0.55f;

	/** Receives quads in block-local coordinates. */
	public interface Sink {
		/**
		 * @param p   12 floats: x, y, z of 4 vertices
		 * @param uv  8 floats: block-local u, v in 0..1
		 * @param col 4 ARGB colours
		 * @param nx  outward normal (x)
		 * @param ny  outward normal (y)
		 * @param nz  outward normal (z)
		 */
		void quad(float[] p, float[] uv, int[] col, float nx, float ny, float nz);
	}

	private VirtualSurface() {
	}

	private static final class Scratch {
		/** Snow height in steps per pixel, with a 1-pixel border from the neighbouring blocks. */
		final int[] q = new int[(N + 2) * (N + 2)];
		final boolean[] used = new boolean[N * N];
		final float[] p = new float[12];
		final float[] uv = new float[8];
		final int[] col = new int[4];
	}

	private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

	/** Height in steps of the pixel at world pixel coordinates, 0 = bare. */
	private static int steps(float px, float pz, float level, float maxPx) {
		float d = SnowField.depth(px + 0.5f, pz + 0.5f, level);
		if (d < THRESHOLD) {
			return 0;
		}
		return d >= FULL_DEPTH ? LEVELS : 1;
	}

	/** Height above the block top of the snow at one pixel of the block, or NaN if bare. */
	public static float heightAt(int bx, int bz, int px, int pz, float level, float maxT) {
		float maxPx = maxT * 16f;
		int v = steps(bx * 16f + px, bz * 16f + pz, level, maxPx);
		return v == 0 ? Float.NaN : top(v, maxPx) - 1f;
	}

	private static int idx(int x, int z) {
		return (x + 1) + (z + 1) * (N + 2);
	}

	/**
	 * Builds the snow on top of the full block at column (bx, bz).
	 *
	 * @param maxT    full snow thickness in blocks
	 * @param exposed sides (N, S, W, E) where the neighbour block is not a snowy full top, so the
	 *                snow there ends at the block edge and needs a wall down to the block
	 * @return whether anything was emitted
	 */
	public static boolean build(int bx, int bz, float level, float maxT, boolean[] exposed, Sink sink) {
		Scratch s = SCRATCH.get();
		int[] q = s.q;
		float maxPx = maxT * 16f;
		boolean any = false;
		for (int z = -1; z <= N; z++) {
			for (int x = -1; x <= N; x++) {
				boolean border = x < 0 || x >= N || z < 0 || z >= N;
				int v;
				if (border && ((z < 0 && exposed[0]) || (z >= N && exposed[1]) || (x < 0 && exposed[2]) || (x >= N && exposed[3]))) {
					v = 0;
				} else {
					v = steps(bx * 16f + x, bz * 16f + z, level, maxPx);
				}
				q[idx(x, z)] = v;
				any |= !border && v > 0;
			}
		}
		if (!any) {
			return false;
		}
		// Flat tops, merged into rectangles of equal height.
		boolean[] used = s.used;
		java.util.Arrays.fill(used, false);
		for (int z = 0; z < N; z++) {
			for (int x = 0; x < N; x++) {
				int v = q[idx(x, z)];
				if (v == 0 || used[x + z * N]) {
					continue;
				}
				int x1 = x + 1;
				while (x1 < N && !used[x1 + z * N] && q[idx(x1, z)] == v) {
					x1++;
				}
				int z1 = z + 1;
				outer:
				while (z1 < N) {
					for (int xx = x; xx < x1; xx++) {
						if (used[xx + z1 * N] || q[idx(xx, z1)] != v) {
							break outer;
						}
					}
					z1++;
				}
				for (int zz = z; zz < z1; zz++) {
					for (int xx = x; xx < x1; xx++) {
						used[xx + zz * N] = true;
					}
				}
				float y = top(v, maxPx);
				int c = colour(v, maxPx);
				put(s, 0, x, y, z);
				put(s, 1, x, y, z1);
				put(s, 2, x1, y, z1);
				put(s, 3, x1, y, z);
				fill(s, c, c);
				sink.quad(s.p, s.uv, s.col, 0, 1, 0);
			}
		}
		// Pixel-step walls wherever a pixel is higher than the one next to it.
		walls(s, sink, maxPx, 1, 0);
		walls(s, sink, maxPx, -1, 0);
		walls(s, sink, maxPx, 0, 1);
		walls(s, sink, maxPx, 0, -1);
		return true;
	}

	private static float top(int steps, float maxPx) {
		return 1f + Math.max(0.5f, maxPx * steps / LEVELS) / 16f;
	}

	/** Thin snow lets the ground show through a little and looks greyer; Minecraft-style flat shades. */
	private static int colour(int steps, float maxPx) {
		float k = (steps - 1) / (float) (LEVELS - 1);
		int g = 0xE4 + Math.round((0xFF - 0xE4) * k);
		return 0xFF000000 | (g - 6) << 16 | g << 8 | 0xFF;
	}

	/** Walls on the side of each pixel facing (dx, dz), merged along runs. */
	private static void walls(Scratch s, Sink sink, float maxPx, int dx, int dz) {
		int[] q = s.q;
		boolean alongX = dz != 0;
		for (int line = 0; line < N; line++) {
			int a = 0;
			while (a < N) {
				int x = alongX ? a : line, z = alongX ? line : a;
				int v = q[idx(x, z)], n = q[idx(x + dx, z + dz)];
				if (v <= n) {
					a++;
					continue;
				}
				int b = a + 1;
				while (b < N) {
					int bxp = alongX ? b : line, bzp = alongX ? line : b;
					if (q[idx(bxp, bzp)] != v || q[idx(bxp + dx, bzp + dz)] != n) {
						break;
					}
					b++;
				}
				float yt = top(v, maxPx), yb = n == 0 ? 1f : top(n, maxPx);
				float plane = (alongX ? line : line) + (dx > 0 || dz > 0 ? 1 : 0);
				if (alongX) {
					put(s, 0, a, yt, plane);
					put(s, 1, a, yb, plane);
					put(s, 2, b, yb, plane);
					put(s, 3, b, yt, plane);
				} else {
					put(s, 0, plane, yt, a);
					put(s, 1, plane, yb, a);
					put(s, 2, plane, yb, b);
					put(s, 3, plane, yt, b);
				}
				// Side texture: the top rows of the snow sprite, one texel per pixel of height.
				for (int i = 0; i < 4; i++) {
					float along = alongX ? s.p[i * 3] : s.p[i * 3 + 2];
					s.uv[i * 2] = along;
					s.uv[i * 2 + 1] = (yt - s.p[i * 3 + 1]);
				}
				int c = colour(v, maxPx);
				// Only the outer edge shades darker; steps inside the snow keep its colour.
				fill(s, c, n == 0 ? darken(c) : c);
				sink.quad(s.p, s.uv, s.col, dx, 0, dz);
				a = b;
			}
		}
	}

	private static int darken(int c) {
		return 0xFF000000 | (int) (((c >> 16) & 0xFF) * 0.9f) << 16 | (int) (((c >> 8) & 0xFF) * 0.92f) << 8 | (int) ((c & 0xFF) * 0.96f);
	}

	private static void put(Scratch s, int i, float gx, float y, float gz) {
		s.p[i * 3] = gx / 16f;
		s.p[i * 3 + 1] = y;
		s.p[i * 3 + 2] = gz / 16f;
		s.uv[i * 2] = gx / 16f;
		s.uv[i * 2 + 1] = gz / 16f;
	}

	/** Colours: vertices 0 and 3 are the top edge for walls, all equal for tops. */
	private static void fill(Scratch s, int top, int bottom) {
		s.col[0] = top;
		s.col[1] = bottom;
		s.col[2] = bottom;
		s.col[3] = top;
	}
}
