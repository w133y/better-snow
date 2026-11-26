package io.github.w133y.bettersnow.anim;

import io.github.w133y.bettersnow.BetterSnow;
import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.snow.SnowMesher;
import io.github.w133y.bettersnow.snow.SnowRules;
import io.github.w133y.bettersnow.snow.SnowyModel;
import io.github.w133y.bettersnow.snow.TopProfile;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import io.github.w133y.bettersnow.virtual.VirtualSnow;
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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Vector3fc;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Grow and melt animations for snow decorations.
 *
 * <p>Sodium and vanilla bake chunk meshes statically, so an animating position is masked out
 * of the chunk mesh ({@link #hiddenMask}) and drawn by this class instead. Caps are rebuilt
 * live from the real mesher with a progress value: snow lands in scattered tufts that thicken
 * and join up, and melts from the edges and thin parts first while turning wet and grey.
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
		/** Snapshot of everything except the cap (fringe, phantom layer, icicles). */
		MutableMesh mesh;
		float minY;
		/** Height the snapshot grows out of: down for fringe and icicles, up for ground snow. */
		float pivot;
		/** The cap is regenerated live with the current progress (snow settling spot by spot). */
		boolean cap;
		BlockState state;
		BlockAndTintGetter source;
		MutableMesh capMesh;
		float capDrawn = -1f;
		float capTop;
		/** Virtual snow level the cap is shaped with (-1 = current). */
		float fieldLevel = -1f;
		/** Scale of the snapshot at progress 0 (a snow layer growing from its old height). */
		float floor;
		/** Cap cells that were already there before (a fence that gained a rail keeps its old snow). */
		TopProfile keep;
	}

	/** Block states shown instead of the real one until the snow growing over them has settled. */
	private static final ConcurrentHashMap<Long, BlockState> OVERRIDE = new ConcurrentHashMap<>();
	private static final Long2ObjectOpenHashMap<int[]> OVERRIDE_TICKS = new Long2ObjectOpenHashMap<>();

	public static BlockState overrideState(BlockPos pos) {
		return OVERRIDE.isEmpty() ? null : OVERRIDE.get(pos.asLong());
	}

	/** Position -> decoration flags hidden from the static mesh. Read from meshing threads. */
	private static final ConcurrentHashMap<Long, Integer> HIDDEN = new ConcurrentHashMap<>();
	private static final Long2ObjectOpenHashMap<Anim> ANIMS = new Long2ObjectOpenHashMap<>();
	private static final RandomSource RANDOM = RandomSource.create();

	private SnowAnimations() {
	}

	public static int hiddenMask(BlockPos pos) {
		if (HIDDEN.isEmpty()) {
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
		OVERRIDE.clear();
		OVERRIDE_TICKS.clear();
	}

	/** Old-world view: the changed position still holds its previous state. */
	private record Before(ClientLevel level, BlockPos changed, BlockState old) implements BlockAndTintGetter {
		@Override
		public BlockState getBlockState(BlockPos pos) {
			return pos.equals(changed) ? old : level.getBlockState(pos);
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
		boolean selfHandled = selfChange(level, before, pos.immutable(), old, now);
		BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
		for (int dy = -1; dy <= 1; dy++) {
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					q.setWithOffset(pos, dx, dy, dz);
					BlockState nowState = level.getBlockState(q);
					BlockState oldState = before.getBlockState(q);
					int fNew = SnowyModel.computeFlags(level, q, nowState) & SnowyModel.ANIMATED;
					int fOld = SnowyModel.computeFlags(before, q, oldState) & SnowyModel.ANIMATED;
					boolean self = dx == 0 && dy == 0 && dz == 0;
					if (self && selfHandled) {
						continue;
					}
					if (self && old.getBlock() != now.getBlock() && !SnowRules.isSnowMaterial(old) && !SnowRules.isSnowMaterial(now)) {
						// The host block itself was swapped or broken: snow just puffs away.
						if (fOld != 0) {
							puff(level, pos);
						}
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
					if ((fNew & SnowyModel.SNOW_ABOVE) != 0 || !level.getBlockState(q.above()).isAir()) {
						gone &= ~SnowyModel.CAP;
					}
					int dist = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
					if (grown != 0) {
						startGrow(level, q.immutable(), nowState, grown, dist * cfg.waveDelayTicks);
					}
					if (gone != 0) {
						startMelt(before, q.immutable(), oldState, gone, dist * cfg.waveDelayTicks);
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
		// A snow layer gaining or losing layers grows / sinks from its old height.
		if (old.is(Blocks.SNOW) && now.is(Blocks.SNOW)) {
			int lo = old.getValue(SnowLayerBlock.LAYERS), ln = now.getValue(SnowLayerBlock.LAYERS);
			if (lo == ln) {
				return true;
			}
			if (ln > lo) {
				Anim a = start(level, pos, now, SnowyModel.SELF, 0, Kind.GROW);
				if (a != null) {
					a.floor = lo / (float) ln;
					a.pivot = 0f;
					HIDDEN.merge(pos.asLong(), SnowyModel.SELF, (x, y) -> x | y);
				}
			} else {
				Anim a = start(before, pos, old, SnowyModel.SELF, 0, Kind.MELT);
				if (a != null) {
					a.floor = ln / (float) lo;
					a.pivot = 0f;
				}
			}
			return true;
		}
		if (old.getBlock() != now.getBlock()) {
			return false;
		}
		// Grass/podzol/mycelium turning snowy: keep the old look until the snow above has grown.
		if (old.hasProperty(BlockStateProperties.SNOWY) && !old.getValue(BlockStateProperties.SNOWY) && now.getValue(BlockStateProperties.SNOWY)) {
			OVERRIDE.put(pos.asLong(), old);
			OVERRIDE_TICKS.put(pos.asLong(), new int[]{Math.round(cfg.growTicks / cfg.animationSpeed) + 2});
			return true;
		}
		// Same block, new shape (a fence gaining a rail): only the new part of the cap settles in.
		int fOld = SnowyModel.computeFlags(before, pos, old), fNew = SnowyModel.computeFlags(level, pos, now);
		if ((fOld & SnowyModel.CAP) != 0 && (fNew & SnowyModel.CAP) != 0) {
			TopProfile po = SnowRules.profileOf(old);
			if (po != SnowRules.profileOf(now)) {
				Anim a = start(level, pos, now, SnowyModel.CAP, 0, Kind.GROW);
				if (a != null) {
					a.keep = po;
					HIDDEN.merge(pos.asLong(), SnowyModel.CAP, (x, y) -> x | y);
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
			if (prev != null && prev.kind == Kind.GROW) {
				a.mask |= prev.mask;
			}
		}
	}

	private static void startMelt(BlockAndTintGetter before, BlockPos pos, BlockState oldState, int mask, int delay) {
		start(before, pos, oldState, mask, delay, Kind.MELT);
	}

	private static Anim start(BlockAndTintGetter source, BlockPos pos, BlockState state, int mask, int delay, Kind kind) {
		if (!room()) {
			return null;
		}
		BetterSnowConfig cfg = BetterSnowConfig.get();
		boolean cap = (mask & SnowyModel.CAP) != 0;
		int rest = cap ? mask & ~SnowyModel.CAP : mask;
		MutableMesh mesh = rest != 0 ? snapshot(source, pos, state, rest) : null;
		if (mesh == null && !cap) {
			return null;
		}
		Anim a = new Anim();
		a.kind = kind;
		a.pos = pos;
		a.mask = mask;
		a.delay = delay;
		int ticks = kind == Kind.GROW ? cfg.growTicks : cfg.meltTicks;
		a.duration = Math.max(4, Math.round(ticks / cfg.animationSpeed));
		a.mesh = mesh;
		a.minY = mesh != null ? minY(mesh) : 0f;
		a.pivot = mesh != null ? pivot(state, rest, a.minY) : 0f;
		a.cap = cap;
		a.state = state;
		a.source = source;
		a.capTop = cap ? SnowRules.profileOf(state).maxHeight : 0f;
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

	private static void release(BlockPos pos, int mask) {
		HIDDEN.computeIfPresent(pos.asLong(), (k, m) -> (m & ~mask) == 0 ? null : m & ~mask);
		{
			Minecraft mc = Minecraft.getInstance();
			if (mc.level != null) {
				mc.level.setSectionDirtyWithNeighbors(SectionPos.blockToSectionCoord(pos.getX()),
					SectionPos.blockToSectionCoord(pos.getY()), SectionPos.blockToSectionCoord(pos.getZ()));
			}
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

	/** Rebuilds the live cap when its progress has moved enough to be visible. */
	private static void updateCap(Anim a, float reveal, float wet) {
		if (!a.cap || Math.abs(reveal - a.capDrawn) < 0.008f) {
			return;
		}
		if (a.capMesh == null) {
			a.capMesh = Renderer.get().mutableMesh();
		}
		a.capMesh.clear();
		SnowMesher.emitCap(a.capMesh.emitter(), a.source, a.pos, SnowRules.profileOf(a.state), reveal, wet, a.fieldLevel, a.keep);
		a.capDrawn = reveal;
	}

	private static float pivot(BlockState state, int mask, float minY) {
		if ((mask & SnowyModel.SNOW_ABOVE) != 0) {
			float top = SnowRules.profileOf(state).maxHeight;
			return Float.isNaN(top) ? minY : top;
		}
		if ((mask & (SnowyModel.ICICLES | SnowyModel.PHANTOM)) != 0) {
			return 0f; // icicles hang down from the top; snow inside a host rises from the ground
		}
		return minY;
	}

	private static float minY(MutableMesh mesh) {
		float[] m = {Float.MAX_VALUE};
		mesh.forEach(q -> {
			for (int i = 0; i < 4; i++) {
				m[0] = Math.min(m[0], q.y(i));
			}
		});
		return m[0];
	}

	private static void puff(ClientLevel level, BlockPos pos) {
		if (!BetterSnowConfig.get().animationParticles) {
			return;
		}
		for (int i = 0; i < 6; i++) {
			level.addParticle(ParticleTypes.SNOWFLAKE, pos.getX() + RANDOM.nextFloat(), pos.getY() + 0.8 + RANDOM.nextFloat() * 0.4,
				pos.getZ() + RANDOM.nextFloat(), (RANDOM.nextFloat() - 0.5) * 0.05, 0.02, (RANDOM.nextFloat() - 0.5) * 0.05);
		}
	}

	public static void tick(ClientLevel level) {
		if (!OVERRIDE_TICKS.isEmpty()) {
			ObjectIterator<Long2ObjectOpenHashMap.Entry<int[]>> ot = OVERRIDE_TICKS.long2ObjectEntrySet().fastIterator();
			while (ot.hasNext()) {
				Long2ObjectOpenHashMap.Entry<int[]> e = ot.next();
				if (--e.getValue()[0] <= 0) {
					long key = e.getLongKey();
					ot.remove();
					OVERRIDE.remove(key);
					BlockPos bp = BlockPos.of(key);
					level.setSectionDirtyWithNeighbors(SectionPos.blockToSectionCoord(bp.getX()),
						SectionPos.blockToSectionCoord(bp.getY()), SectionPos.blockToSectionCoord(bp.getZ()));
				}
			}
		}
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
			a.age++;
			float prog = progress(a, 0f);
			if (particles && a.kind == Kind.GROW && prog < 0.85f && RANDOM.nextInt(5) == 0) {
				// Flakes still drifting down onto the settling snow.
				level.addParticle(ParticleTypes.SNOWFLAKE, a.pos.getX() + RANDOM.nextFloat(), a.pos.getY() + 1.3 + RANDOM.nextFloat() * 0.8,
					a.pos.getZ() + RANDOM.nextFloat(), (RANDOM.nextFloat() - 0.5) * 0.02, -0.04, (RANDOM.nextFloat() - 0.5) * 0.02);
			}
			if (particles && a.kind == Kind.MELT && prog > 0.15f && RANDOM.nextInt(28) == 0) {
				// Meltwater running off the edge.
				boolean alongX = RANDOM.nextBoolean();
				float e = RANDOM.nextBoolean() ? -0.02f : 1.02f, r = RANDOM.nextFloat();
				double y = a.pos.getY() + (a.cap ? a.capTop : a.minY);
				level.addParticle(ParticleTypes.DRIPPING_WATER, a.pos.getX() + (alongX ? r : e), y, a.pos.getZ() + (alongX ? e : r), 0, 0, 0);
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
		float partial = ctx.levelState().worldPartialTicks;
		Vec3 cam = ctx.levelState().cameraRenderState.pos;
		PoseStack ps = ctx.poseStack();
		for (Anim a : ANIMS.values()) {
			if (a.delay > 0 && a.kind == Kind.GROW) {
				continue; // not there yet
			}
			// Melting snow waiting for its wave is still lying there in full (progress 1).
			float p = a.delay > 0 ? 1f : progress(a, partial);
			float wet = a.kind == Kind.MELT ? Math.min(1f, (1f - p) * 1.6f) : 0f;
			updateCap(a, p, wet);
			int light = lightAt(level, a.pos);
			ps.pushPose();
			ps.translate(a.pos.getX() - cam.x, a.pos.getY() - cam.y, a.pos.getZ() - cam.z);
			if (a.capMesh != null && a.capDrawn > 0f) {
				MutableMesh cap = a.capMesh;
				ctx.submitNodeCollector().submitCustomGeometry(ps, RenderTypes.cutoutMovingBlock(), (pose, buf) ->
					cap.forEach(qv -> putQuad(pose, buf, qv, 0f, 1f, 0f, light)));
			}
			// Fringe, ground snow and icicles grow out of / sink into their base, smoothly.
			float sy = a.floor + (1f - a.floor) * (p * p * (3f - 2f * p));
			if (a.mesh != null && sy > 0.002f) {
				MutableMesh mesh = a.mesh;
				float pivot = a.pivot, dk = wet * 0.25f;
				ctx.submitNodeCollector().submitCustomGeometry(ps, RenderTypes.cutoutMovingBlock(), (pose, buf) ->
					mesh.forEach(qv -> putQuad(pose, buf, qv, pivot, sy, dk, light)));
			}
			ps.popPose();
		}
	}

	private static int lightAt(ClientLevel level, BlockPos p) {
		return LightCoordsUtil.pack(Math.max(level.getBrightness(LightLayer.BLOCK, p), level.getBrightness(LightLayer.BLOCK, p.above())),
			Math.max(level.getBrightness(LightLayer.SKY, p), level.getBrightness(LightLayer.SKY, p.above())));
	}

	private static void putQuad(PoseStack.Pose pose, VertexConsumer buf, QuadView q, float pivot, float sy, float darken, int light) {
		Vector3fc n = q.faceNormal();
		float shade = n.y() > 0.5f ? 1f : n.y() < -0.5f ? 0.5f : Math.abs(n.x()) > Math.abs(n.z()) ? 0.6f : 0.8f;
		shade *= 1f - darken;
		for (int i = 0; i < 4; i++) {
			float y = pivot + (q.y(i) - pivot) * sy;
			int c = ARGB.scaleRGB(q.color(i), shade);
			buf.addVertex(pose, q.x(i), y, q.z(i)).setColor(c).setUv(q.u(i), q.v(i)).setLight(light).setNormal(pose, n.x(), n.y(), n.z());
		}
	}
}
