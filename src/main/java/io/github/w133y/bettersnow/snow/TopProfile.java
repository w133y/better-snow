package io.github.w133y.bettersnow.snow;

import net.fabricmc.fabric.api.client.renderer.v1.Renderer;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableMesh;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3fc;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The upward-facing silhouette of a block's real model, rasterized to a 16x16 pixel grid.
 * Each cell stores the height of the topmost up-facing model surface over that pixel
 * (NaN when nothing faces up there). Snow is built from this, never from the hitbox.
 *
 * <p>It also lists the model's vertical side faces, so snow can drape over their top edges.
 */
public final class TopProfile {
	/** Snow grid cells per block edge: the snow texture's resolution (16, 32 or 64), see SnowSprites. */
	public static volatile int N = 16;
	public static final int MAX_N = 64;
	public static final TopProfile EMPTY = new TopProfile(nanGrid());

	private static final ConcurrentHashMap<BlockState, TopProfile> CACHE = new ConcurrentHashMap<>();
	private static final ConcurrentHashMap<Float, TopProfile> FLAT = new ConcurrentHashMap<>();

	private final float[] heights;
	/** Grid size this profile was built with. */
	final int n;
	/** Heights rounded to the 1/64 steps snow is built on (NaN where bare). */
	final float[] quant;
	/** Cells on long thin surfaces (fence rails, wall tops) where the wind may blow snow off. */
	final int[] gapCells;
	/** Vertical side faces, {@link #SIDE} floats each: direction, plane, along-min, along-max, top, bottom. */
	public final float[] sides;
	public static final int SIDE = 6;
	public final boolean any;
	public final boolean fullTop;
	public final float maxHeight;

	private TopProfile(float[] heights) {
		this(heights, new float[0]);
	}

	private TopProfile(float[] heights, float[] sides) {
		this.heights = heights;
		this.n = (int) Math.round(Math.sqrt(heights.length));
		this.sides = sides;
		boolean any = false;
		boolean full = true;
		float max = Float.NEGATIVE_INFINITY;
		for (float h : heights) {
			if (Float.isNaN(h)) {
				full = false;
			} else {
				any = true;
				max = Math.max(max, h);
				if (h < 1 - 1e-3f) {
					full = false;
				}
			}
		}
		if (!any) {
			Arrays.fill(heights, Float.NaN);
			full = false;
		}
		this.any = any;
		this.fullTop = full;
		this.maxHeight = any ? max : Float.NaN;
		quant = new float[heights.length];
		for (int i = 0; i < heights.length; i++) {
			quant[i] = Float.isNaN(heights[i]) ? Float.NaN : Math.round(heights[i] * 64f) / 64f;
		}
		gapCells = thinCells(quant, n);
	}

	/**
	 * Cells whose run of equal heights is narrow one way (at most 3 pixels) and long the other
	 * (at least 6): the tops of rails and walls.
	 */
	private static int[] thinCells(float[] h, int n) {
		int[] ex = runs(h, n, 1, n), ez = runs(h, n, n, 1);
		it.unimi.dsi.fastutil.ints.IntArrayList out = new it.unimi.dsi.fastutil.ints.IntArrayList();
		for (int i = 0; i < n * n; i++) {
			if (!Float.isNaN(h[i]) && Math.min(ex[i], ez[i]) <= 3 * n / 16 && Math.max(ex[i], ez[i]) >= 6 * n / 16) {
				out.add(i);
			}
		}
		return out.toIntArray();
	}

	/** Per cell the length of the run of equal heights through it along one axis. */
	private static int[] runs(float[] h, int n, int step, int across) {
		int[] out = new int[n * n];
		for (int line = 0; line < n; line++) {
			int base = line * across;
			for (int a = 0; a < n; ) {
				float v = h[base + a * step];
				int b = a + 1;
				while (b < n && h[base + b * step] == v) {
					b++;
				}
				for (int k = a; k < b; k++) {
					out[base + k * step] = b - a;
				}
				a = b;
			}
		}
		return out;
	}

	/** Height of the topmost up-facing surface over pixel (x, z), or NaN. */
	public float at(int x, int z) {
		return x < n && z < n ? heights[x + z * n] : Float.NaN;
	}

	public static void clearCache() {
		CACHE.clear();
		FLAT.clear();
	}

	/** A flat surface over the whole block at height y (snow inside a host, level with the snow around). */
	public static TopProfile flat(float y) {
		return FLAT.computeIfAbsent(y, k -> {
			float[] h = new float[N * N];
			Arrays.fill(h, k);
			return new TopProfile(h);
		});
	}

	public static TopProfile of(BlockState state, BlockStateModel model) {
		TopProfile p = CACHE.get(state);
		if (p == null) {
			p = compute(state, model);
			CACHE.put(state, p);
		}
		return p;
	}

	private static float[] nanGrid() {
		float[] h = new float[N * N];
		Arrays.fill(h, Float.NaN);
		return h;
	}

	private static TopProfile compute(BlockState state, BlockStateModel model) {
		float[] h = nanGrid();
		FloatArrayList sides = new FloatArrayList();
		try {
			MutableMesh mesh = Renderer.get().mutableMesh();
			model.emitQuads(mesh.emitter(), BlockAndTintGetter.EMPTY, BlockPos.ZERO, state, RandomSource.create(42L), d -> false);
			mesh.forEach(q -> {
				rasterize(q, h);
				side(q, sides);
			});
		} catch (Throwable t) {
			return EMPTY;
		}
		return new TopProfile(h, sides.toFloatArray());
	}

	/** Records an axis-aligned vertical face (a side the snow on top can drape over). */
	private static void side(QuadView q, FloatArrayList out) {
		Vector3fc n = q.faceNormal();
		if (Math.abs(n.y()) > 1e-3f) {
			return;
		}
		Direction d = Direction.getApproximateNearest(n.x(), 0, n.z());
		if (Math.abs(n.x() * d.getStepX() + n.z() * d.getStepZ()) < 0.999f) {
			return;
		}
		boolean alongZ = d.getAxis() == Direction.Axis.X;
		float top = -1, bot = 2, min = 2, max = -1, plane = 0;
		for (int i = 0; i < 4; i++) {
			top = Math.max(top, q.y(i));
			bot = Math.min(bot, q.y(i));
			float a = alongZ ? q.z(i) : q.x(i);
			min = Math.min(min, a);
			max = Math.max(max, a);
			plane += alongZ ? q.x(i) : q.z(i);
		}
		if (top - bot < 1f / 64f || max - min < 1f / 64f) {
			return;
		}
		plane /= 4f;
		// The same face can come twice (grass side overlay): keep one.
		for (int k = 0; k < out.size(); k += SIDE) {
			if (out.getFloat(k) == d.ordinal() && Math.abs(out.getFloat(k + 1) - plane) < 1e-4f && Math.abs(out.getFloat(k + 2) - min) < 1e-4f
				&& Math.abs(out.getFloat(k + 3) - max) < 1e-4f && Math.abs(out.getFloat(k + 4) - top) < 1e-4f) {
				return;
			}
		}
		out.add(d.ordinal());
		out.add(plane);
		out.add(min);
		out.add(max);
		out.add(top);
		out.add(bot);
	}

	private static void rasterize(QuadView q, float[] h) {
		int N = (int) Math.round(Math.sqrt(h.length));
		Vector3fc n = q.faceNormal();
		if (n.y() < 0.5f) {
			return;
		}
		float minX = 1, maxX = 0, minZ = 1, maxZ = 0;
		for (int i = 0; i < 4; i++) {
			minX = Math.min(minX, q.x(i));
			maxX = Math.max(maxX, q.x(i));
			minZ = Math.min(minZ, q.z(i));
			maxZ = Math.max(maxZ, q.z(i));
		}
		if (maxX - minX < 1e-4f || maxZ - minZ < 1e-4f) {
			return;
		}
		int cx0 = Math.max(0, (int) Math.floor(minX * N));
		int cx1 = Math.min(N - 1, (int) Math.ceil(maxX * N) - 1);
		int cz0 = Math.max(0, (int) Math.floor(minZ * N));
		int cz1 = Math.min(N - 1, (int) Math.ceil(maxZ * N) - 1);
		float px = q.x(0), py = q.y(0), pz = q.z(0);
		for (int cz = cz0; cz <= cz1; cz++) {
			float z = (cz + 0.5f) / N;
			for (int cx = cx0; cx <= cx1; cx++) {
				float x = (cx + 0.5f) / N;
				if (!inside(q, x, z)) {
					continue;
				}
				float y = py - (n.x() * (x - px) + n.z() * (z - pz)) / n.y();
				if (y < -1e-3f || y > 1.5f) {
					continue;
				}
				int idx = cx + cz * N;
				if (Float.isNaN(h[idx]) || y > h[idx]) {
					h[idx] = y;
				}
			}
		}
	}

	/** Point-in-convex-quad test on the XZ projection, tolerant of either winding. */
	private static boolean inside(QuadView q, float x, float z) {
		int sign = 0;
		for (int i = 0; i < 4; i++) {
			int j = (i + 1) & 3;
			float ex = q.x(j) - q.x(i);
			float ez = q.z(j) - q.z(i);
			if (Math.abs(ex) < 1e-6f && Math.abs(ez) < 1e-6f) {
				continue;
			}
			float c = ex * (z - q.z(i)) - ez * (x - q.x(i));
			int s = c > 1e-6f ? 1 : c < -1e-6f ? -1 : 0;
			if (s == 0) {
				continue;
			}
			if (sign == 0) {
				sign = s;
			} else if (s != sign) {
				return false;
			}
		}
		return true;
	}
}
