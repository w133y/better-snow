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
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.LightLayer;

import java.util.Arrays;

/**
 * Flat (2D) snow on a block's real top surfaces (see {@link TopProfile}).
 *
 * <p>Snow is a texture, not a volume: every 1/16 cell of a top surface is either snow or the
 * block's own texture. In the chunk mesh the block's top quads are cut along the cell grid and
 * each piece is re-emitted with either its original texture or snow, in the very same plane, so
 * nothing floats and nothing z-fights. Animations draw the snow cells on a live layer a hair
 * above the face instead, appearing and melting pixel by pixel in noise order.
 */
public final class SnowMesher {
	private static final int N = TopProfile.N;
	private static final float EPS = 1f / 64f;
	/** Live layers lie this far above the face they cover (chunk mesh snow lies in the face). */
	private static final float LIFT = 1f / 256f;

	private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

	private static final class Scratch {
		final float[] h = new float[N * N];
		final boolean[] visited = new boolean[N * N];
		final float[] depth = new float[(N + 1) * (N + 1)];
		final MutableMesh tops = Renderer.get().mutableMesh();
		final Quad q = new Quad();
	}

	private SnowMesher() {
	}

	private static float quantize(float v) {
		return Math.round(v * 64f) / 64f;
	}

	/**
	 * How much of the snow has settled at a grid corner during an animation (0..1). Every spot
	 * has its own noise onset, so snow lands in scattered pixels that grow and join up; edges
	 * come last when settling and go first when melting, like real snow.
	 */
	private static float cover(BlockPos pos, float reveal, TopProfile keep, float[] h, int gx, int gz, boolean edge) {
		if (reveal >= 1f) {
			return 1f;
		}
		if (keep != null) {
			for (int k = 0; k < 4; k++) {
				int cx = gx - 1 + (k & 1), cz = gz - 1 + (k >> 1);
				if (cx >= 0 && cx < N && cz >= 0 && cz < N) {
					float kh = keep.at(cx, cz);
					if (!Float.isNaN(kh) && quantize(kh) == h[cx + cz * N]) {
						return 1f;
					}
				}
			}
		}
		float wx = pos.getX() * 16f + gx, wz = pos.getZ() * 16f + gz;
		float onset = 0.55f * Noise.value2(wx / 4.1f, wz / 4.1f, 301 + pos.getY())
			+ 0.25f * Noise.value2(wx / 1.7f, wz / 1.7f, 302 + pos.getY()) + (edge ? 0.2f : 0f);
		float k = Math.clamp((reveal * 1.45f - onset) / 0.45f, 0f, 1f);
		return k * k * (3f - 2f * k);
	}

	/**
	 * Fills {@code h} with the snow cover of a block top: per cell the height of the surface the
	 * snow lies on, NaN where the cell stays bare.
	 */
	private static void mask(BlockAndTintGetter level, BlockPos pos, TopProfile p, float reveal, float fieldLevel, TopProfile keep, Scratch s) {
		float[] h = s.h;
		for (int i = 0; i < N * N; i++) {
			float v = p.at(i % N, i / N);
			h[i] = Float.isNaN(v) ? Float.NaN : quantize(v);
		}
		if (BetterSnowConfig.get().capGaps) {
			punchGaps(pos, h);
		}
		// Virtual snow lies in patches from the noise field; natural snow (and snow under a
		// host standing in real snow) covers the whole top.
		if (!Climate.naturallySnowy(level, pos) && !SnowRules.groundUnderPhantom(level, pos)) {
			carveByField(pos, h, s.depth, fieldLevel >= 0f ? fieldLevel : VirtualSnow.amount());
		}
		if (reveal < 1f) {
			float[] orig = h.clone();
			for (int z = 0; z < N; z++) {
				for (int x = 0; x < N; x++) {
					if (Float.isNaN(orig[x + z * N])) {
						continue;
					}
					boolean edge = bare(orig, x - 1, z) || bare(orig, x + 1, z) || bare(orig, x, z - 1) || bare(orig, x, z + 1);
					float f = (cover(pos, reveal, keep, orig, x, z, edge) + cover(pos, reveal, keep, orig, x + 1, z, edge)
						+ cover(pos, reveal, keep, orig, x, z + 1, edge) + cover(pos, reveal, keep, orig, x + 1, z + 1, edge)) * 0.25f;
					if (f < 0.5f) {
						h[x + z * N] = Float.NaN;
					}
				}
			}
		}
	}

	/** A bare cell inside the block (the block border is not an edge: snow goes on next door). */
	private static boolean bare(float[] h, int x, int z) {
		return x >= 0 && x < N && z >= 0 && z < N && Float.isNaN(h[x + z * N]);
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
	private static void carveByField(BlockPos pos, float[] h, float[] depth, float level) {
		float bx = pos.getX() * 16f, bz = pos.getZ() * 16f;
		for (int gz = 0; gz <= N; gz++) {
			for (int gx = 0; gx <= N; gx++) {
				depth[gx + gz * (N + 1)] = SnowField.depth(bx + gx, bz + gz, level);
			}
		}
		for (int z = 0; z < N; z++) {
			for (int x = 0; x < N; x++) {
				float d = (depth[x + z * (N + 1)] + depth[x + 1 + z * (N + 1)]
					+ depth[x + (z + 1) * (N + 1)] + depth[x + 1 + (z + 1) * (N + 1)]) * 0.25f;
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

	/** Whether the snow at a point of a block top (pixel coords 0..15) is drawn right now. */
	public static boolean coveredAt(BlockAndTintGetter level, BlockPos pos, TopProfile p, int px, int pz) {
		Scratch s = SCRATCH.get();
		float lvl = VirtualSnow.drawnLevel(pos.getX(), pos.getZ());
		mask(level, pos, p, 1f, lvl, null, s);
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
	 * the rest keeps the block's own texture, both in the original plane.
	 */
	public static void emitTops(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, TopProfile p) {
		Scratch s = SCRATCH.get();
		Material.Baked mat = SnowSprites.snow;
		mask(level, pos, p, 1f, -1f, null, s);
		Quad q = s.q;
		q.light = 0;
		q.ao = TriState.DEFAULT;
		q.tint = -1;
		float[] h = s.h;
		s.tops.forEach(t -> {
			float y = t.y(0);
			int[] corner = new int[4];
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
			// Rows of cells: merge runs of the same kind, then rows of identical runs.
			for (int z = cz0; z < cz1; ) {
				int zEnd = z + 1;
				while (zEnd < cz1 && sameRow(h, z, zEnd, cx0, cx1, hy)) {
					zEnd++;
				}
				for (int x = cx0; x < cx1; ) {
					boolean snow = snowy(h, x, z, hy);
					int xEnd = x + 1;
					while (xEnd < cx1 && snowy(h, xEnd, z, hy) == snow) {
						xEnd++;
					}
					float ax = x / (float) N, bx = xEnd / (float) N, az = z / (float) N, bz = zEnd / (float) N;
					if (snow) {
						q.pos(0, ax, y, az).uv(0, ax, az).col(0, -1);
						q.pos(1, ax, y, bz).uv(1, ax, bz).col(1, -1);
						q.pos(2, bx, y, bz).uv(2, bx, bz).col(2, -1);
						q.pos(3, bx, y, az).uv(3, bx, az).col(3, -1);
						q.emit(e, mat, 0, 1, 0, Direction.UP, t.cullFace());
					} else {
						piece(e, t, corner, x0, x1, z0, z1, ax, bx, az, bz);
					}
					x = xEnd;
				}
				z = zEnd;
			}
		});
	}

	private static boolean snowy(float[] h, int x, int z, float hy) {
		float v = h[x + z * N];
		return !Float.isNaN(v) && Math.abs(v - hy) < EPS;
	}

	private static boolean sameRow(float[] h, int za, int zb, int x0, int x1, float hy) {
		for (int x = x0; x < x1; x++) {
			if (snowy(h, x, za, hy) != snowy(h, x, zb, hy)) {
				return false;
			}
		}
		return true;
	}

	/** A sub-rectangle of a captured quad with its texture coordinates interpolated. */
	private static void piece(QuadEmitter e, QuadView t, int[] corner, float x0, float x1, float z0, float z1,
			float ax, float bx, float az, float bz) {
		float[] cu = new float[4], cv = new float[4];
		for (int i = 0; i < 4; i++) {
			cu[corner[i]] = t.u(i);
			cv[corner[i]] = t.v(i);
		}
		float y = t.y(0);
		e.copyFrom(t);
		for (int i = 0; i < 4; i++) {
			float px = (corner[i] & 1) != 0 ? bx : ax, pz = (corner[i] & 2) != 0 ? bz : az;
			float sx = (px - x0) / (x1 - x0), sz = (pz - z0) / (z1 - z0);
			float u = lerp(lerp(cu[0], cu[1], sx), lerp(cu[2], cu[3], sx), sz);
			float v = lerp(lerp(cv[0], cv[1], sx), lerp(cv[2], cv[3], sx), sz);
			e.pos(i, px, y, pz);
			e.uv(i, u, v);
		}
		e.emit();
	}

	// --- live layers: snow cells a hair above the face -------------------------------------

	/**
	 * Snow cells of a block top as flat quads just above the faces (animation and live
	 * virtual snow layers).
	 *
	 * @param reveal     how much of the snow has settled, 1 = all
	 * @param wet        0..1, melting snow turns wet and greyer
	 * @param fieldLevel virtual snow level to shape the cover with, or -1 for the current one
	 * @param keep       cells present in this profile are already settled (only new parts animate)
	 */
	public static void emitCap(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, TopProfile p, float reveal, float wet, float fieldLevel, TopProfile keep) {
		Material.Baked mat = SnowSprites.snow;
		if (mat == null || reveal <= 0f) {
			return;
		}
		Scratch s = SCRATCH.get();
		mask(level, pos, p, Math.min(reveal, 1f), fieldLevel, keep, s);
		Quad q = s.q;
		q.tint = wet > 0f ? ARGB.srgbLerp(Math.min(1f, wet), -1, 0xFFA9B4BF) : -1;
		q.ao = TriState.DEFAULT;
		BlockPos up = pos.above();
		int lightAbove = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, up), level.getBrightness(LightLayer.SKY, up));
		float[] h = s.h;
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
				// Snow on a full block top sits in the block above's space: light it from there.
				q.light = hv >= 1f - EPS ? lightAbove : 0;
				float y = hv + LIFT, ax = x / (float) N, bx = x1 / (float) N, az = z / (float) N, bz = z1 / (float) N;
				q.pos(0, ax, y, az).uv(0, ax, az).col(0, -1);
				q.pos(1, ax, y, bz).uv(1, ax, bz).col(1, -1);
				q.pos(2, bx, y, bz).uv(2, bx, bz).col(2, -1);
				q.pos(3, bx, y, az).uv(3, bx, az).col(3, -1);
				q.emit(e, mat, 0, 1, 0, Direction.UP, null);
			}
		}
	}

	/** One flat snow sheet over the whole block at height y (snow inside a host, see SnowRules#phantomHeight). */
	public static void emitPlane(QuadEmitter e, float y) {
		Material.Baked mat = SnowSprites.snow;
		if (mat == null) {
			return;
		}
		Quad q = SCRATCH.get().q;
		q.light = 0;
		q.tint = -1;
		q.ao = TriState.DEFAULT;
		q.pos(0, 0, y, 0).uv(0, 0, 0).col(0, -1);
		q.pos(1, 0, y, 1).uv(1, 0, 1).col(1, -1);
		q.pos(2, 1, y, 1).uv(2, 1, 1).col(2, -1);
		q.pos(3, 1, y, 0).uv(3, 1, 0).col(3, -1);
		q.emit(e, mat, 0, 1, 0, Direction.UP, null);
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
			e.emit();
		}
	}
}
