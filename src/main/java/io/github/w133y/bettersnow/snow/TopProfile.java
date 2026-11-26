package io.github.w133y.bettersnow.snow;

import net.fabricmc.fabric.api.client.renderer.v1.Renderer;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableMesh;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3fc;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The upward-facing silhouette of a block's real model, rasterized to a 16x16 pixel grid.
 * Each cell stores the height of the topmost up-facing model surface over that pixel
 * (NaN when nothing faces up there). Snow is built from this, never from the hitbox.
 */
public final class TopProfile {
	public static final int N = 16;
	public static final TopProfile EMPTY = new TopProfile(nanGrid());

	private static final ConcurrentHashMap<BlockState, TopProfile> CACHE = new ConcurrentHashMap<>();

	private final float[] heights;
	public final boolean any;
	public final boolean fullTop;
	public final float maxHeight;

	private TopProfile(float[] heights) {
		this.heights = heights;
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
	}

	/** Height of the topmost up-facing surface over pixel (x, z), or NaN. */
	public float at(int x, int z) {
		return heights[x + z * N];
	}

	public static void clearCache() {
		CACHE.clear();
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
		try {
			MutableMesh mesh = Renderer.get().mutableMesh();
			model.emitQuads(mesh.emitter(), BlockAndTintGetter.EMPTY, BlockPos.ZERO, state, RandomSource.create(42L), d -> false);
			mesh.forEach(q -> rasterize(q, h));
		} catch (Throwable t) {
			return EMPTY;
		}
		return new TopProfile(h);
	}

	private static void rasterize(QuadView q, float[] h) {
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
