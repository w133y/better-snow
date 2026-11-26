package io.github.w133y.bettersnow.virtual;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.w133y.bettersnow.BetterSnow;
import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.core.SnowField;
import io.github.w133y.bettersnow.snow.Climate;
import io.github.w133y.bettersnow.snow.SnowRules;
import io.github.w133y.bettersnow.snow.SnowSprites;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Client-only snow in biomes where it would not normally lie.
 *
 * <p>While virtual snow falls (see {@link Climate#virtualSnowfall}) an accumulation level rises
 * continuously; it falls again when the weather clears. Where and how deep the snow lies comes
 * from the noise field in {@link SnowField}; it is drawn as flat snow pixels on block tops.
 *
 * <p>Animation: around the player there is a live zone. While the level is changing, snow on
 * blocks there is left out of the chunk mesh and redrawn from the exact current level as it
 * changes, so patches spread and shrink one pixel at a time. Once the
 * level has been still for a moment it is baked back into the chunk mesh with the very same
 * geometry. Outside the zone the chunk mesh follows the level in small steps.
 */
public final class VirtualSnow {
	private static final float GROW_PER_TICK = 1f / (20 * 180);
	private static final float MELT_PER_TICK = 1f / (20 * 240);
	/** Level change after which the far (static) area is re-meshed. */
	private static final float FAR_STEP = 1f / 48f;
	private static final int LIVE_RADIUS = 28;
	private static final int STILL_TICKS_TO_BAKE = 40;
	private static final int BAKE_OVERLAP_TICKS = 40;
	/** Level change after which the live layer is rebuilt (each pixel flips at its own level). */
	private static final float LIVE_STEP = 1f / 512f;

	/** Level used by chunk meshing. */
	private static volatile float baked;
	/** Exact current level. */
	private static float raw;
	private static float liveDrawn = -1f;
	private static volatile boolean live;
	private static volatile int liveX, liveZ;
	private static int stillTicks;
	private static int overlap;
	private static String loadedKey;
	/** Live model caps: one mesh, with per-block (quad end index, light, x, y, z). */
	private static final net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableMesh CAPS =
		net.fabricmc.fabric.api.client.renderer.v1.Renderer.get().mutableMesh();
	private static final IntArrayList CAP_ENDS = new IntArrayList();

	private VirtualSnow() {
	}

	/** Level that chunk meshing uses (stepped while changing, exact once baked). */
	public static float amount() {
		return baked;
	}

	/** The virtual snow level drawn at a column right now (live zone or chunk mesh). */
	public static float drawnLevel(int x, int z) {
		return isLive(x, z) && liveDrawn >= 0f ? liveDrawn : baked;
	}

	/** Whether virtual snow on full blocks of this column is drawn live (not in the chunk mesh). */
	public static boolean isLive(int x, int z) {
		return live && Math.abs(x - liveX) <= LIVE_RADIUS && Math.abs(z - liveZ) <= LIVE_RADIUS;
	}

	/** Per-thread cache of column coverage for the current level (meshing asks a lot). */
	private static final class ColumnCache {
		float level = -1f;
		final Long2ByteOpenHashMap map = new Long2ByteOpenHashMap();
	}

	private static final ThreadLocal<ColumnCache> CACHE = ThreadLocal.withInitial(ColumnCache::new);

	public static boolean coversColumn(int x, int z) {
		float lvl = baked;
		if (lvl <= 0f) {
			return false;
		}
		ColumnCache c = CACHE.get();
		if (c.level != lvl || c.map.size() > 65536) {
			c.level = lvl;
			c.map.clear();
		}
		long key = ((long) x << 32) | (z & 0xFFFFFFFFL);
		byte v = c.map.get(key);
		if (v == 0) {
			v = SnowField.columnCovered(x, z, lvl) ? (byte) 1 : (byte) 2;
			c.map.put(key, v);
		}
		return v == 1;
	}

	public static void tick(ClientLevel level) {
		Minecraft mc = Minecraft.getInstance();
		BetterSnowConfig cfg = BetterSnowConfig.get();
		if (mc.player == null) {
			return;
		}
		ensureLoaded();
		BlockPos at = mc.player.blockPosition();
		boolean falling = cfg.virtualSnow && level.isRaining() && Climate.virtualSnowfall(level, at);
		if (falling) {
			raw = Math.min(1f, raw + GROW_PER_TICK * level.getRainLevel(1f));
		} else if (raw > 0f && !level.isRaining()) {
			// Sun melts faster than an overcast sky.
			raw = Math.max(0f, raw - MELT_PER_TICK * (level.isBrightOutside() ? 1.5f : 0.6f));
		}
		if (!cfg.virtualSnow) {
			raw = 0f;
		}
		update(level, at);
	}

	private static void update(ClientLevel level, BlockPos player) {
		BetterSnowConfig cfg = BetterSnowConfig.get();
		if (!cfg.animations) {
			live = false;
			if (raw != baked) {
				baked = raw;
				BetterSnow.remeshLoaded();
			}
			return;
		}
		if (overlap > 0) {
			overlap--;
		}
		boolean changing = Math.abs(raw - liveDrawn) > 1e-5f || Math.abs(raw - baked) > 1e-5f;
		if (changing) {
			stillTicks = 0;
			if (!live) {
				startLive(level, player);
			} else if (Math.abs(player.getX() - liveX) > 8 || Math.abs(player.getZ() - liveZ) > 8) {
				int ox = liveX, oz = liveZ;
				liveX = player.getX();
				liveZ = player.getZ();
				// The zone left behind goes back to the chunk mesh at exactly the drawn level.
				baked = liveDrawn >= 0f ? liveDrawn : raw;
				BetterSnow.remeshLoaded();
				overlap = BAKE_OVERLAP_TICKS;
			}
			if (Math.abs(raw - baked) >= FAR_STEP) {
				baked = raw;
				BetterSnow.remeshLoaded();
			}
		} else if (live && ++stillTicks >= STILL_TICKS_TO_BAKE) {
			// Bake: chunk meshes take over with exactly the geometry drawn live.
			baked = raw;
			live = false;
			overlap = BAKE_OVERLAP_TICKS;
			BetterSnow.remeshLoaded();
		}
		if ((live || overlap > 0) && (Math.abs(raw - liveDrawn) >= LIVE_STEP || liveDrawn < 0f || (level.getGameTime() & 15) == 0)) {
			rebuildLive(level);
		}
	}

	private static void startLive(ClientLevel level, BlockPos player) {
		liveX = player.getX();
		liveZ = player.getZ();
		live = true;
		remeshZone(level, liveX, liveZ);
	}

	private static void remeshZone(ClientLevel level, int cx, int cz) {
		int r = LIVE_RADIUS + 1;
		Minecraft.getInstance().levelExtractor.setSectionRangeDirty(
			SectionPos.blockToSectionCoord(cx - r), level.getMinSectionY(), SectionPos.blockToSectionCoord(cz - r),
			SectionPos.blockToSectionCoord(cx + r), level.getMaxSectionY(), SectionPos.blockToSectionCoord(cz + r));
	}

	/** Rebuilds the live layer at the exact current level (main thread). */
	private static void rebuildLive(ClientLevel level) {
		CAPS.clear();
		CAP_ENDS.clear();
		liveDrawn = raw;
		if (raw <= 0f) {
			return;
		}
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		for (int x = liveX - LIVE_RADIUS; x <= liveX + LIVE_RADIUS; x++) {
			for (int z = liveZ - LIVE_RADIUS; z <= liveZ + LIVE_RADIUS; z++) {
				if (!SnowField.columnCovered(x, z, raw)) {
					continue;
				}
				p.set(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1, z);
				BlockState st = level.getBlockState(p);
				// Fences, plants and the like stand in the snow: snow lies on them and on the ground below.
				for (int k = 0; k < 3; k++) {
					if (SnowRules.virtualSurfaceAllowed(level, p, st)) {
						liveCap(level, p.immutable(), st);
					}
					if (k == 2 || !SnowRules.isPhantomHost(st)) {
						break;
					}
					p.move(Direction.DOWN);
					st = level.getBlockState(p);
				}
			}
		}
	}

	/** Flat snow on one block top for the live layer, shaped by the exact level. */
	private static void liveCap(ClientLevel level, BlockPos pos, BlockState st) {
		io.github.w133y.bettersnow.snow.SnowMesher.emitCap(CAPS.emitter(), level, pos, SnowRules.profileOf(st), 1f, 0f, raw, null);
		BlockPos up = pos.above();
		int light = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, up), level.getBrightness(LightLayer.SKY, up));
		CAP_ENDS.add(CAPS.size());
		CAP_ENDS.add(light);
		CAP_ENDS.add(pos.getX());
		CAP_ENDS.add(pos.getY());
		CAP_ENDS.add(pos.getZ());
	}

	public static void render(LevelRenderContext ctx) {
		if ((!live && overlap <= 0) || CAP_ENDS.isEmpty() || SnowSprites.snow == null) {
			return;
		}
		Vec3 cam = ctx.levelState().cameraRenderState.pos;
		PoseStack ps = ctx.poseStack();
		ps.pushPose();
		ps.translate(-cam.x, -cam.y, -cam.z);
		renderCaps(ctx, ps);
		ps.popPose();
	}

	private static void renderCaps(LevelRenderContext ctx, PoseStack ps) {
		int[] ends = CAP_ENDS.toIntArray();
		ctx.submitNodeCollector().submitCustomGeometry(ps, RenderTypes.cutoutMovingBlock(), (pose, buf) -> {
			int[] idx = {0};
			int[] block = {0};
			CAPS.forEach(q -> {
				while (block[0] * 5 < ends.length && idx[0] >= ends[block[0] * 5]) {
					block[0]++;
				}
				int b = Math.min(block[0], ends.length / 5 - 1) * 5;
				idx[0]++;
				int light = ends[b + 1];
				float ox = ends[b + 2], oy = ends[b + 3], oz = ends[b + 4];
				org.joml.Vector3fc n = q.faceNormal();
				float shade = n.y() > 0.5f ? 1f : n.y() < -0.5f ? 0.5f : Math.abs(n.x()) > Math.abs(n.z()) ? 0.6f : 0.8f;
				for (int i = 0; i < 4; i++) {
					buf.addVertex(pose, ox + q.x(i), oy + q.y(i), oz + q.z(i))
						.setColor(ARGB.scaleRGB(q.color(i), shade)).setUv(q.u(i), q.v(i))
						.setLight(Math.max(light, q.lightmap(i))).setNormal(pose, n.x(), n.y(), n.z());
				}
			});
		});
	}

	// --- persistence -------------------------------------------------------------------

	private static String worldKey() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.getSingleplayerServer() != null) {
			return "sp_" + mc.getSingleplayerServer().getWorldData().getLevelName();
		}
		ServerData server = mc.getCurrentServer();
		return server != null ? "mp_" + server.ip : null;
	}

	private static Path file(String key) {
		return FabricLoader.getInstance().getConfigDir().resolve(BetterSnow.MOD_ID).resolve("virtual")
			.resolve(key.replaceAll("[^A-Za-z0-9._-]", "_") + ".json");
	}

	private static void ensureLoaded() {
		if (loadedKey != null) {
			return;
		}
		String key = worldKey();
		if (key == null) {
			return;
		}
		loadedKey = key;
		if (!BetterSnowConfig.get().persistVirtualSnow) {
			return;
		}
		try {
			Path f = file(key);
			if (Files.exists(f)) {
				JsonObject o = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
				raw = Math.clamp(o.get("amount").getAsFloat(), 0f, 1f);
				// Saved snow is already lying there: no need to animate it in.
				baked = raw;
				liveDrawn = raw;
				BetterSnow.remeshLoaded();
			}
		} catch (Exception e) {
			BetterSnow.LOGGER.warn("Could not read virtual snow state", e);
		}
	}

	/** Saves (if enabled) and forgets the current world's state. */
	public static void reset() {
		if (loadedKey != null && BetterSnowConfig.get().persistVirtualSnow) {
			try {
				Path f = file(loadedKey);
				Files.createDirectories(f.getParent());
				JsonObject o = new JsonObject();
				o.addProperty("amount", raw);
				Files.writeString(f, o.toString());
			} catch (Exception e) {
				BetterSnow.LOGGER.warn("Could not save virtual snow state", e);
			}
		}
		loadedKey = null;
		raw = 0f;
		baked = 0f;
		liveDrawn = -1f;
		live = false;
		CAPS.clear();
		CAP_ENDS.clear();
	}

	/** Test hook: set the exact level now; the change animates like real weather would. */
	public static void setForTesting(ClientLevel level, float value) {
		raw = Math.clamp(value, 0f, 1f);
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null) {
			update(level, mc.player.blockPosition());
		}
	}
}
