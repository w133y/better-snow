package io.github.w133y.bettersnow.decor;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.snow.Climate;
import io.github.w133y.bettersnow.snow.SnowMesher;
import io.github.w133y.bettersnow.snow.SnowRules;
import io.github.w133y.bettersnow.snow.SnowSprites;
import io.github.w133y.bettersnow.snow.SnowyModel;
import io.github.w133y.bettersnow.snow.TopProfile;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Footprints in snow. Every living thing walking on snow (real layers, caps, virtual snow)
 * leaves alternating prints on the visible snow surface. Prints press in over a few ticks and
 * fade away slowly; falling snow fills them faster. Purely client-side.
 */
public final class Footprints {
	private static final int MAX_PRINTS = 2048;
	private static final double RANGE = 48;
	private static final int PRESS_TICKS = 4;
	private static final int LIFE_TICKS = 20 * 150;
	private static final int FADE_TICKS = 20 * 40;

	private record Print(double x, double y, double z, float yaw, boolean paw) {
	}

	private static final class Live {
		final Print print;
		float age;

		Live(Print print) {
			this.print = print;
		}
	}

	private static final class Track {
		double x, y, z;
		double travelled;
		boolean left;
	}

	private static final ArrayDeque<Live> PRINTS = new ArrayDeque<>();
	private static final Int2ObjectOpenHashMap<Track> TRACKS = new Int2ObjectOpenHashMap<>();

	private Footprints() {
	}

	public static void clear() {
		PRINTS.clear();
		TRACKS.clear();
	}

	/** Paws for animals, boots for players and humanoid monsters. */
	private static boolean paw(Entity e) {
		return !(e instanceof Player) && !(e instanceof Monster);
	}

	public static void tick(ClientLevel level) {
		BetterSnowConfig cfg = BetterSnowConfig.get();
		Minecraft mc = Minecraft.getInstance();
		// With Residuum installed and its footprints on, it draws them, on Winter Coat's snow too (see ResiduumLink)
		if (!cfg.footprints || mc.player == null || io.github.w133y.bettersnow.compat.ResiduumLink.residuumPrints()) {
			if (!PRINTS.isEmpty()) {
				clear();
			}
			return;
		}
		// Age prints; falling snow fills them faster.
		boolean snowing = level.isRaining();
		for (Iterator<Live> it = PRINTS.iterator(); it.hasNext(); ) {
			Live p = it.next();
			float speed = 1f;
			if (snowing) {
				BlockPos bp = BlockPos.containing(p.print.x(), p.print.y(), p.print.z());
				if (Climate.naturallySnowy(level, bp) || Climate.virtualSnowfall(level, bp)) {
					speed = 6f;
				}
			}
			p.age += speed;
			if (p.age >= LIFE_TICKS) {
				it.remove();
			}
		}
		Int2ObjectOpenHashMap<Track> seen = new Int2ObjectOpenHashMap<>();
		Vec3 me = mc.player.position();
		for (Entity e : level.entitiesForRendering()) {
			if (!(e instanceof LivingEntity le) || e.isSpectator() || e.position().distanceToSqr(me) > RANGE * RANGE
				|| (e instanceof Player pl && pl.getAbilities().flying)) {
				continue;
			}
			Track t = TRACKS.get(e.getId());
			if (t == null) {
				t = new Track();
				t.x = e.getX();
				t.y = e.getY();
				t.z = e.getZ();
			}
			seen.put(e.getId(), t);
			double dx = e.getX() - t.x, dy = e.getY() - t.y, dz = e.getZ() - t.z;
			t.x = e.getX();
			t.y = e.getY();
			t.z = e.getZ();
			double d = Math.sqrt(dx * dx + dz * dz);
			if (!grounded(level, e, dy) || d < 1e-4 || d > 2.0) {
				continue; // standing, in the air, or teleported
			}
			t.travelled += d;
			boolean paw = paw(e);
			float width = le.getBbWidth();
			double stride = paw ? Math.max(0.35, width * 0.6) : 0.62;
			while (t.travelled >= stride) {
				t.travelled -= stride;
				t.left = !t.left;
				float yaw = (float) Math.atan2(dz, dx);
				double side = (t.left ? 1 : -1) * (paw ? Math.max(0.08, width * 0.2) : 0.13);
				double px = e.getX() - Math.sin(yaw) * side, pz = e.getZ() + Math.cos(yaw) * side;
				float top = surfaceTop(level, px, e.getY(), pz);
				if (Float.isNaN(top)) {
					continue;
				}
				if (PRINTS.size() >= MAX_PRINTS) {
					PRINTS.removeFirst();
				}
				PRINTS.addLast(new Live(new Print(px, top, pz, yaw, paw)));
			}
		}
		TRACKS.clear();
		TRACKS.putAll(seen);
	}

	/**
	 * Walking on something. The onGround flag is unreliable for other entities on the client and
	 * right after teleports, so this also checks for a solid surface just below the feet.
	 */
	public static boolean grounded(ClientLevel level, Entity e, double dy) {
		if (e.onGround()) {
			return true;
		}
		if (Math.abs(dy) > 0.1) {
			return false;
		}
		BlockPos below = BlockPos.containing(e.getX(), e.getY() - 0.05, e.getZ());
		BlockState bs = level.getBlockState(below);
		return !bs.getCollisionShape(level, below).isEmpty() && e.getY() - (below.getY() + bs.getCollisionShape(level, below).max(net.minecraft.core.Direction.Axis.Y)) < 0.1;
	}

	/**
	 * World height of the visible snow surface under a point, or NaN where there is no snow.
	 * Uses what is drawn (layers, caps, virtual snow), never the collision box.
	 */
	public static float surfaceTop(ClientLevel level, double x, double y, double z) {
		BlockPos feet = BlockPos.containing(x, y + 0.05, z);
		BlockState fs = level.getBlockState(feet);
		if (fs.is(Blocks.SNOW)) {
			return feet.getY() + fs.getValue(SnowLayerBlock.LAYERS) * 2f / 16f;
		}
		if (!fs.isAir()) {
			if (SnowRules.isPhantomHost(fs) && SnowRules.phantomAt(level, feet, fs)) {
				return feet.getY() + SnowRules.phantomHeight(level, feet);
			}
			return Float.NaN;
		}
		BlockPos below = feet.below();
		BlockState bs = level.getBlockState(below);
		if (bs.is(Blocks.SNOW_BLOCK) || bs.is(Blocks.POWDER_SNOW)) {
			return below.getY() + 1f;
		}
		TopProfile profile = SnowRules.profileOf(bs);
		if (!profile.fullTop || (SnowyModel.computeFlags(level, below, bs) & SnowyModel.CAP) == 0) {
			return Float.NaN;
		}
		int n = TopProfile.N;
		int px = (int) Math.floor((x - below.getX()) * n), pz = (int) Math.floor((z - below.getZ()) * n);
		return SnowMesher.coveredAt(level, below, profile, px, pz) ? below.getY() + 1f : Float.NaN;
	}

	public static void render(LevelRenderContext ctx) {
		if (PRINTS.isEmpty() || SnowSprites.footprintBoot == null) {
			return;
		}
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return;
		}
		Material.Baked bootMat = SnowSprites.footprintBoot, pawMat = SnowSprites.footprintPaw;
		float partial = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);
		Vec3 cam = ctx.levelState().cameraRenderState.pos;
		PoseStack ps = ctx.poseStack();
		ps.pushPose();
		ps.translate(-cam.x, -cam.y, -cam.z);
		Live[] all = PRINTS.toArray(new Live[0]);
		ctx.submitNodeCollector().submitCustomGeometry(ps, RenderTypes.translucentMovingBlock(), (pose, buf) -> {
			BlockPos.MutableBlockPos bp = new BlockPos.MutableBlockPos();
			for (Live l : all) {
				Print p = l.print;
				float age = l.age + partial;
				float in = Math.min(1f, age / PRESS_TICKS);
				float out = Math.clamp((LIFE_TICKS - age) / FADE_TICKS, 0f, 1f);
				float alpha = in * out;
				if (alpha <= 0.01f) {
					continue;
				}
				TextureAtlasSprite sp = (p.paw() ? pawMat : bootMat).sprite();
				bp.set(p.x(), p.y() + 0.1, p.z());
				int light = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, bp), level.getBrightness(LightLayer.SKY, bp));
				// The sprite is 16x16 texels on a one-block quad (Minecraft pixel scale), toe pointing
				// along the walking direction; snapped to 8 directions to stay pixel-like.
				double yaw = Math.round(p.yaw() / (Math.PI / 4)) * (Math.PI / 4);
				float fx = (float) Math.cos(yaw), fz = (float) Math.sin(yaw);
				float rx = -fz, rz = fx;
				// Above the live snow layers too (they lie 1/256 above the face).
					float y = (float) p.y() + 0.006f;
				int a = Math.round(alpha * 255f) << 24 | 0xFFFFFF;
				float[][] c = {{-0.5f, 0.5f, 0f, 0f}, {-0.5f, -0.5f, 0f, 1f}, {0.5f, -0.5f, 1f, 1f}, {0.5f, 0.5f, 1f, 0f}};
				for (float[] k : c) {
					// k = (along right, along forward, u, v); texture top (v = 0) is the toe.
					float wx = (float) p.x() + rx * k[0] + fx * k[1];
					float wz = (float) p.z() + rz * k[0] + fz * k[1];
					buf.addVertex(pose, wx, y, wz).setColor(a).setUv(sp.getU(k[2]), sp.getV(k[3])).setLight(light).setNormal(pose, 0, 1, 0);
				}
			}
		});
		ps.popPose();
	}

	/** Test hook: ages every print (to check fading). */
	public static void ageForTesting(int ticks) {
		for (Live l : PRINTS) {
			l.age += ticks;
		}
	}

	public static int countForTesting() {
		return PRINTS.size();
	}
}
