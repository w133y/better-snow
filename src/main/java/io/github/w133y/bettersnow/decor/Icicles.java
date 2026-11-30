package io.github.w133y.bettersnow.decor;

import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.core.Noise;
import io.github.w133y.bettersnow.snow.Climate;
import io.github.w133y.bettersnow.snow.NaturalSnow;
import io.github.w133y.bettersnow.snow.SnowSprites;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.util.TriState;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Icicles along snowy eaves, drawn as flat sprites (like vanilla 26.4 icicles and pointed
 * dripstone). They hang right at the edge: two planes run along the eave, crossing at a shallow
 * angle so they still show from the side without sticking out past the edge. Placement, size
 * and sprite come from position noise; length grows with how much snow has piled up
 * (meltwater from more snow feeds longer icicles).
 */
public final class Icicles {
	public static final int MAX_PER_BLOCK = 2;
	/** Half the angle between the two planes of an icicle; both run close to the eave line. */
	private static final float CROSS = (float) Math.toRadians(14);
	private static final float CROSS_COS = (float) Math.cos(CROSS), CROSS_SIN = (float) Math.sin(CROSS);

	private Icicles() {
	}

	/**
	 * One sprite: centre (block-local x/z), half width and length in blocks, sprite variant, and
	 * whether the eave runs along x (north/south side) or along z.
	 */
	public record Icicle(float x, float z, float halfWidth, float length, int variant, boolean alongX) {
	}

	private static Direction openSide(BlockAndTintGetter level, BlockPos pos) {
		int start = (int) (Noise.hash(pos.getX(), pos.getY(), pos.getZ(), 5) & 3);
		for (int i = 0; i < 4; i++) {
			Direction d = Direction.from2DDataValue((start + i) & 3);
			if (level.getBlockState(pos.relative(d)).isAir()) {
				return d;
			}
		}
		return null;
	}

	public static boolean at(BlockAndTintGetter level, BlockPos pos, BlockState state, boolean snowyTop) {
		BetterSnowConfig cfg = BetterSnowConfig.get();
		if (!cfg.icicles || !snowyTop) {
			return false;
		}
		if (Noise.hash01(pos.getX(), pos.getY(), pos.getZ(), 91) >= cfg.icicleChance) {
			return false;
		}
		BlockPos below = pos.below();
		if (!level.getBlockState(below).isAir() || !state.isFaceSturdy(level, pos, Direction.DOWN, SupportType.CENTER)) {
			return false;
		}
		// Snow must lie up there (dust of virtual snow does not make icicles).
		return openSide(level, pos) != null && Climate.snowyAt(level, pos) && io.github.w133y.bettersnow.snow.SnowRules.snowLies(level, pos);
	}

	/** Deterministic layout for a position (same every rebuild, also used for drips). */
	public static int layout(BlockAndTintGetter level, BlockPos pos, Icicle[] out) {
		Direction side = openSide(level, pos);
		if (side == null) {
			return 0;
		}
		int x = pos.getX(), y = pos.getY(), z = pos.getZ();
		int count = 1 + (int) Long.remainderUnsigned(Noise.hash(x, y, z, 17), MAX_PER_BLOCK);
		// Longer icicles when more snow has piled up: SETTLED..1 -> 0.55..1.
		float growth = 0.55f + 0.45f * (NaturalSnow.level() - NaturalSnow.SETTLED) / (1f - NaturalSnow.SETTLED);
		for (int i = 0; i < count; i++) {
			float hw0 = 0.24f + 0.14f * Noise.hash01(x, y, z, 43 + i);
			float along = (i + 0.25f + 0.5f * Noise.hash01(x, y, z, 23 + i)) / count;
			// Just inside the edge: the shallow cross reaches hw * sin(CROSS) out, never past it.
			float inset = hw0 * CROSS_SIN + (0.5f + 0.75f * Noise.hash01(x, y, z, 19 + i)) / 16f;
			// Smooth world-space noise keeps neighbouring eaves similar, with occasional long ones.
			float n = Noise.value2(x * 0.45f + along, z * 0.45f + along, 37);
			float len = (0.35f + 0.75f * n * n + (Noise.hash01(x, y, z, 41 + i) < 0.12f ? 0.3f : 0f)) * growth;
			float hw = hw0 * (0.75f + 0.25f * growth);
			float px, pz;
			switch (side) {
				case NORTH -> { px = along; pz = inset; }
				case SOUTH -> { px = along; pz = 1f - inset; }
				case WEST -> { px = inset; pz = along; }
				default -> { px = 1f - inset; pz = along; }
			}
			int variant = (int) Long.remainderUnsigned(Noise.hash(x, y, z, 53 + i), 4);
			out[i] = new Icicle(px, pz, hw, Math.min(len, 1.3f), variant, side.getAxis() == Direction.Axis.Z);
		}
		return count;
	}

	public static void emit(QuadEmitter e, BlockAndTintGetter level, BlockPos pos, BlockState state) {
		Material.Baked[] mats = SnowSprites.icicles;
		if (mats == null || mats[0] == null) {
			return;
		}
		Icicle[] ics = new Icicle[MAX_PER_BLOCK];
		int n = layout(level, pos, ics);
		BlockPos below = pos.below();
		int light = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, below), level.getBrightness(LightLayer.SKY, below));
		for (int k = 0; k < n; k++) {
			Icicle ic = ics[k];
			float da = ic.halfWidth() * CROSS_COS, dn = ic.halfWidth() * CROSS_SIN;
			// Mirroring one sprite or the other gives each icicle its own outline.
			if (Noise.hash01(pos.getX(), pos.getY(), pos.getZ(), 59 + k) < 0.5f) {
				da = -da;
			}
			// Two planes along the eave crossing at a shallow angle, each drawn from both sides.
			if (ic.alongX()) {
				plane(e, mats[ic.variant()], ic.x() - da, ic.z() - dn, ic.x() + da, ic.z() + dn, ic.length(), light);
				plane(e, mats[ic.variant()], ic.x() - da, ic.z() + dn, ic.x() + da, ic.z() - dn, ic.length(), light);
			} else {
				plane(e, mats[ic.variant()], ic.x() - dn, ic.z() - da, ic.x() + dn, ic.z() + da, ic.length(), light);
				plane(e, mats[ic.variant()], ic.x() + dn, ic.z() - da, ic.x() - dn, ic.z() + da, ic.length(), light);
			}
		}
	}

	private static void plane(QuadEmitter e, Material.Baked mat, float x0, float z0, float x1, float z1, float len, int light) {
		for (int side = 0; side < 2; side++) {
			float ax = side == 0 ? x0 : x1, az = side == 0 ? z0 : z1;
			float bx = side == 0 ? x1 : x0, bz = side == 0 ? z1 : z0;
			float ua = side == 0 ? 0f : 1f, ub = 1f - ua;
			e.pos(0, ax, 0f, az).pos(1, ax, -len, az).pos(2, bx, -len, bz).pos(3, bx, 0f, bz);
			e.uv(0, ua, 0f).uv(1, ua, 1f).uv(2, ub, 1f).uv(3, ub, 0f);
			e.color(-1, -1, -1, -1);
			e.lightmap(light, light, light, light);
			e.nominalFace(null);
			e.cullFace(null);
			e.tintIndex(-1);
			e.ambientOcclusion(TriState.FALSE);
			io.github.w133y.bettersnow.Mc.shadeAsTop(e);
			e.materialBake(mat, MutableQuadView.BAKE_NORMALIZED);
			e.emit();
		}
	}
}
