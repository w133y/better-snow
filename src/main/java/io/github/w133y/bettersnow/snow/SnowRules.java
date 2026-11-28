package io.github.w133y.bettersnow.snow;

import io.github.w133y.bettersnow.config.BetterSnowConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.EmptyBlockGetter;

import java.util.concurrent.ConcurrentHashMap;

/** Decides where snow decoration goes. All methods are safe to call from meshing threads. */
public final class SnowRules {
	private static final ConcurrentHashMap<BlockState, Boolean> PHANTOM_HOST = new ConcurrentHashMap<>();

	private SnowRules() {
	}

	public static void clearCaches() {
		PHANTOM_HOST.clear();
	}

	public static BlockStateModel modelOf(BlockState state) {
		return SnowyModel.unwrap(Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(state));
	}

	public static TopProfile profileOf(BlockState state) {
		return TopProfile.of(state, modelOf(state));
	}

	public static boolean isSnowLayer(BlockState s) {
		return s.is(Blocks.SNOW);
	}

	/** Real snow that we never decorate: layers, snow blocks, powder snow. */
	public static boolean isSnowMaterial(BlockState s) {
		return s.is(Blocks.SNOW) || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.POWDER_SNOW);
	}

	/** Height (block units) of real snow occupying a position, or NaN. */
	public static float snowHeight(BlockState s) {
		if (s.is(Blocks.SNOW)) {
			return s.getValue(SnowLayerBlock.LAYERS) * 2f / 16f;
		}
		if (s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.POWDER_SNOW)) {
			return 1f;
		}
		return Float.NaN;
	}

	/**
	 * Whether snow can fall onto this position: nothing above it blocks motion (leaves included).
	 * Uses the client heightmap, which updates together with the block change, not sky light,
	 * which lags behind and would make snow pop in a moment after a block above is removed.
	 */
	public static boolean skyExposed(BlockAndTintGetter level, BlockPos pos) {
		return skyExposed(level, pos, false);
	}

	/**
	 * Sky exposure, optionally looking through leaves (snow under trees, see the config): snow
	 * then reaches the ground below a canopy as if the leaves were not there.
	 */
	public static boolean skyExposed(BlockAndTintGetter level, BlockPos pos, boolean throughLeaves) {
		Heightmap.Types type = throughLeaves ? Heightmap.Types.MOTION_BLOCKING_NO_LEAVES : Heightmap.Types.MOTION_BLOCKING;
		if (level instanceof SkyView v) {
			return v.skyExposed(pos, type);
		}
		net.minecraft.client.multiplayer.ClientLevel cl = Minecraft.getInstance().level;
		if (cl == null) {
			return level.getBrightness(LightLayer.SKY, pos) >= 15;
		}
		return pos.getY() >= cl.getHeight(type, pos.getX(), pos.getZ());
	}

	/** Lowest overhang (blocks of clear space below it) that snow drifts under, and twice that for two blocks in. */
	private static final int DRIFT_CLEARANCE = 3;

	/**
	 * How much snow reaches the space {@code cell} (just above a surface): 1 under open sky; under
	 * a high overhang (a roof, a balcony) snow drifts in from open sky next to it, less the
	 * further in it is; 0 where it is sheltered. Drifting only goes through open space, never
	 * through a wall.
	 *
	 * @param host the cell holds a plant or fence: its own column does not count as cover
	 */
	public static float snowReach(BlockAndTintGetter level, BlockPos cell, boolean host, boolean throughLeaves) {
		BlockPos sky = host ? cell.above() : cell;
		if (skyExposed(level, sky, throughLeaves)) {
			return 1f;
		}
		net.minecraft.client.multiplayer.ClientLevel cl = Minecraft.getInstance().level;
		if (cl == null) {
			return 0f;
		}
		Heightmap.Types type = throughLeaves ? Heightmap.Types.MOTION_BLOCKING_NO_LEAVES : Heightmap.Types.MOTION_BLOCKING;
		int clearance = cl.getHeight(type, cell.getX(), cell.getZ()) - 1 - cell.getY();
		int reach = clearance >= 2 * DRIFT_CLEARANCE ? 2 : clearance >= DRIFT_CLEARANCE ? 1 : 0;
		float best = 0f;
		BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
		for (Direction d : Direction.Plane.HORIZONTAL) {
			for (int step = 1; step <= reach; step++) {
				m.setWithOffset(cell, d.getStepX() * step, 0, d.getStepZ() * step);
				BlockState through = level.getBlockState(m);
				if (Heightmap.Types.MOTION_BLOCKING.isOpaque().test(through) && !isPhantomHost(through)) {
					break; // a wall: snow cannot get in this way
				}
				if (skyExposed(level, isPhantomHost(through) ? m.above() : m, throughLeaves)) {
					best = Math.max(best, step == 1 ? 0.75f : 0.45f);
					break;
				}
			}
		}
		return best;
	}

	/** Snow on this block may fall through leaves above it (never onto leaves inside a canopy). */
	private static boolean throughLeaves(BlockState state) {
		return BetterSnowConfig.get().snowUnderTrees && !state.is(BlockTags.LEAVES);
	}

	/** A world view that answers sky exposure itself (e.g. the world as it was before a block change). */
	public interface SkyView {
		boolean skyExposed(BlockPos pos, Heightmap.Types type);
	}

	/** Blocks that let a phantom snow layer show at their base: plants, fences, lanterns... */
	public static boolean isPhantomHost(BlockState state) {
		Boolean cached = PHANTOM_HOST.get(state);
		if (cached == null) {
			cached = computeHost(state);
			PHANTOM_HOST.put(state, cached);
		}
		return cached;
	}

	private static boolean computeHost(BlockState state) {
		if (state.isAir() || isSnowMaterial(state) || !state.getFluidState().isEmpty()) {
			return false;
		}
		if (state.hasProperty(BlockStateProperties.WATERLOGGED) && state.getValue(BlockStateProperties.WATERLOGGED)) {
			return false;
		}
		try {
			return !Block.isFaceFull(state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO), Direction.DOWN)
				&& !state.isSolidRender();
		} catch (Throwable t) {
			return false;
		}
	}

	private static boolean supportsSnow(BlockAndTintGetter level, BlockPos below) {
		BlockState s = level.getBlockState(below);
		if (s.is(BlockTags.LEAVES) || s.is(Blocks.SNOW_BLOCK)) {
			return true;
		}
		if (s.is(Blocks.SNOW)) {
			return s.getValue(SnowLayerBlock.LAYERS) == 8;
		}
		return s.isFaceSturdy(level, below, Direction.UP);
	}

	/**
	 * Better Snow Coverage style: a host block surrounded by snow stands in snow (the ground below it
	 * gets flat snow, see {@link #groundUnderPhantom}).
	 */
	public static boolean phantomAt(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		BetterSnowConfig cfg = BetterSnowConfig.get();
		if (!cfg.phantomSnow || !isPhantomHost(state)) {
			return false;
		}
		// Under open sky in a snowy climate the ground is snowy anyway: hosts stand in snow.
		if (snowReach(level, pos, true, BetterSnowConfig.get().snowUnderTrees) > 0f && Climate.naturallySnowy(level, pos)) {
			return supportsSnow(level, pos.below());
		}
		int snow = 0;
		int air = 0;
		int hosts = 0;
		BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
		for (Direction d : Direction.Plane.HORIZONTAL) {
			m.setWithOffset(pos, d);
			BlockState n = level.getBlockState(m);
			if (isSnowLayer(n) || n.is(Blocks.SNOW_BLOCK) || n.is(Blocks.POWDER_SNOW)) {
				snow++;
			} else if (isPhantomHost(n)) {
				hosts++;
			} else if (n.isAir() || n.canBeReplaced()) {
				air++;
			}
		}
		boolean ok = switch (cfg.phantomMode) {
			case THREE_OF_FOUR -> snow >= 1 && snow + hosts >= 3;
			case PREFER_SNOW -> snow >= 1 && snow >= air;
			case PREFER_AIR -> snow > air;
			case ONLY_SNOW -> snow >= 1 && air == 0;
		};
		return ok && supportsSnow(level, pos.below());
	}

	/**
	 * Height of the real snow layers around a host standing in snow (the lowest of them), or 0
	 * when there are none. The flat snow inside the host lies at this height, so the snow
	 * surface has no dip at every plant and fence post.
	 */
	public static float phantomHeight(BlockAndTintGetter level, BlockPos pos) {
		float h = Float.MAX_VALUE;
		BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
		for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockState n = level.getBlockState(m.setWithOffset(pos, d));
			if (n.is(Blocks.SNOW) && n.getValue(SnowLayerBlock.LAYERS) < 8) {
				h = Math.min(h, n.getValue(SnowLayerBlock.LAYERS) * 2f / 16f);
			}
		}
		return h == Float.MAX_VALUE ? 0f : h;
	}

	/** Real snow sits directly on top of this position. */
	public static boolean snowAbove(BlockAndTintGetter level, BlockPos pos) {
		BlockState above = level.getBlockState(pos.above());
		return isSnowLayer(above) || above.is(Blocks.SNOW_BLOCK) || above.is(Blocks.POWDER_SNOW);
	}

	/**
	 * A plant, fence or similar host stands on this block in snow (see {@link #phantomAt}): the
	 * ground under it is snowy, drawn as flat snow on this block's top.
	 */
	public static boolean groundUnderPhantom(BlockAndTintGetter level, BlockPos pos) {
		BlockPos up = pos.above();
		return phantomAt(level, up, level.getBlockState(up));
	}

	/** Leaves with snow on them turn white on top, fading to green underneath. */
	public static boolean whiteLeaves(BlockState state, boolean snowy) {
		return snowy && BetterSnowConfig.get().whiteLeaves && state.is(BlockTags.LEAVES);
	}

	/** Whether a cap belongs here at all (ignoring animation). */
	public static boolean capEligible(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		return capPlace(level, pos, state) && (Climate.snowyAt(level, pos) || groundUnderPhantom(level, pos));
	}

	/** Place checks for virtual snow drawn live (the climate check is done by the caller). */
	public static boolean virtualSurfaceAllowed(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		return capPlace(level, pos, state) && Climate.virtualSnowfall(level, pos);
	}

	/** Open to the sky with a top surface to hold snow. */
	private static boolean capPlace(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		if (!BetterSnowConfig.get().caps || isSnowMaterial(state) || state.isAir()) {
			return false;
		}
		BlockPos up = pos.above();
		BlockState above = level.getBlockState(up);
		if (!above.isAir()) {
			// Snow lies on the ground under plants and fences: in snow (natural or around real
			// layers) and under virtual snowfall alike.
			if (!isPhantomHost(above)) {
				return false;
			}
			boolean virtual = !Climate.naturallySnowy(level, pos) && snowReach(level, up, true, throughLeaves(state)) > 0f;
			if (!virtual && !groundUnderPhantom(level, pos)) {
				return false;
			}
			return profileOf(state).any;
		}
		return snowReach(level, up, false, throughLeaves(state)) > 0f && profileOf(state).any;
	}

	/** How much of this block's top the snow reaches (see {@link #snowReach}): below 1 under an overhang. */
	public static float topReach(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		BlockPos up = pos.above();
		return snowReach(level, up, isPhantomHost(level.getBlockState(up)), throughLeaves(state));
	}
}
