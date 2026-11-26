package io.github.w133y.bettersnow.decor;

import io.github.w133y.bettersnow.BetterSnow;
import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.core.Noise;
import io.github.w133y.bettersnow.snow.Climate;
import io.github.w133y.bettersnow.snow.SnowSprites;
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
 * Real hoarfrost forms on clear cold nights, peaks around dawn and burns off in the morning
 * sun, and it gathers on blade tips and edges first - that is what the tint gradient mimics.
 */
public final class Frost {
	private static final int STEPS = 10;
	private static final int FROST_COLOR = 0xFFE6F0F8;
	private static final int SNOW_COLOR = 0xFFF2F7FB;

	private static volatile float phase;

	private Frost() {
	}

	public static float phase() {
		return phase;
	}

	/** Raw frost phase for a time of day (ticks, 0 = sunrise) and rain level. */
	static float rawPhase(long dayTime, float rain) {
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
		return p * (1f - 0.6f * rain); // clouds keep nights warmer
	}

	public static void tick(ClientLevel level) {
		BetterSnowConfig cfg = BetterSnowConfig.get();
		float raw = cfg.frost ? rawPhase(level.getDefaultClockTime(), level.getRainLevel(1f)) : 0f;
		float q = Math.round(raw * STEPS) / (float) STEPS;
		if (q != phase) {
			phase = q;
			BetterSnow.remeshLoaded();
		}
	}

	public static boolean isFrostable(BlockState s) {
		return s.is(Blocks.SHORT_GRASS) || s.is(Blocks.TALL_GRASS) || s.is(Blocks.FERN) || s.is(Blocks.LARGE_FERN)
			|| s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.BUSH) || s.is(BlockTags.LEAVES);
	}

	/** Frost strength 0..1 at a position for the current phase. */
	public static float amount(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		float p = phase;
		if (p <= 0f) {
			return 0f;
		}
		float t = Climate.temperature(level, pos);
		float climate = Math.clamp((0.6f - t) / 0.4f, 0f, 1f);
		if (climate <= 0f) {
			return 0f;
		}
		BlockPos air = state.is(Blocks.GRASS_BLOCK) || state.is(BlockTags.LEAVES) ? pos.above() : pos;
		if (level.getBrightness(LightLayer.SKY, air) < 12 || level.getBrightness(LightLayer.BLOCK, air) >= 9) {
			return 0f;
		}
		// Frost creeps in spot by spot: each place has its own noise onset, so as the night gets
		// colder frosted patches appear and spread instead of everything changing at once.
		float onset = 0.65f * Noise.value2(pos.getX() / 3.3f, pos.getZ() / 3.3f, 811) + 0.35f * Noise.hash01(pos.getX(), pos.getY(), pos.getZ(), 812);
		float spread = Math.clamp((p * climate - onset * 0.85f) / 0.2f, 0f, 1f);
		return spread * BetterSnowConfig.get().frostStrength;
	}

	public static boolean applies(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		return BetterSnowConfig.get().frost && phase > 0f && isFrostable(state) && amount(level, pos, state) > 0.05f;
	}

	/** Recolours tinted quads: whitened leaves under snow, or frost on plants. */
	public static QuadTransform tinter(BlockAndTintGetter level, BlockPos pos, BlockState state, int flags) {
		boolean white = (flags & SnowyModel.WHITE) != 0;
		float frost = (flags & SnowyModel.FROST) != 0 ? amount(level, pos, state) : 0f;
		boolean leaves = state.is(BlockTags.LEAVES);
		boolean block = state.is(Blocks.GRASS_BLOCK);
		int[] tintCache = {Integer.MIN_VALUE, 0};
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
					// Snow sits on top of the canopy; lower parts stay greener.
					k = n.y() > 0.5f ? 0.88f : n.y() < -0.5f ? 0.15f : 0.25f + 0.6f * y;
					target = SNOW_COLOR;
				} else if (leaves) {
					k = frost * 0.35f;
					target = FROST_COLOR;
				} else if (block) {
					k = frost * 0.6f;
					target = FROST_COLOR;
				} else {
					// Hoarfrost gathers on blade tips.
					k = frost * (0.2f + 0.7f * Math.clamp(y, 0f, 1f));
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
		// Crystals accumulate stage by stage (each stage adds to the previous one's crystals).
		int stage = Math.min(stages.length, (int) (amount(level, pos, state) * (stages.length + 1))) - 1;
		if (stage < 0) {
			return;
		}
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
