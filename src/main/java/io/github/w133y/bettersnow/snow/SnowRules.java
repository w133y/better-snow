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


/** Decides where snow decoration goes. All methods are safe to call from meshing threads. */
public final class SnowRules {
	private SnowRules() {
	}

	/** Forgets the cached {@link StateFlags} of every block state (models or tags changed). */
	public static void clearCaches() {
		for (BlockState s : Block.BLOCK_STATE_REGISTRY) {
			((StateFlags) s).bettersnow$setFlags((byte) 0);
		}
	}

	/** The {@link StateFlags} of a state, worked out on first use. */
	public static int flags(BlockState s) {
		StateFlags f = (StateFlags) s;
		int v = f.bettersnow$flags();
		if (v == 0) {
			v = StateFlags.KNOWN;
			if (s.isAir()) {
				v |= StateFlags.AIR;
			}
			if (s.is(Blocks.SNOW) || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.POWDER_SNOW)) {
				v |= StateFlags.SNOW;
			}
			if (computeHost(s)) {
				v |= StateFlags.HOST;
			}
			if (s.is(BlockTags.LEAVES)) {
				v |= StateFlags.LEAVES;
			}
			if (io.github.w133y.bettersnow.decor.Frost.isFrostable(s)) {
				v |= StateFlags.FROSTABLE;
			}
			f.bettersnow$setFlags((byte) v);
		}
		return v;
	}

	public static BlockStateModel modelOf(BlockState state) {
		BlockStateModel under = SnowyModel.under(state);
		return under != null ? under : SnowyModel.unwrap(Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(state));
	}

	public static TopProfile profileOf(BlockState state) {
		return TopProfile.of(state, modelOf(state));
	}

	public static boolean isSnowLayer(BlockState s) {
		return s.is(Blocks.SNOW);
	}

	/** Real snow that we never decorate: layers, snow blocks, powder snow. */
	public static boolean isSnowMaterial(BlockState s) {
		return (flags(s) & StateFlags.SNOW) != 0;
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
		return (flags(state) & StateFlags.HOST) != 0;
	}

	private static boolean computeHost(BlockState state) {
		if (state.isAir() || state.is(Blocks.SNOW) || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.POWDER_SNOW)
			|| !state.getFluidState().isEmpty()) {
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
		// One snow layer next to a fence or plant is not snow it stands in: at least two.
		boolean ok = snow >= 2 && switch (cfg.phantomMode) {
			case THREE_OF_FOUR -> snow + hosts >= 3;
			case PREFER_SNOW -> snow >= air;
			case PREFER_AIR -> snow > air;
			case ONLY_SNOW -> air == 0;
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
		int layers = 0;
		BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
		for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockState n = level.getBlockState(m.setWithOffset(pos, d));
			if (n.is(Blocks.SNOW) && n.getValue(SnowLayerBlock.LAYERS) < 8) {
				h = Math.min(h, n.getValue(SnowLayerBlock.LAYERS) * 2f / 16f);
				layers++;
			}
		}
		// A single layer next to it is not snow the host stands in (it would fill the host for nothing).
		return layers < 2 ? 0f : h;
	}

	/** Real snow sits directly on top of this position. */
	public static boolean snowAbove(BlockAndTintGetter level, BlockPos pos) {
		return isSnowMaterial(level.getBlockState(pos.above()));
	}

	/**
	 * A plant, fence or similar host stands on this block in snow (see {@link #phantomAt}): the
	 * ground under it is snowy, drawn as flat snow on this block's top.
	 */
	public static boolean groundUnderPhantom(BlockAndTintGetter level, BlockPos pos) {
		BlockPos up = pos.above();
		return phantomAt(level, up, level.getBlockState(up));
	}

	/**
	 * How far the leaves here turn snow-grey, 0..1 (0: not at all). It goes by the snow on the
	 * whole tree, not by the block: in a snowy climate every leaf of every tree greys (inside the
	 * canopy too), as deep as the snow lies; under virtual snow as deep as that has settled; and
	 * leaves with real snow lying on them anywhere.
	 */
	public static float leafSnow(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		BetterSnowConfig cfg = BetterSnowConfig.get();
		if (!cfg.whiteLeaves || (flags(state) & StateFlags.LEAVES) == 0) {
			return 0f;
		}
		if (Climate.naturallySnowy(level, pos)) {
			float n = (NaturalSnow.level() - NaturalSnow.SETTLED) / (1f - NaturalSnow.SETTLED);
			return 0.6f + 0.25f * Math.clamp(n, 0f, 1f);
		}
		if (snowAbove(level, pos)) {
			return 0.75f;
		}
		float v = io.github.w133y.bettersnow.virtual.VirtualSnow.amount();
		if (v > 0f && cfg.virtualSnow && Climate.virtualSnowfall(level, pos)) {
			// In steps (each one re-meshes), greying in as the snow settles.
			return Math.round(Math.min(0.8f, v * 1.4f) * 8f) / 8f;
		}
		return 0f;
	}

	/**
	 * Snow that fell in a wind drifts in behind obstacles: how much earlier (negative onset shift,
	 * see SnowField) the snow comes on this block's top when a fence, wall, tree or anything else
	 * stands one or two blocks upwind of it. 0 without wind.
	 */
	public static float leeBias(BlockAndTintGetter level, BlockPos pos) {
		int[] dir = io.github.w133y.bettersnow.core.SnowField.windDir();
		if (dir == null) {
			return 0f;
		}
		BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
		for (int k = 1; k <= 2; k++) {
			m.set(pos.getX() - dir[0] * k, pos.getY() + 1, pos.getZ() - dir[1] * k);
			BlockState s = level.getBlockState(m);
			if (Heightmap.Types.MOTION_BLOCKING.isOpaque().test(s) && s.getFluidState().isEmpty() && !isSnowMaterial(s)) {
				return k == 1 ? -io.github.w133y.bettersnow.core.SnowField.MAX_LEE : -io.github.w133y.bettersnow.core.SnowField.MAX_LEE * 0.55f;
			}
		}
		return 0f;
	}

	/**
	 * Snow lies on this block's top, not just dust: always in a snowy climate and under a host
	 * standing in snow; under virtual snow once the column is covered.
	 */
	public static boolean snowLies(BlockAndTintGetter level, BlockPos pos) {
		return Climate.naturallySnowy(level, pos) || groundUnderPhantom(level, pos)
			|| io.github.w133y.bettersnow.virtual.VirtualSnow.snowInColumn(pos.getX(), pos.getZ());
	}

	/**
	 * How much snow the warmth of a light leaves on this block's top, 0..1. A glowing block itself
	 * (glowstone, a lit lamp...) keeps only a thin dusting; right at a bright light a few patches
	 * melt; a block away it is barely touched. (Under a lamp standing on the block, the snow also
	 * melts back in a ragged ring around it, see carveFootprint.)
	 */
	public static float warmth(BlockAndTintGetter level, BlockPos pos) {
		if (level.getBlockState(pos).getLightEmission() >= 10) {
			return 0.15f;
		}
		int light = level.getBrightness(LightLayer.BLOCK, pos.above());
		return light >= 15 ? 0.75f : light == 14 ? 0.92f : 1f;
	}

	/**
	 * A solid little thing stands on the block below (a lantern, a pot, a chain): it has a
	 * collision shape that touches its floor but does not cover all of it. Plants have none.
	 */
	public static boolean sitsOn(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		if (!isPhantomHost(state)) {
			return false;
		}
		net.minecraft.world.phys.shapes.VoxelShape shape = state.getCollisionShape(level, pos);
		return !shape.isEmpty() && shape.min(Direction.Axis.Y) < 1e-3;
	}

	/** Width (blocks) of the ragged ring a lamp standing on a block melts into the snow around it. */
	private static final float MELT_RING = 5f / 16f;

	/**
	 * Removes the snow cells of a top surface that lie under what stands on the block (see
	 * {@link #sitsOn}): the footprint of its collision boxes that touch the floor. A lamp also
	 * melts the snow back around it, less with every pixel further out, in a ragged edge.
	 */
	public static void carveFootprint(BlockAndTintGetter level, BlockPos pos, float[] h, int n) {
		BlockPos up = pos.above();
		BlockState above = level.getBlockState(up);
		if (!sitsOn(level, up, above)) {
			return;
		}
		boolean lamp = above.getLightEmission() >= 10;
		for (net.minecraft.world.phys.AABB box : above.getCollisionShape(level, up).toAabbs()) {
			if (box.minY > 1e-3) {
				continue;
			}
			for (int z = 0; z < n; z++) {
				float cz = (z + 0.5f) / n;
				float dz = (float) Math.max(0, Math.max(box.minZ - cz, cz - box.maxZ));
				for (int x = 0; x < n; x++) {
					float cx = (x + 0.5f) / n;
					float dx = (float) Math.max(0, Math.max(box.minX - cx, cx - box.maxX));
					float d = Math.max(dx, dz);
					if (d == 0f) {
						h[x + z * n] = Float.NaN;
					} else if (lamp && d < MELT_RING) {
						float melt = 1f - d / MELT_RING;
						if (io.github.w133y.bettersnow.core.Noise.hash01(pos.getX() * n + x, pos.getY(), pos.getZ() * n + z, 97) < melt * 0.9f) {
							h[x + z * n] = Float.NaN;
						}
					}
				}
			}
		}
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
			// Something small standing on top (a lantern on a fence post): snow lies around it,
			// not under it (see sitsOn).
			boolean around = sitsOn(level, up, above) && snowReach(level, up, true, throughLeaves(state)) > 0f;
			if (!virtual && !around && !groundUnderPhantom(level, pos)) {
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
