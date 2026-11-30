package io.github.w133y.bettersnow.decor;

import io.github.w133y.bettersnow.BetterSnow;
import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.core.Noise;
import io.github.w133y.bettersnow.snow.Climate;
import io.github.w133y.bettersnow.snow.SnowSprites;
import io.github.w133y.bettersnow.snow.SnowRules;
import io.github.w133y.bettersnow.snow.SnowyModel;
import io.github.w133y.bettersnow.snow.TopProfile;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadTransform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3fc;

/**
 * Hoarfrost on grass and plants, and the snow-dusted tint of leaves under snow.
 *
 * <p>Frost depends on the time of day, so a global "frost phase" is computed every tick on the
 * main thread and quantised; the world re-meshes only when the quantised phase changes.
 * Real hoarfrost forms on cold nights, peaks around dawn and burns off in the morning sun, and
 * it gathers on blade tips and edges first - that is what the tint gradient mimics. Weather
 * does not touch it: frost that has formed stays through snow or a storm until the sun is up.
 *
 * <p>Where it forms comes from a continuous noise field sampled at every vertex, so frosted and
 * bare ground blend into each other across block borders instead of changing block by block.
 */
public final class Frost {
	private static final int STEPS = 10;
	private static final int FROST_COLOR = 0xFFE6F0F8;
	/** Width of the soft edge between frosted and bare ground, in onset units. */
	private static final float EDGE = 0.35f;
	/** Biome colour of leaves fully under snow: a cool light grey (the leaf texture shades it). */
	private static final int SNOWY_LEAF_COLOR = 0xFFC2CACE;

	private static volatile float phase;
	/** Phase steps taken: far chunks are re-meshed every other step only (see BetterSnow#remeshNear). */
	private static int steps;

	private Frost() {
	}

	public static float phase() {
		return phase;
	}

	/** Raw frost phase for a time of day (ticks, 0 = sunrise). */
	static float rawPhase(long dayTime) {
		float t = Math.floorMod(dayTime, 24000L);
		float p;
		if (t < 2500f) {
			p = 1f - t / 2500f; // morning: burns off
		} else if (t < 13000f) {
			p = 0f;
		} else if (t < 18000f) {
			p = (t - 13000f) / 5000f; // evening: builds up
		} else {
			p = 1f;
		}
		return p;
	}

	public static void tick(ClientLevel level) {
		BetterSnowConfig cfg = BetterSnowConfig.get();
		float raw = cfg.frost ? rawPhase(level.getDefaultClockTime()) : 0f;
		float q = Math.round(raw * STEPS) / (float) STEPS;
		if (q != phase) {
			phase = q;
			// A step is a small change: far away it only needs every other one (the first and
			// last step, frost appearing and gone, always reach the whole view).
			if (++steps % 2 == 0 || q == 0f || q == 1f) {
				BetterSnow.remeshLoaded();
			} else {
				BetterSnow.remeshNear();
			}
		}
	}

	/** Grass and low plants (leaves stay as they are: frost high in a canopy would be noise). */
	public static boolean isFrostable(BlockState s) {
		return s.is(Blocks.SHORT_GRASS) || s.is(Blocks.TALL_GRASS) || s.is(Blocks.FERN) || s.is(Blocks.LARGE_FERN)
			|| s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.BUSH);
	}

	/**
	 * How cold it is here for frost, 0..1: the phase times the climate, or 0 where frost cannot
	 * form (no clear sky above, or a light source close by). The same for the whole block.
	 */
	static float coldness(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		return coldness(level, pos, state, false);
	}

	/**
	 * @param fresh work it out anew (the first question for a block: light may have changed since
	 *              the last time this thread meshed it)
	 */
	private static float coldness(BlockAndTintGetter level, BlockPos pos, BlockState state, boolean fresh) {
		float p = phase;
		if (p <= 0f) {
			return 0f;
		}
		// Asked up to three times per block while meshing it (flags, tint, crystals): remember the last.
		Memo m = MEMO.get();
		long k = pos.asLong();
		if (!fresh && m.pos == k && m.phase == p) {
			return m.value;
		}
		float v = computeColdness(level, pos, state, p);
		m.pos = k;
		m.phase = p;
		m.value = v;
		return v;
	}

	private static final class Memo {
		long pos = Long.MIN_VALUE;
		float phase = -1f;
		float value;
	}

	private static final ThreadLocal<Memo> MEMO = ThreadLocal.withInitial(Memo::new);

	private static float computeColdness(BlockAndTintGetter level, BlockPos pos, BlockState state, float p) {
		float t = Climate.temperature(level, pos);
		float climate = Math.clamp((0.6f - t) / 0.4f, 0f, 1f);
		if (climate <= 0f) {
			return 0f;
		}
		BlockPos air = state.is(Blocks.GRASS_BLOCK) ? pos.above() : pos;
		if (level.getBrightness(LightLayer.SKY, air) < 12 || level.getBrightness(LightLayer.BLOCK, air) >= 9) {
			return 0f;
		}
		return p * climate;
	}

	/**
	 * How late frost forms at a world point (blocks): 0 first, 1 last. Three octaves of smooth
	 * noise, so frost gathers in irregular patches of every size that blend at their edges.
	 */
	static float onset(float x, float z) {
		float n = 0.5f * Noise.value2(x / 6.5f, z / 6.5f, 811) + 0.3f * Noise.value2(x / 2.3f, z / 2.3f, 813)
			+ 0.2f * Noise.value2(x / 0.9f, z / 0.9f, 814);
		return Math.clamp((n - 0.2f) / 0.6f, 0f, 1f);
	}

	/** Frost strength 0..1 for a coldness and an onset (see {@link #coldness}, {@link #onset}). */
	static float strength(float cold, float onset) {
		return Math.clamp((cold - onset * (1f - EDGE)) / EDGE, 0f, 1f) * BetterSnowConfig.get().frostStrength;
	}

	/** Each plant is a little colder or warmer than the ground around it. */
	private static float plantJitter(BlockPos pos) {
		return (Noise.hash01(pos.getX(), pos.getY(), pos.getZ(), 812) - 0.5f) * 0.3f;
	}

	public static boolean applies(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		return BetterSnowConfig.get().frost && phase > 0f && isFrostable(state) && coldness(level, pos, state, true) > 0.05f;
	}

	/** Recolours tinted quads: whitened leaves under snow, or frost on plants. */
	public static QuadTransform tinter(BlockAndTintGetter level, BlockPos pos, BlockState state, int flags) {
		boolean white = (flags & SnowyModel.WHITE) != 0;
		float grey = white ? SnowRules.leafSnow(level, pos, state) : 0f;
		float cold = (flags & SnowyModel.FROST) != 0 ? coldness(level, pos, state) : 0f;
		boolean block = state.is(Blocks.GRASS_BLOCK);
		float jitter = block ? 0f : plantJitter(pos);
		float ox = pos.getX(), oz = pos.getZ();
		int[] tintCache = {Integer.MIN_VALUE, 0};
		// Most vertices sit on the block's four top/bottom corners: their onsets once per block.
		float[] corner = {Float.NaN, Float.NaN, Float.NaN, Float.NaN};
		return q -> {
			int idx = q.tintIndex();
			if (idx < 0) {
				return true;
			}
			int tint;
			if (tintCache[0] == idx) {
				tint = tintCache[1];
			} else {
				BlockTintSource src = Minecraft.getInstance().getBlockColors().getTintSource(state, idx);
				tint = src == null ? -1 : ARGB.opaque(src.colorInWorld(state, level, pos));
				tintCache[0] = idx;
				tintCache[1] = tint;
			}
			Vector3fc n = q.faceNormal();
			for (int i = 0; i < 4; i++) {
				float y = q.y(i);
				float k;
				int target;
				if (white) {
					// The whole tree greys; undersides a little less (the snow is on top).
					k = n.y() < -0.5f ? grey * 0.85f : grey;
					target = SNOWY_LEAF_COLOR;
				} else {
					float vx = q.x(i), vz = q.z(i);
					float on;
					if ((vx == 0f || vx == 1f) && (vz == 0f || vz == 1f)) {
						int c = (int) vx + 2 * (int) vz;
						if (Float.isNaN(corner[c])) {
							corner[c] = onset(ox + vx, oz + vz);
						}
						on = corner[c];
					} else {
						on = onset(ox + vx, oz + vz);
					}
					float frost = strength(cold, on + jitter);
					// A faint bloom on the grass, gathering on blade tips.
					k = block ? frost * 0.32f : frost * (0.08f + 0.38f * Math.clamp(y, 0f, 1f));
					target = FROST_COLOR;
				}
				q.color(i, ARGB.multiply(q.color(i), ARGB.srgbLerp(Math.clamp(k, 0f, 1f), tint, target)));
			}
			q.tintIndex(-1);
			return true;
		};
	}

	/** Sparse ice-crystal overlay on frosted grass block tops. */
	public static void emitOverlay(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, BlockState state, TopProfile p) {
		Material.Baked[] stages = SnowSprites.frost;
		if (stages == null || stages[0] == null || !state.is(Blocks.GRASS_BLOCK) || !p.fullTop) {
			return;
		}
		// Ice crystals only in the coldest hours, on a few blocks, and only the sparser stages:
		// at a glance the ground reads as frosty, not as patterned.
		float a = strength(coldness(level, pos, state), onset(pos.getX() + 0.5f, pos.getZ() + 0.5f));
		if (phase < 0.8f || a < 0.85f || Noise.hash01(pos.getX(), pos.getY(), pos.getZ(), 815) > 0.35f) {
			return;
		}
		int stage = Math.min(Math.min(2, stages.length) - 1, (int) ((a - 0.85f) / 0.15f * 2f));
		Material.Baked mat = stages[stage];
		e.square(Direction.UP, 0, 0, 1, 1, 0);
		e.pos(0, e.x(0), 1.005f, e.z(0)).pos(1, e.x(1), 1.005f, e.z(1)).pos(2, e.x(2), 1.005f, e.z(2)).pos(3, e.x(3), 1.005f, e.z(3));
		e.uv(0, 0, 0).uv(1, 0, 1).uv(2, 1, 1).uv(3, 1, 0);
		e.color(-1, -1, -1, -1);
		e.tintIndex(-1);
		e.cullFace(Direction.UP);
		// Random rotation/flip per block so the crystal pattern never visibly repeats.
		int h = (int) Noise.hash(pos.getX(), pos.getY(), pos.getZ(), 61);
		int flags = (h & 3) | ((h & 4) != 0 ? MutableQuadView.BAKE_FLIP_U : 0) | ((h & 8) != 0 ? MutableQuadView.BAKE_FLIP_V : 0);
		e.materialBake(mat, MutableQuadView.BAKE_NORMALIZED | flags);
		e.emit();
	}
}
