package io.github.w133y.bettersnow.snow;

import io.github.w133y.bettersnow.core.Noise;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadTransform;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;

/**
 * Ragged snow fringe hanging from snowy top edges down the side faces of the real model.
 * Side quads are captured while the block model emits, then re-emitted as cutout overlays
 * pushed a hair outwards, so the fringe follows posts, rails, steps and so on exactly.
 */
public final class Fringe {
	private static final float OFFSET = 0.002f;
	/**
	 * The fringe's top edge reaches this far up over the bottom of the snow above it. Pushed outwards by
	 * {@link #OFFSET}, an edge exactly at the top would leave a hairline gap under the snow
	 * layer's side when seen from above, showing the dark block face through it.
	 */
	private static final float LIP = 1f / 128f;
	private static final int MAX = 96;
	private static final ThreadLocal<Collector> COLLECTOR = ThreadLocal.withInitial(Collector::new);

	private Fringe() {
	}

	public static Collector collector() {
		Collector c = COLLECTOR.get();
		c.count = 0;
		c.passThrough = true;
		return c;
	}

	/** Records horizontal-facing quads while letting them pass through unchanged. */
	public static final class Collector implements QuadTransform {
		final float[] pos = new float[MAX * 12];
		final Direction[] face = new Direction[MAX];
		final Direction[] cull = new Direction[MAX];
		int count;
		/** When false the captured quads are dropped from the output (decoration-only snapshots). */
		boolean passThrough = true;

		@Override
		public boolean transform(MutableQuadView q) {
			if (count >= MAX) {
				return passThrough;
			}
			Vector3fc n = q.faceNormal();
			if (Math.abs(n.y()) > 0.2f) {
				return passThrough;
			}
			Direction d = Direction.getApproximateNearest(n.x(), 0, n.z());
			int base = count * 12;
			for (int i = 0; i < 4; i++) {
				pos[base + i * 3] = q.x(i);
				pos[base + i * 3 + 1] = q.y(i);
				pos[base + i * 3 + 2] = q.z(i);
			}
			// Skip exact duplicates such as the grass side overlay.
			for (int k = 0; k < count; k++) {
				if (face[k] == d && same(k * 12, base)) {
					return passThrough;
				}
			}
			face[count] = d;
			cull[count] = q.cullFace();
			count++;
			return passThrough;
		}

		private boolean same(int a, int b) {
			for (int i = 0; i < 12; i++) {
				if (Math.abs(pos[a + i] - pos[b + i]) > 1e-4f) {
					return false;
				}
			}
			return true;
		}
	}

	/**
	 * @param p          the block's top profile
	 * @param anyTop     fringe every side whose top edge sits on a snowy surface of the profile
	 * @param fullTopOnly only edges at y = 1 count (snow lying on top of the block, not a cap)
	 */
	public static void emit(QuadEmitter e, Collector col, BlockPos pos, TopProfile p, boolean fullTopOnly, Material.Baked[] mats) {
		if (mats == null || mats[0] == null) {
			return;
		}
		for (int k = 0; k < col.count; k++) {
			int b = k * 12;
			Direction d = col.face[k];
			float top = -1, bot = 2, minA = 2, maxA = -1, plane = 0;
			for (int i = 0; i < 4; i++) {
				float x = col.pos[b + i * 3], y = col.pos[b + i * 3 + 1], z = col.pos[b + i * 3 + 2];
				top = Math.max(top, y);
				bot = Math.min(bot, y);
				float a = d.getAxis() == Direction.Axis.X ? z : x;
				minA = Math.min(minA, a);
				maxA = Math.max(maxA, a);
				plane += d.getAxis() == Direction.Axis.X ? x : z;
			}
			plane /= 4f;
			if (top - bot < 1f / 64f || maxA - minA < 1f / 64f) {
				continue;
			}
			if (fullTopOnly && top < 1f - 1f / 64f) {
				continue;
			}
			if (!snowyEdge(p, d, plane, minA, maxA, top)) {
				continue;
			}
			long r = Noise.hash(pos.getX(), pos.getY(), pos.getZ(), 31 + d.ordinal());
			int variant = (int) Long.remainderUnsigned(r, mats.length);
			boolean mirror = (r & 8) != 0;
			float ox = d.getStepX() * OFFSET, oz = d.getStepZ() * OFFSET;
			for (int i = 0; i < 4; i++) {
				float x = col.pos[b + i * 3], y = col.pos[b + i * 3 + 1], z = col.pos[b + i * 3 + 2];
				e.pos(i, x + ox, y >= top - 1e-4f ? top + LIP : y, z + oz);
				float along = d.getAxis() == Direction.Axis.X ? z : x;
				float u = d == Direction.NORTH || d == Direction.EAST ? 1f - along : along;
				u = mirror ? 1f - u : u;
				e.uv(i, u, Math.min(1f, top - y));
			}
			e.color(-1, -1, -1, -1);
			e.nominalFace(d);
			e.cullFace(col.cull[k]);
			e.tintIndex(-1);
			e.materialBake(mats[variant], MutableQuadView.BAKE_NORMALIZED);
			e.emit();
		}
	}

	/** True when the profile has a surface at the face's top edge, just inside the face. */
	private static boolean snowyEdge(TopProfile p, Direction d, float plane, float minA, float maxA, float top) {
		int N = TopProfile.N;
		// The cell row just behind the face, towards the block interior.
		float inward = plane * N - d.getAxisDirection().getStep() * 0.5f;
		int row = Math.clamp((int) Math.floor(inward), 0, N - 1);
		int a0 = Math.clamp((int) Math.floor(minA * N + 0.01f), 0, N - 1);
		int a1 = Math.clamp((int) Math.ceil(maxA * N - 0.01f) - 1, 0, N - 1);
		for (int a = a0; a <= a1; a++) {
			float h = d.getAxis() == Direction.Axis.X ? p.at(row, a) : p.at(a, row);
			if (!Float.isNaN(h) && Math.abs(h - top) < 1f / 32f) {
				return true;
			}
		}
		return false;
	}
}
