package io.github.w133y.bettersnow.anim;

import io.github.w133y.bettersnow.compat.ImmersiveVfxCompat;
import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.snow.SnowMesher;
import io.github.w133y.bettersnow.snow.SnowRules;
import io.github.w133y.bettersnow.snow.SnowyModel;
import io.github.w133y.bettersnow.snow.TopProfile;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import net.fabricmc.fabric.api.client.renderer.v1.Renderer;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableMesh;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Vector3fc;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Grow and melt animations for the flat snow, all in pixel steps: nothing scales, nothing
 * appears as a block. Real snow layers are vanilla blocks and are not animated.
 *
 * <p>Sodium and vanilla bake chunk meshes statically, so an animating position is masked out
 * of the chunk mesh ({@link #hiddenMask}) and drawn by this class instead:
 * <ul>
 * <li>snow on a block top, and the flat snow inside a plant or fence standing among snow
 *     layers, is rebuilt from the real mesher with a progress value: it lands pixel by pixel in
 *     noise order and melts from the edges first, turning wet and grey; the fringe on the
 *     sides reveals along with it;</li>
 * <li>hanging decorations (fringe under a snow layer, snowy leaf clumps, icicles) grow down
 *     from their top edge one pixel at a time.</li>
 * </ul>
 * When growth finishes the mask is lifted and the section re-meshed ("baked") with identical
 * geometry; the live copy keeps drawing a few more ticks so the hand-over is invisible.
 */
public final class SnowAnimations {
	/**
	 * Ticks the live copy keeps drawing after baking. Chunk re-meshing is asynchronous (and slower
	 * under Sodium with many dirty sections), so this is generous: a double-drawn identical mesh is
	 * invisible, a gap would flicker.
	 */
	private static final int BAKE_OVERLAP_TICKS = 40;

	private enum Kind { GROW, MELT }

	private static final class Anim {
		Kind kind;
		BlockPos pos;
		int mask;
		int delay;
		int duration;
		int age;
		boolean baked;
		int bakedAge;
		/** Hanging decorations (fringe under real snow, leaf clumps, icicles): revealed top down. */
		MutableMesh hanging;
		/** Snow on the block top, regenerated live with the current progress. */
		boolean cap;
		/** Flat snow inside a host standing among real snow layers, at this height. */
		boolean phantom;
		float phantomY;
		BlockState state;
		BlockAndTintGetter source;
		MutableMesh live;
		float drawn = -1f;
		/** Virtual snow level the cap is shaped with (-1 = current). */
		float fieldLevel = -1f;
		/** Cap cells that were already there before (a fence that gained a rail keeps its old snow). */
		TopProfile keep;
		/** Height meltwater drips from. */
		float dripY;
	}

	/**
	 * Whether the map below may hold anything: meshing threads ask for every block, and a
	 * concurrent map's own isEmpty sums its counters each time. Set on every insert, cleared
	 * by the main thread once the map is empty.
	 */
	private static volatile boolean anyHidden;

	/** Position -> decoration flags hidden from the static mesh. Read from meshing threads. */
	private static final ConcurrentHashMap<Long, Integer> HIDDEN = new ConcurrentHashMap<>();
	private static final Long2ObjectOpenHashMap<Anim> ANIMS = new Long2ObjectOpenHashMap<>();
	private static final RandomSource RANDOM = RandomSource.create();

	private SnowAnimations() {
	}

	public static int hiddenMask(BlockPos pos) {
		if (!anyHidden) {
			return 0;
		}
		Integer m = HIDDEN.get(pos.asLong());
		return m == null ? 0 : m;
	}

	public static boolean isAnimating(BlockPos pos) {
		return hiddenMask(pos) != 0;
	}

	public static void clear() {
		ANIMS.clear();
		HIDDEN.clear();
	}

	/** Old-world view: the changed position still holds its previous state. */
	private record Before(ClientLevel level, BlockPos changed, BlockState old) implements BlockAndTintGetter, SnowRules.SkyView {
		@Override
		public BlockState getBlockState(BlockPos pos) {
			return pos.equals(changed) ? old : level.getBlockState(pos);
		}

		/** Sky exposure as it was before the change (the client heightmap is already updated). */
		@Override
		public boolean skyExposed(BlockPos pos, Heightmap.Types type) {
			int top = level.getHeight(type, pos.getX(), pos.getZ());
			if (pos.getX() != changed.getX() || pos.getZ() != changed.getZ() || changed.getY() < pos.getY()) {
				return pos.getY() >= top;
			}
			BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
			for (int y = pos.getY(), end = Math.max(top, changed.getY() + 1); y < end; y++) {
				if (type.isOpaque().test(getBlockState(m.set(pos.getX(), y, pos.getZ())))) {
					return false;
				}
			}
			return true;
		}

		@Override
		public net.minecraft.world.level.material.FluidState getFluidState(BlockPos pos) {
			return getBlockState(pos).getFluidState();
		}

		@Override
		public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos pos) {
			return level.getBlockEntity(pos);
		}

		@Override
		public net.minecraft.world.level.CardinalLighting cardinalLighting() {
			return level.cardinalLighting();
		}

		@Override
		public net.minecraft.world.level.lighting.LevelLightEngine getLightEngine() {
			return level.getLightEngine();
		}

		@Override
		public int getBlockTint(BlockPos pos, net.minecraft.world.level.ColorResolver resolver) {
			return level.getBlockTint(pos, resolver);
		}

		@Override
		public int getHeight() {
			return level.getHeight();
		}

		@Override
		public int getMinY() {
			return level.getMinY();
		}
	}

	private static int ticks(int configured) {
		return Math.max(4, Math.round(configured / BetterSnowConfig.get().animationSpeed));
	}

	/** Called on the main thread when a block changes on the client, before re-meshing. */
	public static void onBlockChanged(ClientLevel level, BlockPos pos, BlockState old, BlockState now) {
		BetterSnowConfig cfg = BetterSnowConfig.get();
		if (!cfg.animations || old == now) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.player.blockPosition().distSqr(pos) > (double) cfg.animationDistance * cfg.animationDistance) {
			return;
		}
		Before before = new Before(level, pos.immutable(), old);
		if (selfChange(level, before, pos.immutable(), old, now)) {
			return;
		}
		BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
		for (int dy = -1; dy <= 1; dy++) {
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					q.setWithOffset(pos, dx, dy, dz);
					BlockState nowState = level.getBlockState(q);
					BlockState oldState = before.getBlockState(q);
					// Real snow layers are vanilla blocks: they come and go as the game places them.
					int fNew = SnowyModel.computeFlags(level, q, nowState) & SnowyModel.ANIMATED & ~SnowyModel.SELF;
					int fOld = SnowyModel.computeFlags(before, q, oldState) & SnowyModel.ANIMATED & ~SnowyModel.SELF;
					boolean self = dx == 0 && dy == 0 && dz == 0;
					if (self && old.getBlock() != now.getBlock()) {
						// The host block itself was swapped or broken: the snow on it is gone with it.
						fOld = 0;
					}
					// Snow still growing in where it can no longer be (buried, block gone): stop drawing it.
					Anim cur = ANIMS.get(q.asLong());
					if (cur != null && cur.kind == Kind.GROW && (cur.mask & ~fNew) != 0) {
						ANIMS.remove(q.asLong());
						release(q, cur.mask);
					}
					int grown = fNew & ~fOld;
					// A snow layer replaced by a fence or plant: the snow was already there, at the
					// ground and at the layer's height, so nothing new grows in.
					if ((fOld & SnowyModel.SNOW_ABOVE) != 0) {
						grown &= ~SnowyModel.CAP;
					}
					if (oldState.is(Blocks.SNOW)) {
						grown &= ~SnowyModel.PHANTOM;
					}
					int gone = fOld & ~fNew;
					// A cap replaced by real snow on top is not a melt, and snow buried under a newly
					// placed block is simply gone (it would poke out of the block's sides).
					BlockState above = level.getBlockState(q.above());
					if ((fNew & SnowyModel.SNOW_ABOVE) != 0 || !above.isAir() && !SnowRules.isPhantomHost(above)) {
						gone &= ~SnowyModel.CAP;
					}
					int dist = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
					if (grown != 0) {
						startGrow(level, q.immutable(), nowState, grown, dist * cfg.waveDelayTicks);
					}
					if (gone != 0) {
						start(before, q.immutable(), oldState, gone, dist * cfg.waveDelayTicks, Kind.MELT);
					}
				}
			}
		}
	}

	/**
	 * Changes of the block itself that keep its snow but alter it: these would otherwise pop.
	 *
	 * @return true when fully handled here
	 */
	private static boolean selfChange(ClientLevel level, Before before, BlockPos pos, BlockState old, BlockState now) {
		BetterSnowConfig cfg = BetterSnowConfig.get();
		if (old.getBlock() != now.getBlock() || old.is(Blocks.SNOW)) {
			return false;
		}
		// (Grass turning snowy under a new snow layer shows its snowy side at once: vanilla layers
		// appear at once too, and the fringe under the layer settles in from the loop in onBlockChanged.)
		// Same block, new shape (a fence gaining a rail): only the new part of the cap settles in.
		int fOld = SnowyModel.computeFlags(before, pos, old), fNew = SnowyModel.computeFlags(level, pos, now);
		if ((fOld & SnowyModel.CAP) != 0 && (fNew & SnowyModel.CAP) != 0) {
			TopProfile po = SnowRules.profileOf(old);
			if (po != SnowRules.profileOf(now)) {
				Anim a = start(level, pos, now, SnowyModel.CAP, 0, Kind.GROW);
				if (a != null) {
					a.keep = po;
					HIDDEN.merge(pos.asLong(), SnowyModel.CAP, (x, y) -> x | y);
					anyHidden = true;
				}
			}
			return (fOld & ~SnowyModel.CAP) == (fNew & ~SnowyModel.CAP);
		}
		return false;
	}

	private static MutableMesh snapshot(BlockAndTintGetter level, BlockPos pos, BlockState state, int mask) {
		MutableMesh mesh = Renderer.get().mutableMesh();
		SnowyModel.emit(mesh.emitter(), level, pos, state, RandomSource.create(state.getSeed(pos)), d -> false, mask, false);
		return mesh.size() == 0 ? null : mesh;
	}

	private static boolean room() {
		return ANIMS.size() < BetterSnowConfig.get().maxAnimations;
	}

	private static void startGrow(ClientLevel level, BlockPos pos, BlockState state, int mask, int delay) {
		Anim prev = ANIMS.get(pos.asLong());
		Anim a = start(level, pos, state, mask, delay, Kind.GROW);
		if (a != null) {
			HIDDEN.merge(pos.asLong(), mask, (x, y) -> x | y);
			anyHidden = true;
			if (prev != null && prev.kind == Kind.GROW) {
				a.mask |= prev.mask;
			}
		}
	}

	private static Anim start(BlockAndTintGetter source, BlockPos pos, BlockState state, int mask, int delay, Kind kind) {
		if (!room()) {
			return null;
		}
		BetterSnowConfig cfg = BetterSnowConfig.get();
		Anim a = new Anim();
		a.kind = kind;
		a.pos = pos;
		a.mask = mask;
		a.delay = delay;
		a.duration = ticks(kind == Kind.GROW ? cfg.growTicks : cfg.meltTicks);
		a.state = state;
		a.source = source;
		a.cap = (mask & SnowyModel.CAP) != 0;
		a.phantom = (mask & SnowyModel.PHANTOM) != 0;
		if (a.phantom) {
			a.phantomY = SnowRules.phantomHeight(source, pos);
			a.phantom = a.phantomY > 0f;
		}
		// Hanging parts: what is left once the live parts are taken out (emit draws no cap and
		// no phantom sheet without the block, so the snapshot holds just the hanging things).
		a.hanging = snapshot(source, pos, state, mask);
		if (a.hanging == null && !a.cap && !a.phantom) {
			return null;
		}
		a.dripY = a.cap ? SnowRules.profileOf(state).maxHeight : a.phantom ? a.phantomY : top(a.hanging);
		Anim prev = ANIMS.put(pos.asLong(), a);
		if (prev != null && prev.kind == Kind.GROW && !prev.baked) {
			// The replaced animation will never bake: hand its hidden parts to the new one
			// (released when it bakes) or release them now.
			if (kind == Kind.GROW) {
				a.mask |= prev.mask;
			} else {
				release(pos, prev.mask);
			}
		}
		return a;
	}

	private static float top(MutableMesh mesh) {
		float[] m = {0f};
		mesh.forEach(q -> {
			for (int i = 0; i < 4; i++) {
				m[0] = Math.max(m[0], q.y(i));
			}
		});
		return m[0];
	}

	private static void release(BlockPos pos, int mask) {
		HIDDEN.computeIfPresent(pos.asLong(), (k, m) -> (m & ~mask) == 0 ? null : m & ~mask);
		Minecraft mc = Minecraft.getInstance();
		if (mc.level != null) {
			mc.level.setSectionDirtyWithNeighbors(SectionPos.blockToSectionCoord(pos.getX()),
				SectionPos.blockToSectionCoord(pos.getY()), SectionPos.blockToSectionCoord(pos.getZ()));
		}
	}

	/** Settled fraction 0..1 of an animation at a moment. */
	private static float progress(Anim a, float partial) {
		float t = Math.clamp((a.age + partial) / a.duration, 0f, 1f);
		if (a.kind == Kind.GROW) {
			return a.baked ? 1f : 1f - (1f - t) * (1f - t);
		}
		return 1f - t;
	}

	/** Rebuilds the live parts when their progress has moved enough to show. */
	private static void updateLive(Anim a, float p, float wet) {
		if (!a.cap && !a.phantom || Math.abs(p - a.drawn) < 0.006f) {
			return;
		}
		if (a.live == null) {
			a.live = Renderer.get().mutableMesh();
		}
		a.live.clear();
		var e = a.live.emitter();
		if (a.cap) {
			SnowMesher.emitCap(e, a.source, a.pos, SnowRules.profileOf(a.state), p, wet, a.fieldLevel, a.keep, true, true, false);
		}
		if (a.phantom) {
			SnowMesher.emitCap(e, a.source, a.pos, TopProfile.flat(a.phantomY), p, wet, -1f, null, false, false);
		}
		a.drawn = p;
	}

	public static void tick(ClientLevel level) {
		anyHidden = !HIDDEN.isEmpty();
		if (!HIDDEN.isEmpty() && (level.getGameTime() % 20) == 0) {
			for (Long key : HIDDEN.keySet()) {
				if (!ANIMS.containsKey(key.longValue())) {
					release(BlockPos.of(key), ~0);
				}
			}
		}
		if (ANIMS.isEmpty()) {
			return;
		}
		boolean particles = BetterSnowConfig.get().animationParticles;
		ObjectIterator<Long2ObjectOpenHashMap.Entry<Anim>> it = ANIMS.long2ObjectEntrySet().fastIterator();
		while (it.hasNext()) {
			Anim a = it.next().getValue();
			if (a.delay > 0) {
				a.delay--;
				continue;
			}
			if (a.age == 0 && a.kind == Kind.GROW && ImmersiveVfxCompat.placing(a.pos)) {
				continue; // ImmersiveVFX is still springing the block into place: snow lands after it
			}
			a.age++;
			if (particles && a.kind == Kind.MELT && progress(a, 0f) > 0.15f && RANDOM.nextInt(28) == 0) {
				// Meltwater running off the edge.
				boolean alongX = RANDOM.nextBoolean();
				float e = RANDOM.nextBoolean() ? -0.02f : 1.02f, r = RANDOM.nextFloat();
				level.addParticle(ParticleTypes.DRIPPING_WATER, a.pos.getX() + (alongX ? r : e), a.pos.getY() + a.dripY,
					a.pos.getZ() + (alongX ? e : r), 0, 0, 0);
			}
			if (a.age >= a.duration) {
				if (a.kind == Kind.MELT) {
					it.remove();
				} else if (!a.baked) {
					// Bake: the static mesh takes over on the next rebuild of this section.
					a.baked = true;
					HIDDEN.computeIfPresent(a.pos.asLong(), (k, m) -> (m & ~a.mask) == 0 ? null : m & ~a.mask);
					level.setSectionDirtyWithNeighbors(SectionPos.blockToSectionCoord(a.pos.getX()),
						SectionPos.blockToSectionCoord(a.pos.getY()), SectionPos.blockToSectionCoord(a.pos.getZ()));
				} else if (++a.bakedAge > BAKE_OVERLAP_TICKS) {
					it.remove();
				}
			}
		}
	}

	public static void render(LevelRenderContext ctx) {
		if (ANIMS.isEmpty()) {
			return;
		}
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return;
		}
		float partial = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);
		Vec3 cam = ctx.levelState().cameraRenderState.pos;
		PoseStack ps = ctx.poseStack();
		for (Anim a : ANIMS.values()) {
			if (a.delay > 0 && a.kind == Kind.GROW) {
				continue; // not there yet
			}
			// Melting snow waiting for its wave is still lying there in full (progress 1).
			float p = a.delay > 0 ? 1f : progress(a, partial);
			float wet = a.kind == Kind.MELT ? Math.min(1f, (1f - p) * 1.6f) : 0f;
			updateLive(a, p, wet);
			int light = lightAt(level, a.pos);
			ps.pushPose();
			ps.translate(a.pos.getX() - cam.x, a.pos.getY() - cam.y, a.pos.getZ() - cam.z);
			if (a.live != null && a.drawn > 0f) {
				MutableMesh live = a.live;
				ctx.submitNodeCollector().submitCustomGeometry(ps, RenderTypes.cutoutMovingBlock(), (pose, buf) ->
					live.forEach(qv -> putQuad(pose, buf, qv, -10f, 0f, light)));
			}
			// Hanging parts follow the snow above them: they start once it has mostly settled
			// and grow down one pixel at a time.
			float k = Math.clamp((p - 0.45f) / 0.55f, 0f, 1f);
			if (a.hanging != null && k > 0f) {
				MutableMesh mesh = a.hanging;
				float dk = wet * 0.25f;
				ctx.submitNodeCollector().submitCustomGeometry(ps, RenderTypes.cutoutMovingBlock(), (pose, buf) ->
					mesh.forEach(qv -> {
						float top = Math.max(Math.max(qv.y(0), qv.y(1)), Math.max(qv.y(2), qv.y(3)));
						float bot = Math.min(Math.min(qv.y(0), qv.y(1)), Math.min(qv.y(2), qv.y(3)));
						float shown = (float) Math.ceil(k * (top - bot) * 16f - 1e-3f) / 16f;
						putQuad(pose, buf, qv, top - shown, dk, light);
					}));
			}
			ps.popPose();
		}
	}

	private static int lightAt(ClientLevel level, BlockPos p) {
		return LightCoordsUtil.pack(Math.max(level.getBrightness(LightLayer.BLOCK, p), level.getBrightness(LightLayer.BLOCK, p.above())),
			Math.max(level.getBrightness(LightLayer.SKY, p), level.getBrightness(LightLayer.SKY, p.above())));
	}

	/**
	 * Draws a quad, cut off below {@code cutY}: vertices under the cut move up their vertical
	 * edge to it, with texture coordinates following (a hanging part revealed from the top).
	 */
	private static void putQuad(PoseStack.Pose pose, VertexConsumer buf, QuadView q, float cutY, float darken, int light) {
		Vector3fc n = q.faceNormal();
		float shade = n.y() > 0.5f ? 1f : n.y() < -0.5f ? 0.5f : Math.abs(n.x()) > Math.abs(n.z()) ? 0.6f : 0.8f;
		shade *= 1f - darken;
		float[] ys = new float[4], us = new float[4], vs = new float[4];
		for (int i = 0; i < 4; i++) {
			ys[i] = q.y(i);
			us[i] = q.u(i);
			vs[i] = q.v(i);
			if (ys[i] >= cutY) {
				continue;
			}
			// Partner: the vertex straight above on the same vertical edge.
			int j = -1;
			for (int k = 0; k < 4; k++) {
				if (k != i && Math.abs(q.x(k) - q.x(i)) < 1e-4f && Math.abs(q.z(k) - q.z(i)) < 1e-4f && q.y(k) > q.y(i)) {
					j = k;
				}
			}
			if (j < 0 || q.y(j) <= cutY) {
				return; // not a vertical quad, or entirely below the cut
			}
			float t = (q.y(j) - cutY) / (q.y(j) - q.y(i));
			ys[i] = cutY;
			us[i] = q.u(j) + (q.u(i) - q.u(j)) * t;
			vs[i] = q.v(j) + (q.v(i) - q.v(j)) * t;
		}
		for (int i = 0; i < 4; i++) {
			int c = ARGB.scaleRGB(q.color(i), shade);
			buf.addVertex(pose, q.x(i), ys[i], q.z(i)).setColor(c).setUv(us[i], vs[i]).setLight(Math.max(light, q.lightmap(i)))
				.setNormal(pose, n.x(), n.y(), n.z());
		}
	}
}
