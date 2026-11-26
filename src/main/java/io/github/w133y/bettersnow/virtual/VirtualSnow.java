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
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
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
 * from the noise field in {@link SnowField} and the smooth surface in {@link VirtualSurface}.
 *
 * <p>Animation: around the player there is a live zone. While the level is changing, snow on
 * full blocks there is left out of the chunk mesh and redrawn from the exact current level
 * every couple of ticks, so outlines creep and thickness changes without any steps. Once the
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
	/** Live layer: per vertex x, y, z, u, v, colour bits; per quad one light value. */
	private static final FloatArrayList VERTS = new FloatArrayList();
	private static final IntArrayList LIGHT = new IntArrayList();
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

	/** Thickness of fully accumulated virtual snow, in blocks. */
	public static float thickness() {
		return BetterSnowConfig.get().capThickness / 16f * 0.75f;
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
		if ((live || overlap > 0) && (changing || VERTS.isEmpty() || (level.getGameTime() & 15) == 0)) {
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

	/** Whether snow on this block is drawn as the smooth virtual surface (vs. a model-shaped cap). */
	public static boolean usesSurface(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		return SnowRules.profileOf(state).fullTop && !Climate.naturallySnowy(level, pos);
	}

	/** Sides (N, S, W, E) where the block's side face is open, so the snow needs a skirt there. */
	public static boolean[] exposedSides(BlockAndTintGetter level, BlockPos pos) {
		boolean[] e = new boolean[4];
		Direction[] dirs = {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};
		for (int i = 0; i < 4; i++) {
			e[i] = !level.getBlockState(pos.relative(dirs[i])).isSolidRender();
		}
		return e;
	}

	/** Rebuilds the live layer at the exact current level (main thread). */
	private static void rebuildLive(ClientLevel level) {
		VERTS.clear();
		LIGHT.clear();
		CAPS.clear();
		CAP_ENDS.clear();
		liveDrawn = raw;
		if (raw <= 0f) {
			return;
		}
		float t = thickness();
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		for (int x = liveX - LIVE_RADIUS; x <= liveX + LIVE_RADIUS; x++) {
			for (int z = liveZ - LIVE_RADIUS; z <= liveZ + LIVE_RADIUS; z++) {
				if (!SnowField.columnCovered(x, z, raw)) {
					continue;
				}
				p.set(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1, z);
				BlockState st = level.getBlockState(p);
				// Fences, plants and the like stand in the snow: the sheet lies on the ground below
				// them, and blocks with a model-shaped top (fences, stairs...) get a live cap.
				for (int k = 0; k < 3; k++) {
					if (!usesSurface(level, p, st) && SnowRules.virtualSurfaceAllowed(level, p, st)) {
						liveCap(level, p.immutable(), st);
					}
					if (k == 2 || !SnowRules.isPhantomHost(st)) {
						break;
					}
					p.move(Direction.DOWN);
					st = level.getBlockState(p);
				}
				if (!usesSurface(level, p, st) || !SnowRules.virtualSurfaceAllowed(level, p, st)) {
					continue;
				}
				BlockPos up = p.above();
				int light = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, up), level.getBrightness(LightLayer.SKY, up));
				int bx = x, by = p.getY(), bz = z;
				VirtualSurface.build(x, z, raw, t, exposedSides(level, p), (pt, uv, col, nx, ny, nz) -> {
					LIGHT.add(light);
					orient(pt, uv, col, nx, ny, nz);
					for (int v = 0; v < 4; v++) {
						VERTS.add(bx + pt[v * 3]);
						VERTS.add(by + pt[v * 3 + 1]);
						VERTS.add(bz + pt[v * 3 + 2]);
						VERTS.add(uv[v * 2]);
						VERTS.add(uv[v * 2 + 1]);
						VERTS.add(Float.intBitsToFloat(col[v]));
					}
				});
			}
		}
	}

	/** Model-shaped cap (fence, stairs...) for the live layer, shaped by the exact level. */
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

	/** Puts the vertices in counter-clockwise order as seen from the given outward normal. */
	public static void orient(float[] p, float[] uv, int[] col, float nx, float ny, float nz) {
		// Normal of triangle (0, 1, 2); vertex 3 repeats 2 for triangles.
		float ax = p[3] - p[0], ay = p[4] - p[1], az = p[5] - p[2];
		float bx = p[6] - p[0], by = p[7] - p[1], bz = p[8] - p[2];
		float cx = ay * bz - az * by, cy = az * bx - ax * bz, cz = ax * by - ay * bx;
		if (cx * cx + cy * cy + cz * cz < 1e-14f) {
			ax = p[9] - p[0]; ay = p[10] - p[1]; az = p[11] - p[2];
			cx = by * az - bz * ay; cy = bz * ax - bx * az; cz = bx * ay - by * ax;
			cx = -cx; cy = -cy; cz = -cz;
		}
		if (cx * nx + cy * ny + cz * nz >= 0) {
			return;
		}
		// Swap vertices 0 and 2 (and keep 3 equal to 2 for triangles).
		boolean tri = p[6] == p[9] && p[7] == p[10] && p[8] == p[11];
		swap(p, uv, col, 0, 2);
		if (tri) {
			for (int k = 0; k < 3; k++) p[9 + k] = p[6 + k];
			uv[6] = uv[4];
			uv[7] = uv[5];
			col[3] = col[2];
		}
	}

	private static void swap(float[] p, float[] uv, int[] col, int a, int b) {
		for (int k = 0; k < 3; k++) {
			float t = p[a * 3 + k];
			p[a * 3 + k] = p[b * 3 + k];
			p[b * 3 + k] = t;
		}
		for (int k = 0; k < 2; k++) {
			float t = uv[a * 2 + k];
			uv[a * 2 + k] = uv[b * 2 + k];
			uv[b * 2 + k] = t;
		}
		int t = col[a];
		col[a] = col[b];
		col[b] = t;
	}

	public static void render(LevelRenderContext ctx) {
		if ((!live && overlap <= 0) || (VERTS.isEmpty() && CAP_ENDS.isEmpty()) || SnowSprites.snow == null) {
			return;
		}
		TextureAtlasSprite sprite = SnowSprites.snow.sprite();
		Vec3 cam = ctx.levelState().cameraRenderState.pos;
		PoseStack ps = ctx.poseStack();
		ps.pushPose();
		ps.translate(-cam.x, -cam.y, -cam.z);
		float[] v = VERTS.elements();
		int quads = LIGHT.size();
		int[] light = LIGHT.elements();
		ctx.submitNodeCollector().submitCustomGeometry(ps, RenderTypes.cutoutMovingBlock(), (pose, buf) -> {
			for (int q = 0; q < quads; q++) {
				int o = q * 24;
				float ax = v[o + 6] - v[o], ay = v[o + 7] - v[o + 1], az = v[o + 8] - v[o + 2];
				float bx = v[o + 12] - v[o], by = v[o + 13] - v[o + 1], bz = v[o + 14] - v[o + 2];
				float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
				float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
				if (len < 1e-9f) {
					continue;
				}
				nx /= len;
				ny /= len;
				nz /= len;
				float shade = ny > 0.5f ? 1f : Math.abs(nx) > Math.abs(nz) ? 0.6f : 0.8f;
				for (int k = 0; k < 4; k++) {
					int b = o + k * 6;
					int c = Float.floatToRawIntBits(v[b + 5]);
					buf.addVertex(pose, v[b], v[b + 1], v[b + 2])
						.setColor(ARGB.scaleRGB(c, shade))
						.setUv(sprite.getU(v[b + 3]), sprite.getV(v[b + 4]))
						.setLight(light[q])
						.setNormal(pose, nx, ny, nz);
				}
			}
		});
		renderCaps(ctx, ps);
		ps.popPose();
	}

	private static void renderCaps(LevelRenderContext ctx, PoseStack ps) {
		if (CAP_ENDS.isEmpty()) {
			return;
		}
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
		VERTS.clear();
		LIGHT.clear();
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
