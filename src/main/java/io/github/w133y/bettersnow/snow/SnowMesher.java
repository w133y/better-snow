package io.github.w133y.bettersnow.snow;

import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.core.Noise;
import io.github.w133y.bettersnow.core.SnowField;
import io.github.w133y.bettersnow.virtual.VirtualSnow;
import net.fabricmc.fabric.api.client.renderer.v1.Renderer;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableMesh;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import net.fabricmc.fabric.api.util.TriState;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;

/**
 * Flat (2D) snow on a block's real top surfaces (see {@link TopProfile}).
 *
 * <p>Snow is a texture, not a volume: every 1/16 cell of a top surface is either snow or the
 * block's own texture. In the chunk mesh the block's top quads are cut along the cell grid and
 * each piece is re-emitted with either its original texture or snow, in the very same plane, so
 * nothing floats and nothing z-fights. Along the snowy stretches of a side face's top edge the
 * ragged fringe hangs down, so thin tops (fence rails, posts) still read as snowy from the side.
 * Animations draw the same cells on a live layer a hair above the face instead, appearing and
 * melting pixel by pixel in noise order, the fringe revealing with them.
 */
public final class SnowMesher {
	/** Snow grid cells per block edge (the snow texture's resolution, set on resource reload). */
	private static int N = 16;
	/** Size of one cell in 1/16 block units, for noise that keeps its scale at any grid. */
	private static float cell = 1f;
	private static final float EPS = 1f / 64f;
	/** Live layers lie this far above the face they cover (chunk mesh snow lies in the face). */
	private static final float LIFT = 1f / 256f;
	/** The fringe sits this far out from the side face it covers. */
	private static final float DRAPE_OFFSET = 0.002f;
	/** The fringe's top edge reaches this far above the snow on top (see fringeRun). */
	private static final float DRAPE_LIP = 1f / 128f;
	private static final Direction[] DIRECTIONS = Direction.values();

	private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

	private static final class Scratch {
		final float[] h = new float[TopProfile.MAX_N * TopProfile.MAX_N];
		/** How far each shown cell has settled (0.5..1 while animating, 1 when done). */
		final float[] cov = new float[TopProfile.MAX_N * TopProfile.MAX_N];
		final boolean[] visited = new boolean[TopProfile.MAX_N * TopProfile.MAX_N];
		final float[] depth = new float[(TopProfile.MAX_N + 1) * (TopProfile.MAX_N + 1)];
		final float[] onset = new float[SnowField.GRID * SnowField.GRID];
		final float[] range = new float[2];
		final float[] orig = new float[TopProfile.MAX_N * TopProfile.MAX_N];
		final int[] corner = new int[4];
		/** Snowy cells of each row of the quad being cut, a bit per cell. */
		final long[] rows = new long[TopProfile.MAX_N];
		/** Dust stage of each row's bare cells: three bits, a bit per cell each. */
		final long[] dust0 = new long[TopProfile.MAX_N], dust1 = new long[TopProfile.MAX_N], dust2 = new long[TopProfile.MAX_N];
		/** Dust stage per cell (0 = none), for bare cells; see SnowField#dustStage. */
		final byte[] dust = new byte[TopProfile.MAX_N * TopProfile.MAX_N];
		/** The block has dust on some cell. */
		boolean dusty;
		/** Smooth-onset thresholds of the dust stages (SnowField#dustThresholds). */
		final float[] dustAt = new float[SnowField.DUST_STAGES];
		/** Work out dust at all (the live layer leaves dust to the chunk mesh, see emitLiveDust). */
		boolean wantDust = true;
		final float[] cu = new float[4], cv = new float[4];
		final MutableMesh tops = Renderer.get().mutableMesh();
		final Quad q = new Quad();
		/** The cover was carved by the virtual snow field (a fresh dusting: short drapes). */
		boolean virtual;
		/** Cells are still settling: {@link #cov} holds how far (otherwise every cell is done). */
		boolean revealing;
	}

	private SnowMesher() {
	}

	/** Switches the snow grid (16, 32 or 64 cells per block edge). */
	static void grid(int n) {
		N = n;
		cell = 16f / n;
	}

	/** Per-block orientation of the snow texture (one of 8 rotations/mirrors): no visible tiling. */
	private static int orient(BlockPos pos) {
		return (int) (Noise.hash(pos.getX(), pos.getY(), pos.getZ(), 71) & 7);
	}

	/** Texture u of block point (x, z) under orientation {@code o}. */
	private static float snowU(int o, float x, float z) {
		float u = switch (o & 3) {
			case 1 -> z;
			case 2 -> 1f - x;
			case 3 -> 1f - z;
			default -> x;
		};
		return (o & 4) != 0 ? 1f - u : u;
	}

	/** Texture v of block point (x, z) under orientation {@code o}. */
	private static float snowV(int o, float x, float z) {
		return switch (o & 3) {
			case 1 -> 1f - x;
			case 2 -> 1f - z;
			case 3 -> x;
			default -> z;
		};
	}

	private static float quantize(float v) {
		return Math.round(v * 64f) / 64f;
	}

	/**
	 * How much of the snow has settled at a grid corner during an animation (0..1). Every spot
	 * has its own noise onset, so snow lands in scattered pixels that grow and join up; edges
	 * come last when settling and go first when melting, like real snow.
	 */
	private static float cover(BlockPos pos, float reveal, int gx, int gz, boolean edge) {
		if (reveal >= 1f) {
			return 1f;
		}
		float wx = pos.getX() * 16f + gx * cell, wz = pos.getZ() * 16f + gz * cell;
		float onset = 0.55f * Noise.value2(wx / 4.1f, wz / 4.1f, 301 + pos.getY())
			+ 0.25f * Noise.value2(wx / 1.7f, wz / 1.7f, 302 + pos.getY()) + (edge ? 0.2f : 0f);
		float k = Math.clamp((reveal * 1.45f - onset) / 0.45f, 0f, 1f);
		return k * k * (3f - 2f * k);
	}

	/** Mean settled amount of one cell (its four corners). */
	private static float cellCover(BlockPos pos, float reveal, int x, int z, boolean edge) {
		return (cover(pos, reveal, x, z, edge) + cover(pos, reveal, x + 1, z, edge)
			+ cover(pos, reveal, x, z + 1, edge) + cover(pos, reveal, x + 1, z + 1, edge)) * 0.25f;
	}

	/** Whether a cell was already there before (a fence that gained a rail keeps its old snow). */
	private static boolean kept(TopProfile keep, float[] h, int x, int z) {
		if (keep == null) {
			return false;
		}
		float kh = keep.at(x, z);
		return !Float.isNaN(kh) && quantize(kh) == h[x + z * N];
	}

	/**
	 * Fills {@code h} with the snow cover of a block top: per cell the height of the surface the
	 * snow lies on, NaN where the cell stays bare; {@code cov} with how far each cell has settled.
	 *
	 * @param field carve the cover by the virtual snow field (outside naturally snowy places)
	 */
	private static void mask(BlockAndTintGetter level, BlockPos pos, TopProfile p, float reveal, float fieldLevel, TopProfile keep,
			boolean field, Scratch s) {
		float[] h = s.h;
		// The dust of the block before goes first, whatever happens below.
		if (s.dusty) {
			Arrays.fill(s.dust, 0, s.dust.length, (byte) 0);
			s.dusty = false;
		}
		if (p.n != N) {
			Arrays.fill(h, 0, N * N, Float.NaN); // a profile from before the grid changed: rebuilt shortly
			s.revealing = false;
			s.virtual = false;
			return;
		}
		System.arraycopy(p.quant, 0, h, 0, N * N);
		s.revealing = reveal < 1f;
		if (BetterSnowConfig.get().capGaps) {
			punchGaps(pos, h, p);
		}
		if (field) {
			SnowRules.carveFootprint(level, pos, h, N);
		}
		// Virtual snow lies in patches from the noise field; natural snow (and snow under a
		// host standing in real snow) covers the whole top.
		s.virtual = field && !Climate.naturallySnowy(level, pos) && !SnowRules.groundUnderPhantom(level, pos);
		// Under a high overhang only part of the snow drifts in, in patches from the same field.
		float reach = field ? SnowRules.topReach(level, pos, level.getBlockState(pos)) * SnowRules.warmth(level, pos) : 1f;
		if (s.virtual || reach < 1f) {
			carveByField(pos, h, s, (s.virtual ? (fieldLevel >= 0f ? fieldLevel : VirtualSnow.amount()) : 1f) * reach,
				s.virtual ? SnowRules.leeBias(level, pos) : 0f);
		}
		if (reveal < 1f) {
			Arrays.fill(s.cov, 0, N * N, 1f);
			float[] orig = s.orig;
			System.arraycopy(h, 0, orig, 0, N * N);
			for (int z = 0; z < N; z++) {
				for (int x = 0; x < N; x++) {
					int i = x + z * N;
					if (Float.isNaN(orig[i]) || kept(keep, orig, x, z)) {
						continue;
					}
					boolean edge = bare(orig, x - 1, z) || bare(orig, x + 1, z) || bare(orig, x, z - 1) || bare(orig, x, z + 1);
					float f = cellCover(pos, reveal, x, z, edge);
					if (f < 0.5f) {
						h[i] = Float.NaN;
					}
					s.cov[i] = f;
				}
			}
		}
	}

	/** A bare cell inside the block (the block border is not an edge: snow goes on next door). */
	private static boolean bare(float[] h, int x, int z) {
		return x >= 0 && x < N && z >= 0 && z < N && Float.isNaN(h[x + z * N]);
	}

	/** Remove snow from random stretches of long thin surfaces (fence rails, wall tops, see TopProfile). */
	private static void punchGaps(BlockPos pos, float[] h, TopProfile p) {
		for (int i : p.gapCells) {
			float wx = pos.getX() * 16f + (i % N + 0.5f) * cell;
			float wz = pos.getZ() * 16f + (i / N + 0.5f) * cell;
			if (Noise.value2(wx / 3.1f, wz / 3.1f, 77 + pos.getY() * 5) < 0.2f) {
				h[i] = Float.NaN;
			}
		}
	}

	/**
	 * Virtual snow: drop the cells whose onset the level has not reached. Each cell's onset is the
	 * smooth field at it mixed with the cell's own random value (see SnowField#SPECKLE), at the
	 * pack's resolution, so snow lands as flakes and patch edges are powdery.
	 */
	private static void carveByField(BlockPos pos, float[] h, Scratch s, float level, float bias) {
		float[] on = s.onset;
		// First the cheap bounds: most blocks are surely bare (not even dusted) or surely covered.
		SnowField.onsetRange(pos.getX(), pos.getZ(), s.range);
		float r0 = s.range[0] + bias, r1 = s.range[1] + bias;
		boolean dust = s.wantDust;
		if (!SnowField.coveredAt(SnowField.pixelLow(r0), level) && (!dust || level <= SnowField.dustLevel(r0))) {
			Arrays.fill(h, 0, N * N, Float.NaN);
			return;
		}
		if (SnowField.coveredAt(SnowField.pixelHigh(r1), level)) {
			return;
		}
		SnowField.onsetGrid(pos.getX(), pos.getZ(), on);
		float lo = 1f, hi = 0f;
		for (float v : on) {
			lo = Math.min(lo, v);
			hi = Math.max(hi, v);
		}
		lo += bias;
		hi += bias;
		if (!SnowField.coveredAt(SnowField.pixelLow(lo), level) && (!dust || level <= SnowField.dustLevel(lo))) {
			Arrays.fill(h, 0, N * N, Float.NaN); // no snow and no dust anywhere on this block yet
			return;
		}
		if (SnowField.coveredAt(SnowField.pixelHigh(hi), level)) {
			return; // even the latest pixel is reached: the whole top is covered
		}
		float[] dt = s.dustAt;
		SnowField.dustThresholds(level, dt);
		if (!SnowField.coveredAt(SnowField.pixelLow(lo), level)) {
			// No pixel is covered yet, only dusted: when one dust stage spans the whole block
			// (no stage border crosses it), there is nothing to work out per pixel.
			int stage = dustStage(lo, dt);
			if (stage == dustStage(hi, dt)) {
				for (int i = 0; i < N * N; i++) {
					if (!Float.isNaN(h[i])) {
						h[i] = Float.NaN;
						s.dust[i] = (byte) stage;
					}
				}
				s.dusty = stage > 0;
				return;
			}
		}
		int x0 = pos.getX() * N, z0 = pos.getZ() * N;
		// Per pixel: covered when its onset ((1 - SPECKLE) * smooth + SPECKLE * its random value) is
		// below the cover threshold. The random value only decides in a narrow band, so it is
		// hashed only there; dust stages are thresholds on the smooth onset.
		float t = SnowField.coverThreshold(level), w = 1f - SnowField.SPECKLE, sp = SnowField.SPECKLE;
		for (int z = 0; z < N; z++) {
			for (int x = 0; x < N; x++) {
				int i = x + z * N;
				if (Float.isNaN(h[i])) {
					continue;
				}
				float smooth = SnowField.smoothAtPixel(on, x, z, N) + bias;
				float base = w * smooth;
				boolean covered = base + sp < t || base < t && base + sp * Noise.hash01(x0 + x, N, z0 + z, 509) < t;
				if (!covered) {
					h[i] = Float.NaN;
					if (dust && smooth <= dt[0]) {
						s.dust[i] = (byte) dustStage(smooth, dt);
						s.dusty = true;
					}
				}
			}
		}
	}

	/** Whether the snow at a point of a block top (pixel coords 0..15) is drawn right now. */
	public static boolean coveredAt(BlockAndTintGetter level, BlockPos pos, TopProfile p, int px, int pz) {
		Scratch s = SCRATCH.get();
		float lvl = VirtualSnow.drawnLevel(pos.getX(), pos.getZ());
		mask(level, pos, p, 1f, lvl, null, true, s);
		return !Float.isNaN(s.h[Math.clamp(px, 0, N - 1) + Math.clamp(pz, 0, N - 1) * N]);
	}

	// --- chunk mesh: snow painted into the block's own top faces -----------------------------

	/**
	 * Pushes a transform that takes the block's flat top quads out of the output, so that
	 * {@link #emitTops} can re-emit them cut into snow and bare pieces. Pop it after the block
	 * model has emitted.
	 */
	public static void captureTops(QuadEmitter e) {
		Scratch s = SCRATCH.get();
		s.tops.clear();
		QuadEmitter keep = s.tops.emitter();
		e.pushTransform(q -> {
			if (!flatTop(q)) {
				return true;
			}
			keep.copyFrom(q);
			keep.emit();
			return false;
		});
	}

	/** An upward, axis-aligned rectangle lying in one horizontal plane. */
	private static boolean flatTop(QuadView q) {
		if (q.faceNormal().y() < 0.999f) {
			return false;
		}
		float y = q.y(0);
		for (int i = 1; i < 4; i++) {
			if (Math.abs(q.y(i) - y) > 1e-5f) {
				return false;
			}
		}
		// Every vertex must sit on a corner of the bounding rectangle.
		float x0 = Math.min(Math.min(q.x(0), q.x(1)), Math.min(q.x(2), q.x(3)));
		float x1 = Math.max(Math.max(q.x(0), q.x(1)), Math.max(q.x(2), q.x(3)));
		float z0 = Math.min(Math.min(q.z(0), q.z(1)), Math.min(q.z(2), q.z(3)));
		float z1 = Math.max(Math.max(q.z(0), q.z(1)), Math.max(q.z(2), q.z(3)));
		for (int i = 0; i < 4; i++) {
			boolean xe = Math.abs(q.x(i) - x0) < 1e-5f || Math.abs(q.x(i) - x1) < 1e-5f;
			boolean ze = Math.abs(q.z(i) - z0) < 1e-5f || Math.abs(q.z(i) - z1) < 1e-5f;
			if (!xe || !ze) {
				return false;
			}
		}
		return x1 - x0 > 1e-4f && z1 - z0 > 1e-4f;
	}

	/**
	 * Re-emits the top quads captured by {@link #captureTops}: snowy cells get the snow texture,
	 * the rest keeps the block's own texture, both in the original plane. Then the fringe hangs
	 * over the top edges of the side faces.
	 */
	public static void emitTops(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, TopProfile p, boolean drape) {
		Scratch s = SCRATCH.get();
		Material.Baked mat = SnowSprites.snow;
		mask(level, pos, p, 1f, -1f, null, true, s);
		float[] h = s.h;
		int o = orient(pos);
		int[] corner = s.corner;
		long[] rows = s.rows;
		s.tops.forEach(t -> {
			float y = t.y(0);
			float x0 = 2, x1 = -1, z0 = 2, z1 = -1;
			for (int i = 0; i < 4; i++) {
				x0 = Math.min(x0, t.x(i));
				x1 = Math.max(x1, t.x(i));
				z0 = Math.min(z0, t.z(i));
				z1 = Math.max(z1, t.z(i));
			}
			for (int i = 0; i < 4; i++) {
				corner[i] = (Math.abs(t.x(i) - x1) < 1e-5f ? 1 : 0) | (Math.abs(t.z(i) - z1) < 1e-5f ? 2 : 0);
			}
			int cx0 = Math.round(x0 * N), cx1 = Math.round(x1 * N), cz0 = Math.round(z0 * N), cz1 = Math.round(z1 * N);
			boolean onGrid = Math.abs(cx0 - x0 * N) < 1e-3f && Math.abs(cx1 - x1 * N) < 1e-3f
				&& Math.abs(cz0 - z0 * N) < 1e-3f && Math.abs(cz1 - z1 * N) < 1e-3f;
			float hy = quantize(y);
			if (mat == null || !onGrid || cx1 <= cx0 || cz1 <= cz0) {
				e.copyFrom(t);
				e.emit();
				return;
			}
			// Rows of cells (a bit per snowy cell, two per dust stage): merge runs of the same
			// kind, then identical rows.
			long[] d0 = s.dust0, d1 = s.dust1, d2 = s.dust2;
			byte[] dust = s.dust;
			for (int z = cz0; z < cz1; z++) {
				long bits = 0, b0 = 0, b1 = 0, b2 = 0;
				for (int x = cx0; x < cx1; x++) {
					if (snowy(h, x, z, hy)) {
						bits |= 1L << x;
					} else if (s.dusty) {
						int d = dust[x + z * N];
						b0 |= (long) (d & 1) << x;
						b1 |= (long) (d >> 1 & 1) << x;
						b2 |= (long) (d >> 2 & 1) << x;
					}
				}
				rows[z] = bits;
				d0[z] = b0;
				d1[z] = b1;
				d2[z] = b2;
			}
			for (int z = cz0; z < cz1; ) {
				int zEnd = z + 1;
				while (zEnd < cz1 && rows[zEnd] == rows[z] && d0[zEnd] == d0[z] && d1[zEnd] == d1[z] && d2[zEnd] == d2[z]) {
					zEnd++;
				}
				long row = rows[z], r0 = d0[z], r1 = d1[z], r2 = d2[z];
				for (int x = cx0; x < cx1; ) {
					int kind = kind(row, r0, r1, r2, x);
					int xEnd = x + 1;
					while (xEnd < cx1 && kind(row, r0, r1, r2, xEnd) == kind) {
						xEnd++;
					}
					float ax = x / (float) N, bx = xEnd / (float) N, az = z / (float) N, bz = zEnd / (float) N;
					piece(e, t, s, x0, x1, z0, z1, ax, bx, az, bz, kind == SNOW_KIND ? mat : null, o, 0f);
					if (kind > 0 && kind != SNOW_KIND) {
						piece(e, t, s, x0, x1, z0, z1, ax, bx, az, bz, dustMaterial(pos, kind), o, DUST_LIFT);
					}
					x = xEnd;
				}
				z = zEnd;
			}
		});
		if (drape && mat != null) {
			Quad q = s.q;
			q.light = 0;
			q.ao = TriState.DEFAULT;
			q.tint = -1;
			drape(e, level, pos, p, s, false);
		}
	}

	/** Dust stage of a smooth onset for the thresholds of SnowField#dustThresholds. */
	private static int dustStage(float smooth, float[] dt) {
		int k = 0;
		while (k < dt.length && smooth <= dt[k]) {
			k++;
		}
		return k;
	}

	/**
	 * Whether the block next to a side face hides the face's top edge (at height {@code top}):
	 * a full block does, real snow only as deep as it is (a thin layer in front of a barrel
	 * leaves its top edge, and the snow hanging over it, in view).
	 */
	private static boolean hidden(BlockState next, float top) {
		if (next.isSolidRender()) {
			return true;
		}
		float snow = SnowRules.snowHeight(next);
		return !Float.isNaN(snow) && snow >= top - 1e-3f;
	}

	/** Cell kind in a row: 0 bare, 1..{@link SnowField#DUST_STAGES} dusted, {@link #SNOW_KIND} snow. */
	private static int kind(long row, long d0, long d1, long d2, int x) {
		if ((row >>> x & 1L) != 0) {
			return SNOW_KIND;
		}
		return (int) (d0 >>> x & 1L) | (int) (d1 >>> x & 1L) << 1 | (int) (d2 >>> x & 1L) << 2;
	}

	private static final int SNOW_KIND = 7;
	/** Dust lies this far above the face it is drawn on. */
	private static final float DUST_LIFT = 1f / 512f;

	/** The dust texture of a stage (1..3) for a block (one of two variants). */
	private static Material.Baked dustMaterial(BlockPos pos, int stage) {
		Material.Baked[][] d = SnowSprites.dust;
		return d[stage - 1][(int) (Noise.hash(pos.getX(), pos.getY(), pos.getZ(), 72) & 1)];
	}

	private static boolean snowy(float[] h, int x, int z, float hy) {
		float v = h[x + z * N];
		return !Float.isNaN(v) && Math.abs(v - hy) < EPS;
	}


	/**
	 * A sub-rectangle of a captured quad: either with the quad's own texture coordinates
	 * interpolated, or re-textured with snow (it keeps the face's lighting setup either way).
	 */
	private static void piece(QuadEmitter e, QuadView t, Scratch s, float x0, float x1, float z0, float z1,
			float ax, float bx, float az, float bz, Material.Baked snow, int o, float lift) {
		int[] corner = s.corner;
		float[] cu = s.cu, cv = s.cv;
		for (int i = 0; i < 4; i++) {
			cu[corner[i]] = t.u(i);
			cv[corner[i]] = t.v(i);
		}
		float y = t.y(0) + lift;
		e.copyFrom(t);
		for (int i = 0; i < 4; i++) {
			float px = (corner[i] & 1) != 0 ? bx : ax, pz = (corner[i] & 2) != 0 ? bz : az;
			e.pos(i, px, y, pz);
			if (snow != null) {
				e.uv(i, snowU(o, px, pz), snowV(o, px, pz));
				e.color(i, -1);
			} else {
				float sx = (px - x0) / (x1 - x0), sz = (pz - z0) / (z1 - z0);
				e.uv(i, lerp(lerp(cu[0], cu[1], sx), lerp(cu[2], cu[3], sx), sz), lerp(lerp(cv[0], cv[1], sx), lerp(cv[2], cv[3], sx), sz));
			}
		}
		if (snow != null) {
			e.tintIndex(-1);
			e.materialBake(snow, MutableQuadView.BAKE_NORMALIZED);
			if (lift > 0f) {
				// Dust is see-through (soft, half-transparent grains): the translucent layer.
				e.chunkLayer(ChunkSectionLayer.TRANSLUCENT);
			}
		}
		e.emit();
	}

	// --- fringe: snow hanging over the top edges of side faces -------------------------------

	/** Deepest the fringe hangs below its top edge (the textures are ragged within this). */
	private static final int FRINGE_PX = 11;

	/**
	 * The ragged snow fringe over the top edge of every side face whose top edge carries snowy
	 * cells (from {@code s.h} / {@code s.cov}): only along the snowy stretches of the edge, and
	 * while the cells settle it reveals from the top down one pixel at a time.
	 *
	 * @param lift raise the fringe top by {@link #LIFT} to meet a live layer's top cells
	 */
	private static void drape(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, TopProfile p, Scratch s, boolean lift) {
		Material.Baked[] mats = SnowSprites.fringe;
		if (mats == null || mats[0] == null) {
			return;
		}
		float[] sides = p.sides;
		float[] h = s.h, cov = s.cov;
		Quad q = s.q;
		for (int k = 0; k < sides.length; k += TopProfile.SIDE) {
			Direction d = DIRECTIONS[(int) sides[k]];
			float plane = sides[k + 1], min = sides[k + 2], max = sides[k + 3], top = sides[k + 4], bot = sides[k + 5];
			int step = d.getAxisDirection().getStep();
			boolean border = step > 0 ? plane > 1f - 1e-3f : plane < 1e-3f;
			if (border) {
				BlockState next = level.getBlockState(pos.relative(d));
				if (hidden(next, top)) {
					continue; // the face is hidden
				}
			}
			boolean alongZ = d.getAxis() == Direction.Axis.X;
			int depth = Math.min(FRINGE_PX * N / 16, Math.round((top - bot) * N));
			int seg = SEGMENT * N / 16;
			int row = Math.clamp((int) Math.floor(plane * N - step * 0.5f), 0, N - 1);
			int a0 = Math.clamp((int) Math.floor(min * N + 0.01f), 0, N - 1);
			int a1 = Math.clamp((int) Math.ceil(max * N - 0.01f) - 1, 0, N - 1);
			// World pixel coordinates of this edge line, so the pattern runs on across blocks.
			int base = (alongZ ? pos.getZ() : pos.getX()) * N;
			int line = (alongZ ? pos.getX() : pos.getZ()) * N + Math.round(plane * N);
			int height = pos.getY() * N + Math.round(top * N);
			int shift = (int) Long.remainderUnsigned(Noise.hash(line, height, d.ordinal(), 401), seg);
			int runStart = a0, runLen = -1, runSeg = Integer.MIN_VALUE;
			for (int a = a0; a <= a1 + 1; a++) {
				int len = 0;
				int segId = Math.floorDiv(base + a + shift, seg);
				if (a <= a1) {
					int idx = alongZ ? row + a * N : a + row * N;
					float hv = h[idx];
					if (!Float.isNaN(hv) && Math.abs(hv - top) < 1f / 32f) {
						float settled = s.revealing ? Math.clamp((cov[idx] - 0.5f) * 2f, 0f, 1f) : 1f;
						len = (int) Math.ceil(depth * settled - 1e-3f);
					}
				}
				if (a > a0 && (len != runLen || segId != runSeg)) {
					if (runLen > 0) {
						fringeRun(e, q, mats, s.virtual, d, plane + step * DRAPE_OFFSET, Math.max(min, runStart / (float) N),
							Math.min(max, a / (float) N), Math.max(bot, top - runLen / (float) N), top + (lift ? LIFT : 0f), top, border,
							base, runSeg, seg, line, height, shift);
					}
					runStart = a;
				}
				runLen = len;
				runSeg = segId;
			}
		}
	}

	/** Fringe pieces change every few pixels along an edge: variant, mirror and offsets come from noise. */
	private static final int SEGMENT = 5;

	/**
	 * One stretch of fringe inside a segment. Each segment picks its own texture variant, mirrors
	 * it or not, and starts at a random column and a random 0-2 pixel depth into the texture, so
	 * long edges never show the same pattern twice.
	 */
	private static void fringeRun(QuadEmitter e, Quad q, Material.Baked[] mats, boolean fresh, Direction d, float plane, float a0, float a1,
			float y0, float y1, float top, boolean border, int base, int seg, int segLen, int line, int height, int shift) {
		if (a1 - a0 < 1e-4f || y1 - y0 < 1e-4f) {
			return;
		}
		long r = Noise.hash(seg, line * 31 + height, d.ordinal(), 409);
		// A fresh dusting of virtual snow uses the two shallow fringes and hangs thinner.
		int variant = fresh ? ((r & 1) == 0 ? 0 : 3) : (int) Long.remainderUnsigned(r, mats.length);
		boolean mirror = (r & 8) != 0;
		int uStart = (int) Long.remainderUnsigned(r >>> 8, N - segLen + 1);
		float vShift = (fresh ? 1 + (r >>> 20 & 1) : Long.remainderUnsigned(r >>> 20, 3)) / 16f;
		int segStart = seg * segLen - shift - base;
		boolean alongZ = d.getAxis() == Direction.Axis.X;
		float v0 = vShift + Math.max(0f, top - y1), v1 = vShift + (top - y0);
		// Pushed out from the face, a top edge exactly at the snow's height would leave a hairline
		// gap under the snow seen from above: reach a hair over it.
		float yTop = y1 >= top - 1e-4f ? y1 + DRAPE_LIP : y1;
		for (int i = 0; i < 4; i++) {
			float a = i < 2 ? a0 : a1;
			boolean low = i == 1 || i == 2;
			float u = (uStart + a * N - segStart) / N;
			q.pos(i, alongZ ? plane : a, low ? y0 : yTop, alongZ ? a : plane).uv(i, mirror ? 1f - u : u, low ? v1 : v0).col(i, -1);
		}
		q.emit(e, mats[variant], d.getStepX(), 0, d.getStepZ(), d, border ? d : null);
	}

	/**
	 * Fringe under real snow lying on top of a block (the block below a snow layer): every edge
	 * at the full top height carries snow.
	 */
	public static void emitDrapeUnder(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, TopProfile p) {
		Scratch s = SCRATCH.get();
		for (int i = 0; i < N * N; i++) {
			float v = p.at(i % N, i / N);
			s.h[i] = !Float.isNaN(v) && v > 1f - EPS ? 1f : Float.NaN;
		}
		s.revealing = false;
		s.virtual = false;
		Quad q = s.q;
		q.light = 0;
		q.ao = TriState.DEFAULT;
		q.tint = -1;
		drape(e, level, pos, p, s, false);
	}

	// --- live layers: snow cells a hair above the face -------------------------------------

	/**
	 * Snow cells of a block top as flat quads just above the faces, with their fringe (animation
	 * and live virtual snow layers).
	 *
	 * @param reveal     how much of the snow has settled, 1 = all
	 * @param wet        0..1, melting snow turns wet and greyer
	 * @param fieldLevel virtual snow level to shape the cover with, or -1 for the current one
	 * @param keep       cells present in this profile are already settled (only new parts animate)
	 * @param field      carve the cover by the virtual snow field where it applies
	 * @param withDrape  also hang the fringe over the side faces' top edges
	 */
	public static void emitCap(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, TopProfile p, float reveal, float wet, float fieldLevel,
			TopProfile keep, boolean field, boolean withDrape) {
		emitCap(e, level, pos, p, reveal, wet, fieldLevel, keep, field, withDrape, true);
	}

	/** @param dust draw dust on the bare cells too (the live layer leaves it to the chunk mesh) */
	public static void emitCap(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, TopProfile p, float reveal, float wet, float fieldLevel,
			TopProfile keep, boolean field, boolean withDrape, boolean dust) {
		Material.Baked mat = SnowSprites.snow;
		if (mat == null || reveal <= 0f) {
			return;
		}
		Scratch s = SCRATCH.get();
		s.wantDust = dust;
		mask(level, pos, p, Math.min(reveal, 1f), fieldLevel, keep, field, s);
		s.wantDust = true;
		Quad q = s.q;
		q.tint = wet > 0f ? ARGB.srgbLerp(Math.min(1f, wet), -1, 0xFFA9B4BF) : -1;
		q.ao = TriState.DEFAULT;
		BlockPos up = pos.above();
		int lightAbove = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, up), level.getBrightness(LightLayer.SKY, up));
		float[] h = s.h;
		int o = orient(pos);
		boolean[] visited = s.visited;
		Arrays.fill(visited, 0, N * N, false);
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
				// Snow on a full block top sits in the block above's space: light it from there.
				q.light = hv >= 1f - EPS ? lightAbove : 0;
				float y = hv + LIFT, ax = x / (float) N, bx = x1 / (float) N, az = z / (float) N, bz = z1 / (float) N;
				q.pos(0, ax, y, az).uv(0, snowU(o, ax, az), snowV(o, ax, az)).col(0, -1);
				q.pos(1, ax, y, bz).uv(1, snowU(o, ax, bz), snowV(o, ax, bz)).col(1, -1);
				q.pos(2, bx, y, bz).uv(2, snowU(o, bx, bz), snowV(o, bx, bz)).col(2, -1);
				q.pos(3, bx, y, az).uv(3, snowU(o, bx, az), snowV(o, bx, az)).col(3, -1);
				q.emit(e, mat, 0, 1, 0, Direction.UP, null);
				// Lifted by LIFT, the snow would leave a hairline gap over the block's own top
				// edge, showing the block's top through it from the side: close it on the
				// block borders that are open to view.
				if (ax == 0f) {
					lip(e, level, pos, q, mat, Direction.WEST, az, bz, hv, y);
				}
				if (bx == 1f) {
					lip(e, level, pos, q, mat, Direction.EAST, az, bz, hv, y);
				}
				if (az == 0f) {
					lip(e, level, pos, q, mat, Direction.NORTH, ax, bx, hv, y);
				}
				if (bz == 1f) {
					lip(e, level, pos, q, mat, Direction.SOUTH, ax, bx, hv, y);
				}
			}
		}
		if (s.dusty && SnowSprites.dust[0][0] != null) {
			emitDust(e, pos, p, s, q, o, lightAbove);
		}
		if (withDrape && BetterSnowConfig.get().fringe) {
			q.light = 0;
			drape(e, level, pos, p, s, true);
		}
	}

	/**
	 * A strip of snow from {@code y0} up to {@code y1} along the block border on side d (from
	 * {@code a0} to {@code a1} along it), unless a full block next to it hides that border.
	 */
	private static void lip(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, Quad q, Material.Baked mat, Direction d,
			float a0, float a1, float y0, float y1) {
		if (level.getBlockState(pos.relative(d)).isSolidRender()) {
			return;
		}
		boolean alongZ = d.getAxis() == Direction.Axis.X;
		float plane = d.getAxisDirection().getStep() > 0 ? 1f : 0f;
		float[] as = {a0, a0, a1, a1}, ys = {y1, y0, y0, y1};
		for (int i = 0; i < 4; i++) {
			q.pos(i, alongZ ? plane : as[i], ys[i], alongZ ? as[i] : plane).uv(i, as[i], 1f - ys[i]).col(i, -1);
		}
		q.emit(e, mat, d.getStepX(), 0, d.getStepZ(), d, d);
	}

	/** Plastered snow sits this far out from the face (the fringe, further out, covers it). */
	private static final float PLASTER_OFFSET = 0.001f;

	/**
	 * Snow plastered on the faces a wind blew it against: snow grains (the dust textures) over the
	 * side faces of the block that face into the wind {@code dir}, as thick as {@code stage}.
	 */
	public static void emitPlaster(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, TopProfile p, int stage, int[] dir) {
		if (stage <= 0 || SnowSprites.dust[0][0] == null) {
			return;
		}
		Material.Baked mat = dustMaterial(pos, stage);
		Quad q = SCRATCH.get().q;
		q.light = 0;
		q.ao = TriState.DEFAULT;
		q.tint = -1;
		float[] sides = p.sides;
		for (int k = 0; k < sides.length; k += TopProfile.SIDE) {
			Direction d = DIRECTIONS[(int) sides[k]];
			if (d.getStepX() * dir[0] + d.getStepZ() * dir[1] >= 0) {
				continue; // not facing the wind
			}
			float plane = sides[k + 1], min = sides[k + 2], max = sides[k + 3], top = sides[k + 4], bot = sides[k + 5];
			int step = d.getAxisDirection().getStep();
			boolean border = step > 0 ? plane > 1f - 1e-3f : plane < 1e-3f;
			if (border) {
				BlockState next = level.getBlockState(pos.relative(d));
				if (hidden(next, top)) {
					continue; // the face is hidden
				}
			}
			float o = plane + step * PLASTER_OFFSET;
			boolean alongZ = d.getAxis() == Direction.Axis.X;
			boolean flipU = d == Direction.NORTH || d == Direction.EAST;
			float[] as = {min, min, max, max}, ys = {top, bot, bot, top};
			for (int i = 0; i < 4; i++) {
				float a = as[i], y = ys[i];
				q.pos(i, alongZ ? o : a, y, alongZ ? a : o).uv(i, flipU ? 1f - a : a, 1f - y).col(i, -1);
			}
			q.layer = ChunkSectionLayer.TRANSLUCENT;
			q.emit(e, mat, d.getStepX(), 0, d.getStepZ(), d, border ? d : null);
			q.layer = null;
		}
	}

	/**
	 * Dust for a block whose snow is drawn live (see VirtualSnow): dust changes only in a few
	 * stages, so it stays in the chunk mesh (at the meshed level) instead of being redrawn every
	 * frame with the live snow.
	 */
	public static void emitLiveDust(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, TopProfile p) {
		if (SnowSprites.dust[0][0] == null) {
			return;
		}
		Scratch s = SCRATCH.get();
		mask(level, pos, p, 1f, -1f, null, true, s);
		// Cells covered at the meshed level get the densest dust: the live snow above hides it,
		// and while the snow melts (the live level below the meshed one) the ground under the
		// shrinking patch is dusted, not bare.
		float[] h = s.h;
		for (int i = 0; i < N * N; i++) {
			if (!Float.isNaN(h[i])) {
				s.dust[i] = (byte) SnowField.DUST_STAGES;
				s.dusty = true;
			}
		}
		if (s.dusty) {
			BlockPos up = pos.above();
			s.q.tint = -1;
			s.q.ao = TriState.DEFAULT;
			emitDust(e, pos, p, s, s.q, orient(pos), LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, up), level.getBrightness(LightLayer.SKY, up)));
		}
	}

	/** Dust over the bare cells of a live cap: rectangles of one stage, on the block's own top. */
	private static void emitDust(QuadEmitter e, BlockPos pos, TopProfile p, Scratch s, Quad q, int o, int lightAbove) {
		byte[] dust = s.dust;
		float[] top = p.quant;
		boolean[] visited = s.visited;
		Arrays.fill(visited, 0, N * N, false);
		for (int z = 0; z < N; z++) {
			for (int x = 0; x < N; x++) {
				int i = x + z * N;
				int d = dust[i];
				if (visited[i] || d == 0 || Float.isNaN(top[i])) {
					continue;
				}
				float hv = top[i];
				int x1 = x + 1;
				while (x1 < N && !visited[x1 + z * N] && dust[x1 + z * N] == d && top[x1 + z * N] == hv) {
					x1++;
				}
				int z1 = z + 1;
				outer:
				while (z1 < N) {
					for (int xx = x; xx < x1; xx++) {
						int j = xx + z1 * N;
						if (visited[j] || dust[j] != d || top[j] != hv) {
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
				q.light = hv >= 1f - EPS ? lightAbove : 0;
				// Below lifted snow (hv + LIFT), above the face: never in the same plane as either.
				float y = hv + LIFT * 0.5f, ax = x / (float) N, bx = x1 / (float) N, az = z / (float) N, bz = z1 / (float) N;
				q.pos(0, ax, y, az).uv(0, snowU(o, ax, az), snowV(o, ax, az)).col(0, -1);
				q.pos(1, ax, y, bz).uv(1, snowU(o, ax, bz), snowV(o, ax, bz)).col(1, -1);
				q.pos(2, bx, y, bz).uv(2, snowU(o, bx, bz), snowV(o, bx, bz)).col(2, -1);
				q.pos(3, bx, y, az).uv(3, snowU(o, bx, az), snowV(o, bx, az)).col(3, -1);
				q.layer = ChunkSectionLayer.TRANSLUCENT;
				q.emit(e, dustMaterial(pos, d), 0, 1, 0, Direction.UP, null);
				q.layer = null;
			}
		}
	}

	/** One flat snow sheet over the whole block at height y (snow inside a host, see SnowRules#phantomHeight). */
	public static void emitPlane(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, float y) {
		Material.Baked mat = SnowSprites.snow;
		if (mat == null) {
			return;
		}
		Quad q = SCRATCH.get().q;
		q.light = 0;
		q.tint = -1;
		q.ao = TriState.DEFAULT;
		int o = orient(pos);
		q.pos(0, 0, y, 0).uv(0, snowU(o, 0, 0), snowV(o, 0, 0)).col(0, -1);
		q.pos(1, 0, y, 1).uv(1, snowU(o, 0, 1), snowV(o, 0, 1)).col(1, -1);
		q.pos(2, 1, y, 1).uv(2, snowU(o, 1, 1), snowV(o, 1, 1)).col(2, -1);
		q.pos(3, 1, y, 0).uv(3, snowU(o, 1, 0), snowV(o, 1, 0)).col(3, -1);
		q.emit(e, mat, 0, 1, 0, Direction.UP, null);
		// Sides wherever the snow does not go on at this height (no snow layer as deep next to
		// it, no host standing in the same snow): the sheet ends like a snow layer, not as a
		// cut-off edge with the host showing under it.
		for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockPos np = pos.relative(d);
			BlockState n = level.getBlockState(np);
			float bottom = 0f;
			float nh = SnowRules.snowHeight(n);
			if (!Float.isNaN(nh)) {
				if (nh >= y - 1e-4f) {
					continue;
				}
				bottom = nh;
			} else if (n.isSolidRender()) {
				continue; // hidden
			} else if (SnowRules.isPhantomHost(n) && SnowRules.phantomAt(level, np, n)
				&& Math.abs(SnowRules.phantomHeight(level, np) - y) < 1e-3f) {
				continue; // the same snow goes on through the next host
			}
			boolean alongZ = d.getAxis() == Direction.Axis.X;
			float plane = d.getAxisDirection().getStep() > 0 ? 1f : 0f;
			boolean flipU = d == Direction.NORTH || d == Direction.EAST;
			float[] as = {0f, 0f, 1f, 1f}, ys = {y, bottom, bottom, y};
			for (int i = 0; i < 4; i++) {
				float a = as[i];
				q.pos(i, alongZ ? plane : a, ys[i], alongZ ? a : plane).uv(i, flipU ? 1f - a : a, 1f - ys[i]).col(i, -1);
			}
			q.emit(e, mat, d.getStepX(), 0, d.getStepZ(), d, null);
		}
	}

	private static float lerp(float a, float b, float t) {
		return a + (b - a) * t;
	}

	/** Small quad builder that fixes the winding to face a wanted normal before emitting. */
	static final class Quad {
		final float[] x = new float[4], y = new float[4], z = new float[4], u = new float[4], v = new float[4];
		final int[] col = new int[4];
		/** Minimum light and AO override for the next quads. */
		int light;
		TriState ao = TriState.DEFAULT;
		/** Colour multiplier for every vertex (wet snow). */
		int tint = -1;
		/** Chunk layer for the next quads, or null for the material's own. */
		ChunkSectionLayer layer;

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
			if (layer != null) {
				e.chunkLayer(layer);
			}
			e.emit();
		}
	}
}
