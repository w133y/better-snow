package io.github.w133y.bettersnow.snow;

import io.github.w133y.bettersnow.anim.SnowAnimations;
import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.decor.Frost;
import io.github.w133y.bettersnow.decor.Icicles;
import io.github.w133y.bettersnow.virtual.VirtualSnow;
import net.fabricmc.fabric.api.client.model.loading.v1.wrapper.WrapperBlockStateModel;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.function.Predicate;

/**
 * Wraps every block model and adds snow geometry derived from the model's own quads when the
 * block is in a snowy spot. Outside chunk meshing (entities, item-like rendering) it is a
 * transparent pass-through.
 */
public final class SnowyModel extends WrapperBlockStateModel {
	private static final String SODIUM_SLICE = "net.caffeinemc.mods.sodium.client.world.LevelSlice";

	/** Snow cap generated on the model's top surfaces. */
	public static final int CAP = 1;
	/** Flat snow inside a host standing among real snow layers, level with them. */
	public static final int PHANTOM = 2;
	/** Real or phantom snow lies on top: fringe on the sides, snowy grass variant. */
	public static final int SNOW_ABOVE = 4;
	/** The block itself is real snow (a layer appearing or melting away). */
	public static final int SELF = 8;
	/** Frost tint on plants / frost overlay on grass tops. */
	public static final int FROST = 16;
	/** Whitened leaves. */
	public static final int WHITE = 32;
	/** Icicles hanging under the block. */
	public static final int ICICLES = 64;
	/**
	 * The host above stands in snow: this block draws its flat snow sheet (the host's own model
	 * would sway with it under shaders that wave plants).
	 */
	public static final int SHEET_ABOVE = 128;
	/** Decorations that grow/melt with animations. */
	public static final int ANIMATED = CAP | PHANTOM | SNOW_ABOVE | SELF | ICICLES;

	/**
	 * The model each state had under this wrapper, as it was given to it. Looking a state's model up again and only
	 * taking this wrapper off is not enough: another mod's wrapper round this one (Residuum's bending plants) would be
	 * found again and call back into this one without end.
	 */
	private static final java.util.Map<BlockState, BlockStateModel> UNDER = new java.util.concurrent.ConcurrentHashMap<>();

	public SnowyModel(BlockStateModel wrapped) {
		super(wrapped);
	}

	/** Wraps a state's model, remembering what it was under this wrapper. */
	public static SnowyModel wrap(BlockState state, BlockStateModel model) {
		UNDER.put(state, model);
		return new SnowyModel(model);
	}

	/** Forgets the models of the last bake, before a new one. */
	public static void forgetModels() {
		UNDER.clear();
	}

	/** The model a state has under Winter Coat's wrapper, or null when it was not wrapped. */
	public static BlockStateModel under(BlockState state) {
		return UNDER.get(state);
	}

	public static BlockStateModel unwrap(BlockStateModel m) {
		return m instanceof SnowyModel s ? s.wrapped : m;
	}

	/** Sodium's section view class, once seen (asking a class for its name every block is slow). */
	private static volatile Class<?> sodiumSlice;

	private static boolean isChunkMeshing(BlockAndTintGetter level) {
		if (level instanceof RenderSectionRegion) {
			return true;
		}
		Class<?> c = level.getClass();
		if (c == sodiumSlice) {
			return true;
		}
		if (sodiumSlice == null && c.getName().equals(SODIUM_SLICE)) {
			sodiumSlice = c;
			return true;
		}
		return false;
	}

	/** Every snow decoration that belongs at this position, ignoring animations. */
	public static int computeFlags(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		int own = SnowRules.flags(state);
		if ((own & StateFlags.AIR) != 0) {
			return 0;
		}
		if ((own & StateFlags.SNOW) != 0) {
			return SELF;
		}
		// A block buried under another (no snow, plant or fence on top of it) gets nothing, unless
		// it is a plant or fence itself: most blocks of a chunk end here, on two cached flags.
		BlockState upState = level.getBlockState(pos.above());
		int up = SnowRules.flags(upState);
		if ((up & (StateFlags.AIR | StateFlags.SNOW | StateFlags.HOST)) == 0 && (own & StateFlags.HOST) == 0) {
			// Leaves inside a canopy still grey with their tree.
			return (own & StateFlags.LEAVES) != 0 && SnowRules.leafSnow(level, pos, state) > 0f ? WHITE : 0;
		}
		int f = 0;
		if (SnowRules.phantomAt(level, pos, state) && SnowRules.phantomHeight(level, pos) > 0f) {
			f |= PHANTOM;
		}
		if ((up & StateFlags.HOST) != 0 && SnowRules.phantomAt(level, pos.above(), upState)
			&& SnowRules.phantomHeight(level, pos.above()) > 0f) {
			f |= SHEET_ABOVE;
		}
		boolean above = SnowRules.snowAbove(level, pos);
		if (above) {
			f |= SNOW_ABOVE;
		} else if (SnowRules.capEligible(level, pos, state)) {
			f |= CAP;
		}
		if (SnowRules.leafSnow(level, pos, state) > 0f) {
			f |= WHITE;
		}
		// A cap with only dust on it (virtual snow coming) is no snow yet: frost and no icicles.
		boolean snowTop = (f & SNOW_ABOVE) != 0 || (f & CAP) != 0 && SnowRules.snowLies(level, pos);
		if ((f & (SNOW_ABOVE | PHANTOM)) == 0 && !snowTop && Frost.applies(level, pos, state)) {
			f |= FROST;
		}
		if (Icicles.at(level, pos, state, snowTop)) {
			f |= ICICLES;
		}
		return f;
	}

	@Override
	public void emitQuads(QuadEmitter emitter, BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random, Predicate<@Nullable Direction> cullTest) {
		if (io.github.w133y.bettersnow.Profiling.ON && isChunkMeshing(level)) {
			long t = System.nanoTime();
			emitQuadsTimed(emitter, level, pos, state, random, cullTest);
			io.github.w133y.bettersnow.Profiling.MESH_NANOS.addAndGet(System.nanoTime() - t);
			io.github.w133y.bettersnow.Profiling.MESH_CALLS.incrementAndGet();
			return;
		}
		emitQuadsTimed(emitter, level, pos, state, random, cullTest);
	}

	private void emitQuadsTimed(QuadEmitter emitter, BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random, Predicate<@Nullable Direction> cullTest) {
		if (!isChunkMeshing(level)) {
			wrapped.emitQuads(emitter, level, pos, state, random, cullTest);
			return;
		}
		int f = computeFlags(level, pos, state) & ~SnowAnimations.hiddenMask(pos);
		if ((f & SELF) == 0 && SnowRules.isSnowMaterial(state)) {
			return; // a snow layer that is still growing in on the dynamic layer
		}
		if (f == 0 || f == SELF) {
			wrapped.emitQuads(emitter, level, pos, state, random, cullTest);
			return;
		}
		if (io.github.w133y.bettersnow.Profiling.ON) {
			long t = System.nanoTime();
			emit(emitter, level, pos, state, random, cullTest, f, true);
			io.github.w133y.bettersnow.Profiling.SNOW_NANOS.addAndGet(System.nanoTime() - t);
			io.github.w133y.bettersnow.Profiling.SNOW_CALLS.incrementAndGet();
			return;
		}
		emit(emitter, level, pos, state, random, cullTest, f, true);
	}

	/**
	 * Emits the block (when {@code withBlock}) plus the snow decorations in {@code f}.
	 * With {@code withBlock == false} only the decorations are output; animations use this to
	 * snapshot what they need to draw.
	 */
	public static void emit(QuadEmitter emitter, BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random,
			Predicate<@Nullable Direction> cullTest, int f, boolean withBlock) {
		BetterSnowConfig cfg = BetterSnowConfig.get();
		BlockState baseState = state;
		if ((f & SNOW_ABOVE) != 0 && state.hasProperty(BlockStateProperties.SNOWY) && !state.getValue(BlockStateProperties.SNOWY)) {
			// Snow on top of a grass/podzol/mycelium block shows its snowy sides.
			baseState = state.setValue(BlockStateProperties.SNOWY, true);
		}
		BlockStateModel base = SnowRules.modelOf(baseState);
		if ((f & SELF) != 0) {
			if (withBlock) {
				base.emitQuads(emitter, level, pos, baseState, random, cullTest);
			} else {
				base.emitQuads(emitter, level, pos, baseState, random, d -> false);
			}
			return;
		}

		TopProfile profile = TopProfile.of(baseState, base);
		boolean leaves = (f & WHITE) != 0;
		// Snow lies on top (a cap with only dust on it does not count: no clumps, no plaster).
		boolean snowTop = (f & SNOW_ABOVE) != 0 || (f & CAP) != 0 && SnowRules.snowLies(level, pos);
		// Leaves get snow clumps hanging off their sides; everything else drapes plain snow
		// over the top edges of its side faces (see SnowMesher).
		boolean leafFringe = cfg.fringe && leaves && profile.any && snowTop;
		boolean drape = cfg.fringe && !leaves && profile.any && !state.hasOffsetFunction();
		boolean virtualCap = (f & CAP) != 0 && !Climate.naturallySnowy(level, pos) && !SnowRules.groundUnderPhantom(level, pos);
		// Near the player, virtual snow is drawn live while it changes (see VirtualSnow).
		// (Snow drifted in under an overhang is not on the live layer: it stays in the chunk mesh.)
		// (Not on leaves: shaders sway leaves, and live snow drawn apart from them would not sway.)
		boolean liveHere = withBlock && virtualCap && (SnowRules.flags(state) & StateFlags.LEAVES) == 0
			&& VirtualSnow.isLive(pos.getX(), pos.getZ()) && SnowRules.topReach(level, pos, state) >= 1f;
		// Snow is painted into the block's own top faces, except for randomly offset models.
		boolean paint = withBlock && (f & CAP) != 0 && !liveHere && !state.hasOffsetFunction();
		boolean needBase = withBlock || leafFringe;
		Fringe.Collector col = null;
		if (needBase) {
			if (leafFringe) {
				col = Fringe.collector();
				col.passThrough = withBlock;
				emitter.pushTransform(col);
			} else if (!withBlock) {
				emitter.pushTransform(q -> false);
			}
			// Frost on plants, and snowy leaves greyed by their biome colour (see Frost#tinter).
			boolean tint = withBlock && (f & (FROST | WHITE)) != 0;
			if (tint) {
				emitter.pushTransform(Frost.tinter(level, pos, baseState, f));
			}
			if (paint) {
				SnowMesher.captureTops(emitter);
			}
			base.emitQuads(emitter, level, pos, baseState, random, cullTest);
			if (paint) {
				emitter.popTransform();
			}
			if (tint) {
				emitter.popTransform();
			}
			if (leafFringe || !withBlock) {
				emitter.popTransform();
			}
		}
		if (paint) {
			SnowMesher.emitTops(emitter, level, pos, profile, drape);
		} else if (liveHere) {
			SnowMesher.emitLiveDust(emitter, level, pos, profile);
		}
		// The cap itself only in the chunk mesh: animation snapshots draw it live.
		boolean lifted = withBlock && (f & CAP) != 0 && !liveHere && !paint;
		// The snow sheet of the host standing on this block (see SHEET_ABOVE), unless it is still
		// growing in live (an animation of the host draws it then).
		if (withBlock && (f & SHEET_ABOVE) != 0 && (SnowAnimations.hiddenMask(pos.above()) & PHANTOM) == 0) {
			BlockPos host = pos.above();
			emitter.pushTransform(q -> {
				q.translate(0f, 1f, 0f);
				return true;
			});
			SnowMesher.emitPlane(emitter, level, host, SnowRules.phantomHeight(level, host));
			emitter.popTransform();
		}
		if (lifted) {
			// Plants are randomly offset by the renderer; snow on them must not move with them.
			Vec3 off = withBlock && state.hasOffsetFunction() ? state.getOffset(pos) : Vec3.ZERO;
			boolean shift = off.lengthSqr() > 0;
			if (shift) {
				float ox = (float) -off.x, oy = (float) -off.y, oz = (float) -off.z;
				emitter.pushTransform(q -> {
					q.translate(ox, oy, oz);
					return true;
				});
			}
			if (lifted) {
				SnowMesher.emitCap(emitter, level, pos, profile, 1f, 0f, -1f, null, true, drape);
			}
			if (shift) {
				emitter.popTransform();
			}
		}
		if ((f & SNOW_ABOVE) != 0 && drape) {
			SnowMesher.emitDrapeUnder(emitter, level, pos, profile);
		}
		// Snow that fell in a steady wind is plastered on the faces it was blown against.
		int[] wind = io.github.w133y.bettersnow.compat.Wind.settled();
		if (withBlock && wind != null && snowTop && !leaves && cfg.fringe && profile.any) {
			SnowMesher.emitPlaster(emitter, level, pos, profile, plasterStage(level, pos), wind);
		}
		if (leafFringe) {
			Fringe.emit(emitter, col, pos, profile, (f & CAP) == 0, SnowSprites.leaves);
		}
		if (withBlock && (f & FROST) != 0) {
			Frost.emitOverlay(emitter, level, pos, baseState, profile);
		}
		if ((f & ICICLES) != 0) {
			Icicles.emit(emitter, level, pos, baseState);
		}
	}

	/** How thick plastered snow is here (0..3): with the snow lying around. */
	private static int plasterStage(BlockAndTintGetter level, BlockPos pos) {
		if (Climate.naturallySnowy(level, pos)) {
			float n = NaturalSnow.level();
			return 1 + (n >= 0.7f ? 1 : 0) + (n >= 0.85f ? 1 : 0);
		}
		float a = VirtualSnow.amount();
		return a >= 0.6f ? 3 : a >= 0.35f ? 2 : a >= 0.12f ? 1 : 0;
	}

	@Override
	public @Nullable Object createGeometryKey(BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random) {
		if (isChunkMeshing(level) && computeFlags(level, pos, state) != 0) {
			return null;
		}
		return wrapped.createGeometryKey(level, pos, state, random);
	}
}
