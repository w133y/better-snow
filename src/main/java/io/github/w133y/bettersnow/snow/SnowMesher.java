package io.github.w133y.bettersnow.snow;

import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.core.Noise;
import io.github.w133y.bettersnow.core.SnowField;
import io.github.w133y.bettersnow.virtual.VirtualSnow;
import io.github.w133y.bettersnow.virtual.VirtualSurface;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.fabricmc.fabric.api.util.TriState;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;

/**
 * Builds snow geometry on top of a block's real model surfaces (see {@link TopProfile}).
 *
 * <p>The top profile is split into flat rectangles; each rectangle gets a lumpy snow surface
 * whose thickness comes from world-space noise, so neighbouring caps (inside one block and
 * across block borders) meet seamlessly and form one continuous drift. Edges facing a drop
 * are tapered and closed with short walls.
 */
public final class SnowMesher {
	private static final int N = TopProfile.N;
	private static final float EPS = 1f / 64f;
	private static final int TILE = 4;
	private static final int BLUE_SHADE = 0xFFD9E6F7;
	private static final int UNDER_SHADE = 0xFFC4D6EC;
	private static final int STEP_SHADE = 0xFFEEF3FA;

	private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

	private static final class Scratch {
		final float[] h = new float[N * N];
		final boolean[] visited = new boolean[N * N];
		/** Neighbour grids for the 3x3 block ring, index (dx + 1) + (dz + 1) * 3. */
		final float[][] nb = new float[9][N * N];
		final boolean[] nbSnow = new boolean[9];
		/** Height of a flat snow surface (real layer, or a covered block) in that neighbour, else NaN. */
		final float[] nbFlat = new float[9];
		final boolean[] nbReady = new boolean[9];
	}

	private SnowMesher() {
	}

	/** Context for one cap build. */
	private static final class Ctx {
		BlockAndTintGetter level;
		BlockPos pos;
		Scratch s;
		/** Animation: how much of the snow has settled (1 = all), and how wet/melting it is. */
		float reveal = 1f;
		float wet;
		/** Cells present in this profile are already settled (only new parts animate). */
		TopProfile keep;
		float capT;
		float rough;
		/** Virtual snow: coverage and depth come from the noise field instead of the profile. */
		boolean virtual;
		/** Snow on a whole flat block top lies level, like a vanilla snow layer. */
		boolean flatTop;
		/** Field depth at the 17x17 grid corners (virtual snow only). */
		final float[] depth = new float[(N + 1) * (N + 1)];
		final Quad q = new Quad();
		int lightAbove;
		final float[] k00 = new float[4], k01 = new float[4], k11 = new float[4], k10 = new float[4];
		final float[] ka = new float[4], kb = new float[4], pa = new float[4], pb = new float[4];
	}

	/** Loads the snow-surface grid of the neighbouring block (dx, dz) in {-1, 0, 1}. */
	private static void ensureNeighbour(Ctx c, int dx, int dz) {
		int sl = (dx + 1) + (dz + 1) * 3;
		Scratch s = c.s;
		if (s.nbReady[sl]) {
			return;
		}
		s.nbReady[sl] = true;
		float[] out = s.nb[sl];
		s.nbFlat[sl] = Float.NaN;
		BlockPos np = c.pos.offset(dx, 0, dz);
		BlockState ns = c.level.getBlockState(np);
		float sh = SnowRules.snowHeight(ns);
		if (!Float.isNaN(sh)) {
			Arrays.fill(out, sh);
			s.nbSnow[sl] = true;
			s.nbFlat[sl] = sh;
			return;
		}
		if (ns.isAir()) {
			Arrays.fill(out, Float.NaN);
			s.nbSnow[sl] = true;
			return;
		}
		TopProfile np2 = SnowRules.profileOf(ns);
		boolean capped = SnowRules.capEligible(c.level, np, ns);
		boolean covered = !capped && np2.fullTop && SnowRules.snowAbove(c.level, np);
		s.nbSnow[sl] = capped || covered;
		if (covered) {
			float above = SnowRules.snowHeight(c.level.getBlockState(np.above()));
			s.nbFlat[sl] = 1f + (Float.isNaN(above) ? 2f / 16f : above);
		}
		for (int i = 0; i < N * N; i++) {
			float v = np2.at(i % N, i / N);
			if (covered) {
				v = s.nbFlat[sl];
			} else if (!Float.isNaN(v)) {
				v = quantize(v);
			}
			out[i] = v;
		}
	}

	private static float quantize(float v) {
		return Math.round(v * 64f) / 64f;
	}

	/**
	 * Whether the snow at height h ends at this cell, i.e. the cell (possibly in a neighbouring
	 * block, including diagonal ones) has no snow surface at least as high.
	 */
	private static boolean cellExposed(Ctx c, int cx, int cz, float h) {
		Scratch s = c.s;
		if (cx >= 0 && cx < N && cz >= 0 && cz < N) {
			float o = s.h[cx + cz * N];
			return Float.isNaN(o) || o < h - EPS;
		}
		int dx = Math.floorDiv(cx, N), dz = Math.floorDiv(cz, N);
		ensureNeighbour(c, dx, dz);
		int sl = (dx + 1) + (dz + 1) * 3;
		float o = s.nb[sl][Math.floorMod(cx, N) + Math.floorMod(cz, N) * N];
		if (Float.isNaN(o)) {
			return true;
		}
		if (s.nbSnow[sl]) {
			return o < h - EPS;
		}
		return o < h + c.capT;
	}

	/** Height of flat neighbouring snow touching this cell at about our level, else NaN. */
	private static float flatAt(Ctx c, int cx, int cz, float h) {
		if (cx >= 0 && cx < N && cz >= 0 && cz < N) {
			return Float.NaN;
		}
		int dx = Math.floorDiv(cx, N), dz = Math.floorDiv(cz, N);
		ensureNeighbour(c, dx, dz);
		float f = c.s.nbFlat[(dx + 1) + (dz + 1) * 3];
		return !Float.isNaN(f) && f >= h - EPS && f <= h + c.capT * 1.75f ? f : Float.NaN;
	}

	private static boolean cornerExposed(Ctx c, int gx, int gz, float h) {
		return cellExposed(c, gx - 1, gz - 1, h) || cellExposed(c, gx, gz - 1, h)
			|| cellExposed(c, gx - 1, gz, h) || cellExposed(c, gx, gz, h);
	}

	/** Snow thickness in blocks at a grid corner, from world-space noise. */
	private static float thickness(Ctx c, int gx, int gz, float h) {
		float wx = c.pos.getX() * 16f + gx;
		float wz = c.pos.getZ() * 16f + gz;
		int ySalt = Math.round((c.pos.getY() + h) * 16f) * 7;
		float n1 = Noise.value2(wx / 5.3f, wz / 5.3f, 11 + ySalt) * 2f - 1f;
		float n2 = Noise.value2(wx / 2.2f, wz / 2.2f, 12 + ySalt) * 2f - 1f;
		float n3 = Noise.value2(wx / 23f, wz / 23f, 13) * 2f - 1f;
		if (c.flatTop && !c.virtual) {
			// Level like a snow layer. Snowfall depth is shown on lumpy caps and icicles, where each
			// spot steps at its own time; here it would step every block at once.
			return c.capT;
		}
		if (c.virtual) {
			// Depth from the field tapers patches to nothing at their edges.
			float d = c.depth[gx + gz * (N + 1)];
			return c.capT * d * (1f + 0.3f * c.rough * n1);
		}
		float px = c.capT * 16f * NaturalSnow.level() * (1f + c.rough * (0.45f * n1 + 0.2f * n2 + 0.35f * n3));
		return Math.max(0.35f, px) / 16f;
	}

	/** Overhang of a cap past an exposed edge: one pixel (snow pillows out past a rail). */
	private static final float OVERHANG = 1f / 16f;
	/** How far the overhanging lip sags below the surface it rests on: one pixel. */
	private static final float DROP = 1f / 16f;

	/**
	 * Computes a top-surface corner: position (shifted outwards over exposed edges) and how
	 * much of the overhang applies there (0..1), written to out = {x, y, z, shift}.
	 */
	private static void corner(Ctx c, int gx, int gz, float h, float[] out) {
		boolean nw = cellExposed(c, gx - 1, gz - 1, h);
		boolean ne = cellExposed(c, gx, gz - 1, h);
		boolean sw = cellExposed(c, gx - 1, gz, h);
		boolean se = cellExposed(c, gx, gz, h);
		boolean w = nw && sw, east = ne && se, n = nw && ne, south = sw && se;
		int dx = w && !east ? -1 : east && !w ? 1 : 0;
		int dz = n && !south ? -1 : south && !n ? 1 : 0;
		boolean edge = nw || ne || sw || se;
		float f = cover(c, gx, gz, edge);
		// Pixel style: the overhang is either a whole pixel or nothing.
		boolean over = !c.virtual && f >= 0.5f;
		float o = over ? OVERHANG : 0f;
		float t = thickness(c, gx, gz, h);
		if (edge && !c.flatTop) {
			t *= 0.5f;
		}
		// While snow settles in, keep the thinnest parts a hair above the block (no z-fighting).
		float lift = c.reveal < 1f ? 0.0015f : 0f;
		out[0] = gx / 16f + dx * o;
		out[1] = h + lift + t * f;
		// Meet real snow layers (and snow lying on neighbouring blocks) exactly at their height,
		// so there is no step or crack where a cap runs into flat snow.
		float flat = Float.NaN;
		for (int k = 0; k < 4 && Float.isNaN(flat); k++) {
			flat = flatAt(c, gx - 1 + (k & 1), gz - 1 + (k >> 1), h);
		}
		if (!Float.isNaN(flat)) {
			out[1] = h + lift + (flat - h) * f;
		}
		out[2] = gz / 16f + dz * o;
		out[3] = over && (dx != 0 || dz != 0) ? 1f : 0f;
	}

	/**
	 * How much of the snow has settled at a grid corner during an animation (0..1). Every spot
	 * has its own noise onset, so snow lands in scattered tufts that grow and join up; edges and
	 * thin parts come last when settling and go first when melting, like real snow.
	 */
	private static float cover(Ctx c, int gx, int gz, boolean edge) {
		if (c.reveal >= 1f) {
			return 1f;
		}
		if (c.keep != null) {
			for (int k = 0; k < 4; k++) {
				int cx = gx - 1 + (k & 1), cz = gz - 1 + (k >> 1);
				if (cx >= 0 && cx < N && cz >= 0 && cz < N) {
					float kh = c.keep.at(cx, cz);
					if (!Float.isNaN(kh) && quantize(kh) == c.s.h[cx + cz * N]) {
						return 1f;
					}
				}
			}
		}
		float wx = c.pos.getX() * 16f + gx, wz = c.pos.getZ() * 16f + gz;
		float onset = 0.55f * Noise.value2(wx / 4.1f, wz / 4.1f, 301 + c.pos.getY())
			+ 0.25f * Noise.value2(wx / 1.7f, wz / 1.7f, 302 + c.pos.getY()) + (edge ? 0.2f : 0f);
		float k = Math.clamp((c.reveal * 1.45f - onset) / 0.45f, 0f, 1f);
		return k * k * (3f - 2f * k);
	}

	/** Height above a full block of the level natural snow cap drawn on it, in blocks. */
	public static float flatCapHeight() {
		return Math.max(1, Math.round(BetterSnowConfig.get().capThickness)) / 16f;
	}

	/** Smooth virtual snow sheet on a full block (same geometry as the live animation layer). */
	public static void emitVirtualSurface(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, float lvl) {
		Material.Baked mat = SnowSprites.snow;
		if (mat == null || lvl <= 0f) {
			return;
		}
		BlockPos up = pos.above();
		int light = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, up), level.getBrightness(LightLayer.SKY, up));
		VirtualSurface.build(pos.getX(), pos.getZ(), lvl, VirtualSnow.thickness(), VirtualSnow.exposedSides(level, pos), (p, uv, col, nx, ny, nz) -> {
			VirtualSnow.orient(p, uv, col, nx, ny, nz);
			for (int i = 0; i < 4; i++) {
				e.pos(i, p[i * 3], p[i * 3 + 1], p[i * 3 + 2]);
				e.uv(i, uv[i * 2], uv[i * 2 + 1]);
				e.color(i, col[i]);
			}
			e.nominalFace(ny > 0.5f ? Direction.UP : Direction.getApproximateNearest(nx, 0, nz));
			e.cullFace(null);
			e.tintIndex(-1);
			e.lightmap(light, light, light, light);
			e.materialBake(mat, MutableQuadView.BAKE_NORMALIZED);
			e.emit();
		});
	}

	public static void emitCap(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, TopProfile p) {
		emitCap(e, level, pos, p, 1f, 0f, -1f, null);
	}

	/**
	 * @param reveal how much of the snow has settled (animation), 1 = all
	 * @param wet    0..1, melting snow turns wet and greyer
	 * @param fieldLevel virtual snow level to shape the cap with, or -1 for the current one
	 */
	public static void emitCap(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, TopProfile p, float reveal, float wet, float fieldLevel, TopProfile keep) {
		Material.Baked mat = SnowSprites.snow;
		if (mat == null || reveal <= 0f) {
			return;
		}
		BetterSnowConfig cfg = BetterSnowConfig.get();
		Scratch s = SCRATCH.get();
		Ctx c = new Ctx();
		c.level = level;
		c.pos = pos;
		c.s = s;
		c.reveal = Math.min(reveal, 1f);
		c.keep = keep;
		c.flatTop = p.fullTop;
		c.wet = wet;
		c.q.tint = wet > 0f ? ARGB.srgbLerp(Math.min(1f, wet), -1, 0xFFA9B4BF) : -1;
		// Virtual snow is a fresh dusting, thinner than snow that lies all winter.
		boolean natural = Climate.naturallySnowy(level, pos);
		c.virtual = !natural;
		c.capT = cfg.capThickness / 16f * (natural ? 1f : 0.7f);
		c.rough = cfg.capRoughness;
		Arrays.fill(s.nbReady, false);
		BlockPos up = pos.above();
		c.lightAbove = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, up), level.getBrightness(LightLayer.SKY, up));

		float[] h = s.h;
		for (int i = 0; i < N * N; i++) {
			float v = p.at(i % N, i / N);
			h[i] = Float.isNaN(v) ? Float.NaN : quantize(v);
		}
		if (cfg.capGaps) {
			punchGaps(pos, h);
		}
		if (c.virtual) {
			carveByField(c, h, fieldLevel >= 0f ? fieldLevel : VirtualSnow.amount());
		}
		if (c.reveal < 1f) {
			// Cells no snow has reached yet are bare.
			for (int z = 0; z < N; z++) {
				for (int x = 0; x < N; x++) {
					if (!Float.isNaN(h[x + z * N]) && Math.max(Math.max(cover(c, x, z, false), cover(c, x + 1, z, false)),
						Math.max(cover(c, x, z + 1, false), cover(c, x + 1, z + 1, false))) < 0.05f) {
						h[x + z * N] = Float.NaN;
					}
				}
			}
		}

		boolean[] visited = s.visited;
		Arrays.fill(visited, false);
		for (int z = 0; z < N; z++) {
			for (int x = 0; x < N; x++) {
				int i = x + z * N;
				if (visited[i] || Float.isNaN(h[i])) {
					continue;
				}
				float hv = h[i];
				int x1 = x + 1;
				while (x1 < N && !visited[x1 + z * N] && h[x1 + z * N] == hv) {
					x1++;
				}
				int z1 = z + 1;
				outer:
				while (z1 < N) {
					for (int xx = x; xx < x1; xx++) {
						int j = xx + z1 * N;
						if (visited[j] || h[j] != hv) {
							break outer;
						}
					}
					z1++;
				}
				for (int zz = z; zz < z1; zz++) {
					for (int xx = x; xx < x1; xx++) {
						visited[xx + zz * N] = true;
					}
				}
				emitRect(e, c, mat, x, z, x1, z1, hv);
			}
		}
	}

	/** Remove snow from random stretches of long thin surfaces (fence rails, wall tops). */
	private static void punchGaps(BlockPos pos, float[] h) {
		float[] orig = h.clone();
		for (int z = 0; z < N; z++) {
			for (int x = 0; x < N; x++) {
				float v = orig[x + z * N];
				if (Float.isNaN(v)) {
					continue;
				}
				int ex = run(orig, x, z, 1, 0, v) + run(orig, x, z, -1, 0, v) - 1;
				int ez = run(orig, x, z, 0, 1, v) + run(orig, x, z, 0, -1, v) - 1;
				int thin = Math.min(ex, ez);
				int len = Math.max(ex, ez);
				if (thin > 3 || len < 6) {
					continue;
				}
				float wx = pos.getX() * 16f + x + 0.5f;
				float wz = pos.getZ() * 16f + z + 0.5f;
				if (Noise.value2(wx / 3.1f, wz / 3.1f, 77 + pos.getY() * 5) < 0.2f) {
					h[x + z * N] = Float.NaN;
				}
			}
		}
	}

	/** Virtual snow: sample the depth field at every grid corner and drop bare cells. */
	private static void carveByField(Ctx c, float[] h, float level) {
		float bx = c.pos.getX() * 16f, bz = c.pos.getZ() * 16f;
		for (int gz = 0; gz <= N; gz++) {
			for (int gx = 0; gx <= N; gx++) {
				c.depth[gx + gz * (N + 1)] = SnowField.depth(bx + gx, bz + gz, level);
			}
		}
		for (int z = 0; z < N; z++) {
			for (int x = 0; x < N; x++) {
				float d = (c.depth[x + z * (N + 1)] + c.depth[x + 1 + z * (N + 1)]
					+ c.depth[x + (z + 1) * (N + 1)] + c.depth[x + 1 + (z + 1) * (N + 1)]) * 0.25f;
				if (d <= SnowField.MIN_DEPTH) {
					h[x + z * N] = Float.NaN;
				}
			}
		}
	}

	private static int run(float[] h, int x, int z, int dx, int dz, float v) {
		int n = 0;
		while (x >= 0 && x < N && z >= 0 && z < N && h[x + z * N] == v) {
			n++;
			x += dx;
			z += dz;
		}
		return n;
	}

	private static int tiles(int a0, int a1) {
		return Math.max(1, Math.round((a1 - a0) / (float) TILE));
	}

	private static int split(int a0, int a1, int count, int k) {
		return a0 + Math.round((a1 - a0) * (k / (float) count));
	}

	/** Snow height snapped to whole pixels (Minecraft style); NaN when it rounds to nothing. */
	private static float pixelTop(Ctx c, float h, float raw) {
		float px = Math.round((raw - h) * 16f);
		if (c.reveal >= 1f) {
			px = Math.max(1f, px);
		}
		return px <= 0f ? Float.NaN : h + px / 16f;
	}

	private static void emitRect(QuadEmitter e, Ctx c, Material.Baked mat, int x0, int z0, int x1, int z1, float h) {
		int tx = tiles(x0, x1);
		int tz = tiles(z0, z1);
		boolean full = h >= 1f - EPS;
		Quad q = c.q;
		// Snow above a full block sits in the block above's space: light it from there.
		q.light = full ? c.lightAbove : 0;
		q.ao = TriState.DEFAULT;
		float[] k00 = c.k00, k01 = c.k01, k11 = c.k11, k10 = c.k10;
		float[] ty = new float[tx * tz];
		// Flat pixel-high tiles: lumps are whole-pixel steps, never slopes.
		for (int a = 0; a < tx; a++) {
			int ax0 = split(x0, x1, tx, a);
			int ax1 = split(x0, x1, tx, a + 1);
			for (int b = 0; b < tz; b++) {
				int bz0 = split(z0, z1, tz, b);
				int bz1 = split(z0, z1, tz, b + 1);
				corner(c, ax0, bz0, h, k00);
				corner(c, ax0, bz1, h, k01);
				corner(c, ax1, bz1, h, k11);
				corner(c, ax1, bz0, h, k10);
				float top = pixelTop(c, h, (k00[1] + k01[1] + k11[1] + k10[1]) * 0.25f);
				ty[a + b * tx] = top;
				if (Float.isNaN(top)) {
					continue;
				}
				k00[1] = k01[1] = k11[1] = k10[1] = top;
				q.set(0, k00, k00[0], k00[2], -1);
				q.set(1, k01, k01[0], k01[2], -1);
				q.set(2, k11, k11[0], k11[2], -1);
				q.set(3, k10, k10[0], k10[2], -1);
				q.emit(e, mat, 0, 1, 0, Direction.UP, full ? Direction.UP : null);
			}
		}
		// Steps between neighbouring tiles of different height.
		for (int a = 0; a < tx; a++) {
			for (int b = 0; b < tz; b++) {
				float t0 = ty[a + b * tx];
				if (a + 1 < tx) {
					step(e, c, mat, true, split(x0, x1, tx, a + 1), split(z0, z1, tz, b), split(z0, z1, tz, b + 1), h, t0, ty[a + 1 + b * tx]);
				}
				if (b + 1 < tz) {
					step(e, c, mat, false, split(z0, z1, tz, b + 1), split(x0, x1, tx, a), split(x0, x1, tx, a + 1), h, t0, ty[a + (b + 1) * tx]);
				}
			}
		}
		// Walls (and the underside of the overhang) along exposed edges of the rectangle.
		for (int a = 0; a < tx; a++) {
			int s0 = split(x0, x1, tx, a);
			int s1 = split(x0, x1, tx, a + 1);
			wallRun(e, c, mat, Direction.NORTH, s0, s1, z0, h, ty[a]);
			wallRun(e, c, mat, Direction.SOUTH, s0, s1, z1, h, ty[a + (tz - 1) * tx]);
		}
		for (int b = 0; b < tz; b++) {
			int s0 = split(z0, z1, tz, b);
			int s1 = split(z0, z1, tz, b + 1);
			wallRun(e, c, mat, Direction.WEST, s0, s1, x0, h, ty[b * tx]);
			wallRun(e, c, mat, Direction.EAST, s0, s1, x1, h, ty[tx - 1 + b * tx]);
		}
	}

	/**
	 * Vertical step between two tiles that share an edge.
	 *
	 * @param xPlane true when the shared edge is a line of constant x (tiles side by side in x)
	 */
	private static void step(QuadEmitter e, Ctx c, Material.Baked mat, boolean xPlane, int plane, int r0, int r1, float h, float ta, float tb) {
		float a = Float.isNaN(ta) ? h : ta, b = Float.isNaN(tb) ? h : tb;
		if (Math.abs(a - b) < 1e-4f) {
			return;
		}
		// The wall faces the lower tile.
		boolean towardsB = a > b;
		float hi = Math.max(a, b), lo = Math.min(a, b);
		Direction face = xPlane ? (towardsB ? Direction.EAST : Direction.WEST) : (towardsB ? Direction.SOUTH : Direction.NORTH);
		float pl = plane / 16f, s0 = r0 / 16f, s1 = r1 / 16f;
		Quad q = c.q;
		if (xPlane) {
			q.pos(0, pl, hi, s0).pos(1, pl, lo, s0).pos(2, pl, lo, s1).pos(3, pl, hi, s1);
		} else {
			q.pos(0, s0, hi, pl).pos(1, s0, lo, pl).pos(2, s1, lo, pl).pos(3, s1, hi, pl);
		}
		q.uv(0, s0, 0.5f - (hi - h)).uv(1, s0, 0.5f - (lo - h)).uv(2, s1, 0.5f - (lo - h)).uv(3, s1, 0.5f - (hi - h));
		q.col(0, -1).col(1, STEP_SHADE).col(2, STEP_SHADE).col(3, -1);
		q.emit(e, mat, face.getStepX(), 0, face.getStepZ(), face, null);
	}

	/**
	 * Whether the cell continues the same snow at the same base height (a seam to another
	 * rectangle or block). Tile tops are pixel steps, so seams get a plain wall up to our top;
	 * where the neighbour is higher it is hidden inside its snow, where lower it closes the step.
	 */
	private static boolean seam(Ctx c, Direction face, int r, int plane, float h) {
		int outside = face == Direction.NORTH || face == Direction.WEST ? plane - 1 : plane;
		int cx = face.getAxis() == Direction.Axis.Z ? r : outside;
		int cz = face.getAxis() == Direction.Axis.Z ? outside : r;
		float o;
		if (cx >= 0 && cx < N && cz >= 0 && cz < N) {
			o = c.s.h[cx + cz * N];
		} else {
			int dx = Math.floorDiv(cx, N), dz = Math.floorDiv(cz, N);
			ensureNeighbour(c, dx, dz);
			int sl = (dx + 1) + (dz + 1) * 3;
			if (!c.s.nbSnow[sl] || !Float.isNaN(c.s.nbFlat[sl])) {
				return false;
			}
			o = c.s.nb[sl][Math.floorMod(cx, N) + Math.floorMod(cz, N) * N];
		}
		return !Float.isNaN(o) && Math.abs(o - h) < EPS;
	}

	private static boolean edgeExposed(Ctx c, Direction face, int r, int plane, float h) {
		int outside = face == Direction.NORTH || face == Direction.WEST ? plane - 1 : plane;
		return face.getAxis() == Direction.Axis.Z ? cellExposed(c, r, outside, h) : cellExposed(c, outside, r, h);
	}

	/** Emits wall + underside quads for the exposed cells of one tile edge (tile top {@code top}). */
	private static void wallRun(QuadEmitter e, Ctx c, Material.Baked mat, Direction face, int s0, int s1, int plane, float h, float top) {
		if (Float.isNaN(top)) {
			return;
		}
		boolean alongX = face.getAxis() == Direction.Axis.Z;
		float[] ka = c.ka, kb = c.kb;
		boolean cornersRead = false;
		int r = s0;
		while (r < s1) {
			if (!edgeExposed(c, face, r, plane, h)) {
				int r1 = r + 1;
				if (seam(c, face, r, plane, h)) {
					while (r1 < s1 && !edgeExposed(c, face, r1, plane, h) && seam(c, face, r1, plane, h)) {
						r1++;
					}
					step(e, c, mat, !alongX, plane, r, r1, h,
						face == Direction.NORTH || face == Direction.WEST ? h : top,
						face == Direction.NORTH || face == Direction.WEST ? top : h);
				}
				r = r1;
				continue;
			}
			int r1 = r + 1;
			while (r1 < s1 && edgeExposed(c, face, r1, plane, h)) {
				r1++;
			}
			if (!cornersRead) {
				cornersRead = true;
				if (alongX) {
					corner(c, s0, plane, h, ka);
					corner(c, s1, plane, h, kb);
				} else {
					corner(c, plane, s0, h, ka);
					corner(c, plane, s1, h, kb);
				}
			}
			float ta = (r - s0) / (float) (s1 - s0);
			float tb = (r1 - s0) / (float) (s1 - s0);
			float[] pa = c.pa, pb = c.pb;
			for (int i = 0; i < 4; i++) {
				pa[i] = lerp(ka[i], kb[i], ta);
				pb[i] = lerp(ka[i], kb[i], tb);
			}
			pa[1] = pb[1] = top;
			float ya = h - DROP * (pa[3] >= 0.5f ? 1f : 0f);
			float yb = h - DROP * (pb[3] >= 0.5f ? 1f : 0f);
			float aa = alongX ? pa[0] : pa[2];
			float ab = alongX ? pb[0] : pb[2];
			float ua = face == Direction.NORTH || face == Direction.EAST ? 1f - aa : aa;
			float ub = face == Direction.NORTH || face == Direction.EAST ? 1f - ab : ab;
			Quad q = c.q;
			// Vertical wall at the (possibly overhanging) edge.
			q.pos(0, pa[0], pa[1], pa[2]).uv(0, ua, 0.5f - (pa[1] - h)).col(0, -1);
			q.pos(1, pa[0], ya, pa[2]).uv(1, ua, 0.5f - (ya - h)).col(1, BLUE_SHADE);
			q.pos(2, pb[0], yb, pb[2]).uv(2, ub, 0.5f - (yb - h)).col(2, BLUE_SHADE);
			q.pos(3, pb[0], pb[1], pb[2]).uv(3, ub, 0.5f - (pb[1] - h)).col(3, -1);
			q.emit(e, mat, face.getStepX(), 0, face.getStepZ(), face, null);
			// Underside of the overhang, back to the supporting surface's edge.
			if (pa[3] >= 0.5f || pb[3] >= 0.5f) {
				float pl = plane / 16f;
				float ax = alongX ? pa[0] : pl, az = alongX ? pl : pa[2];
				float bx = alongX ? pb[0] : pl, bz = alongX ? pl : pb[2];
				q.pos(0, pa[0], ya, pa[2]).uv(0, ua, 0.6f).col(0, UNDER_SHADE);
				q.pos(1, ax, ya, az).uv(1, ua, 0.65f).col(1, UNDER_SHADE);
				q.pos(2, bx, yb, bz).uv(2, ub, 0.65f).col(2, UNDER_SHADE);
				q.pos(3, pb[0], yb, pb[2]).uv(3, ub, 0.6f).col(3, UNDER_SHADE);
				q.emit(e, mat, 0, -1, 0, Direction.DOWN, null);
			}
			r = r1;
		}
	}

	private static float lerp(float a, float b, float t) {
		return a + (b - a) * t;
	}

	/** Small quad builder that fixes the winding to face a wanted normal before emitting. */
	static final class Quad {
		final float[] x = new float[4], y = new float[4], z = new float[4], u = new float[4], v = new float[4];
		final int[] col = new int[4];

		Quad pos(int i, float px, float py, float pz) {
			x[i] = px;
			y[i] = py;
			z[i] = pz;
			return this;
		}

		Quad uv(int i, float pu, float pv) {
			u[i] = pu;
			v[i] = pv;
			return this;
		}

		Quad col(int i, int c) {
			col[i] = c;
			return this;
		}

		void set(int i, float[] k, float pu, float pv, int c) {
			pos(i, k[0], k[1], k[2]).uv(i, pu, pv).col(i, c);
		}

		/** Minimum light and AO override for the next quads (see {@link #emitCap}). */
		int light;
		TriState ao = TriState.DEFAULT;
		/** Colour multiplier for every vertex (wet snow). */
		int tint = -1;

		void emit(QuadEmitter e, Material.Baked mat, float nx, float ny, float nz, Direction nominal, Direction cull) {
			// Normal from the diagonals' cross product; flip the winding if it faces away.
			float ax = x[2] - x[0], ay = y[2] - y[0], az = z[2] - z[0];
			float bx = x[3] - x[1], by = y[3] - y[1], bz = z[3] - z[1];
			float cx = ay * bz - az * by, cy = az * bx - ax * bz, cz = ax * by - ay * bx;
			if (cx * cx + cy * cy + cz * cz < 1e-12f) {
				return;
			}
			boolean flip = cx * nx + cy * ny + cz * nz < 0;
			for (int i = 0; i < 4; i++) {
				int j = flip ? 3 - i : i;
				e.pos(i, x[j], y[j], z[j]);
				e.uv(i, Math.clamp(u[j], 0f, 1f), Math.clamp(v[j], 0f, 1f));
				e.color(i, tint == -1 ? col[j] : ARGB.multiply(col[j], tint));
			}
			e.nominalFace(nominal);
			e.cullFace(cull);
			e.tintIndex(-1);
			e.lightmap(light, light, light, light);
			e.ambientOcclusion(ao);
			e.materialBake(mat, MutableQuadView.BAKE_NORMALIZED);
			e.emit();
		}
	}

	static void finish(QuadEmitter e, Material.Baked mat, Direction nominal, Direction cull, int c0, int c1, int c2, int c3) {
		e.color(c0, c1, c2, c3);
		e.nominalFace(nominal);
		e.cullFace(cull);
		e.tintIndex(-1);
		e.materialBake(mat, MutableQuadView.BAKE_NORMALIZED);
		e.emit();
	}
}
