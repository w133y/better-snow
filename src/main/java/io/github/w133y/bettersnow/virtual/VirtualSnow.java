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
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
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
 *
 * <p>The live zone is kept per block column: a column's snow only changes shape while the level
 * passes through the onsets of its own pixels, so each step rebuilds just the columns whose
 * band the level crossed; the rest keep their geometry.
 */
public final class VirtualSnow {
	private static final float GROW_PER_TICK = 1f / (20 * 180);
	private static final float MELT_PER_TICK = 1f / (20 * 160);
	/** Level change after which the far (static) area is re-meshed. */
	private static final float FAR_STEP = 1f / 48f;
	private static final int LIVE_RADIUS = 22;
	private static final int STILL_TICKS_TO_BAKE = 40;
	private static final int BAKE_OVERLAP_TICKS = 40;
	/** Level change after which the live layer is rebuilt (each pixel flips at its own level). */
	private static final float LIVE_STEP = 1f / 512f;
	/** New live columns built per tick at most (a whole new zone is ~3300 columns, ~15 us each). */
	private static final int NEW_COLUMNS_PER_TICK = 800;

	/** Level used by chunk meshing. */
	private static volatile float baked;
	/** Exact current level. */
	private static float raw;
	private static float liveDrawn = -1f;
	private static volatile boolean live;
	/**
	 * The live zone has just started and is still being built: the chunk meshes keep drawing the
	 * snow there until every column is ready, then hand over (no holes while building).
	 */
	private static volatile boolean zonePending;
	/** Far-area level steps taken: only every third one re-meshes the whole view. */
	private static int farSteps;
	private static volatile int liveX, liveZ;
	private static boolean wasFalling;
	private static float lastRaw;
	private static int stillTicks;
	private static int overlap;
	private static String loadedKey;
	/** Live zone geometry per block column (main thread only). */
	private static final Long2ObjectOpenHashMap<Col> COLS = new Long2ObjectOpenHashMap<>();
	/** Set from any thread to drop every cached column (sprites or settings changed). */
	private static volatile boolean dropCols;
	/** Some columns were marked for a rebuild by a block change. */
	private static boolean pending;
	/** Which sixteenth of the zone the periodic refresh rebuilds next (catches missed changes). */
	private static int sweep;
	private static final net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableMesh BUILD =
		net.fabricmc.fabric.api.client.renderer.v1.Renderer.get().mutableMesh();
	private static final IntArrayList BUILD_BLOCKS = new IntArrayList(), BUILD_ENDS = new IntArrayList();
	private static final float[] ONSETS = new float[SnowField.GRID * SnowField.GRID];
	private static final int[] NONE = new int[0];
	/** Ints per stored quad: block index, normal x/y/z, then x, y, z, u, v, colour per vertex. */
	private static final int QUAD_INTS = 4 + 4 * 6;
	/** Blocks of the column being built that can hold live snow at all. */
	private static int eligible;
	/** The column being built has snow at the current level. */
	private static boolean covered;

	/** One block column of the live zone. */
	private static final class Col {
		final int x, z;
		/** Levels between which this column's snow changes shape: below there is none, above all of it. */
		final float lo, hi;
		/** Level the geometry was built at; NaN when it needs a (re)build. */
		float built = Float.NaN;
		/** Nothing here can hold snow (water, no top surface, another climate): the level does not matter. */
		boolean inert;
		/** Per block: x, y, z, light. */
		int[] blocks = NONE;
		/** See {@link #QUAD_INTS}; floats as raw bits, colours already shaded. */
		int[] quads = NONE;

		Col(int x, int z) {
			this.x = x;
			this.z = z;
			SnowField.onsetGrid(x, z, ONSETS);
			float min = 1f, max = 0f;
			for (float v : ONSETS) {
				min = Math.min(min, v);
				max = Math.max(max, v);
			}
			// Bounds of the pixel onsets (each pixel adds its own random part, see SnowField), and
			// earlier in the lee of an obstacle when it fell in a wind. (Dust is not live: it stays
			// in the chunk mesh, see SnowMesher#emitLiveDust.)
			float lee = SnowField.windDir() != null ? -SnowField.MAX_LEE : 0f;
			lo = SnowField.firstLevel(SnowField.pixelLow(min + lee)) - 1e-4f;
			hi = SnowField.coveredLevel(SnowField.pixelHigh(max)) + 1e-3f;
		}

		boolean changesBetween(float a, float b) {
			return Math.min(a, b) <= hi && Math.max(a, b) >= lo;
		}
	}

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
		return live && !zonePending && Math.abs(x - liveX) <= LIVE_RADIUS && Math.abs(z - liveZ) <= LIVE_RADIUS;
	}

	/**
	 * Per-thread cache of the level above which each column has snow (meshing asks a lot). The
	 * threshold does not change with the level, so the cache survives every level step.
	 */
	private static final class ThresholdCache {
		/** Column -> dust threshold (high 32 bits) and snow threshold (low 32 bits), as float bits. */
		final Long2LongOpenHashMap map = new Long2LongOpenHashMap();
		int frame = Integer.MIN_VALUE;

		ThresholdCache() {
			map.defaultReturnValue(Long.MIN_VALUE);
		}
	}

	private static final ThreadLocal<ThresholdCache> CACHE = ThreadLocal.withInitial(ThresholdCache::new);

	/** Whether virtual snow or its dust may show on this column (the mesher works out which). */
	public static boolean coversColumn(int x, int z) {
		float lvl = baked;
		return lvl > 0f && lvl > Float.intBitsToFloat((int) (thresholds(x, z) >>> 32));
	}

	/** Whether virtual snow (not just dust) may lie on this column. */
	public static boolean snowInColumn(int x, int z) {
		float lvl = baked;
		return lvl > 0f && lvl > Float.intBitsToFloat((int) thresholds(x, z));
	}

	private static long thresholds(int x, int z) {
		ThresholdCache cache = CACHE.get();
		Long2LongOpenHashMap c = cache.map;
		int frame = SnowField.frameVersion();
		if (cache.frame != frame || c.size() > 65536) {
			cache.frame = frame;
			c.clear();
		}
		long key = ((long) x << 32) | (z & 0xFFFFFFFFL);
		long t = c.get(key);
		if (t == Long.MIN_VALUE) {
			t = (long) Float.floatToRawIntBits(SnowField.columnThreshold(x, z)) << 32
				| (Float.floatToRawIntBits(SnowField.columnSnowThreshold(x, z)) & 0xFFFFFFFFL);
			c.put(key, t);
		}
		return t;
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
		if (falling && !wasFalling) {
			io.github.w133y.bettersnow.compat.Wind.snowfallStarted(raw <= 0f);
		}
		wasFalling = falling;
		if (falling) {
			raw = Math.min(1f, raw + GROW_PER_TICK * level.getRainLevel(1f));
		} else if (raw > 0f && !level.isRaining() && level.isBrightOutside()) {
			// Only the daytime sun melts it: on a clear night the snow just lies there.
			raw = Math.max(0f, raw - MELT_PER_TICK);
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
			zonePending = false;
			if (raw != baked) {
				baked = raw;
				BetterSnow.remeshLoaded();
			}
			return;
		}
		if (overlap > 0) {
			overlap--;
		}
		// The level moved (or the live layer is behind it). Not "differs from baked": baked only
		// follows in steps, so a level that stopped between two steps would never bake.
		boolean changing = raw != lastRaw || Math.abs(raw - liveDrawn) > 1e-5f || !live && Math.abs(raw - baked) > 1e-5f;
		lastRaw = raw;
		if (changing) {
			stillTicks = 0;
			if (!live) {
				startLive(level, player);
			} else if (Math.abs(player.getX() - liveX) > 8 || Math.abs(player.getZ() - liveZ) > 8) {
				int ox = liveX, oz = liveZ;
				liveX = player.getX();
				liveZ = player.getZ();
				// The zone left behind goes back to the chunk mesh at exactly the drawn level; only
				// the old and the new zone change, not the rest of the view.
				baked = liveDrawn >= 0f ? liveDrawn : raw;
				remeshZone(level, ox, oz);
				remeshZone(level, liveX, liveZ);
				overlap = BAKE_OVERLAP_TICKS;
			}
			if (Math.abs(raw - baked) >= FAR_STEP) {
				baked = raw;
				// A small step, invisible far away: the whole view only every third time.
				if (++farSteps % 3 == 0) {
					BetterSnow.remeshLoaded();
				} else {
					BetterSnow.remeshNear();
				}
			}
		} else if (live && ++stillTicks >= STILL_TICKS_TO_BAKE) {
			// Bake: chunk meshes take over with exactly the geometry drawn live.
			baked = raw;
			live = false;
			zonePending = false;
			overlap = BAKE_OVERLAP_TICKS;
			BetterSnow.remeshLoaded();
		}
		if (live || overlap > 0) {
			rebuildLive(level, level.getGameTime());
		} else if (!COLS.isEmpty()) {
			COLS.clear(); // all baked: the chunk meshes have it
		}
	}

	/** A block changed: columns whose snow may depend on it are rebuilt on the next step. */
	public static void onBlockChanged(BlockPos pos) {
		if (COLS.isEmpty()) {
			return;
		}
		// Drift looks two blocks sideways; the fringe and plants standing in snow one.
		for (int dx = -2; dx <= 2; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				Col c = COLS.get(key(pos.getX() + dx, pos.getZ() + dz));
				if (c != null) {
					c.built = Float.NaN;
					pending = true;
				}
			}
		}
	}

	/** Drops every cached live column (any thread): sprites or settings changed. */
	public static void invalidate() {
		dropCols = true;
	}

	private static long key(int x, int z) {
		return ((long) x << 32) | (z & 0xFFFFFFFFL);
	}

	private static void startLive(ClientLevel level, BlockPos player) {
		liveX = player.getX();
		liveZ = player.getZ();
		live = true;
		zonePending = true; // see rebuildLiveTimed: the zone is handed over once it is built
	}

	/** Re-meshes the snow band of the chunks under a live zone centred at (cx, cz). */
	private static void remeshZone(ClientLevel level, int cx, int cz) {
		int r = LIVE_RADIUS + 1;
		io.github.w133y.bettersnow.Remesher.columnsNow(level,
			SectionPos.blockToSectionCoord(cx - r), SectionPos.blockToSectionCoord(cz - r),
			SectionPos.blockToSectionCoord(cx + r), SectionPos.blockToSectionCoord(cz + r));
	}

	/** Brings the live layer to the exact current level (main thread). */
	private static void rebuildLive(ClientLevel level, long tick) {
		long t0 = io.github.w133y.bettersnow.Profiling.ON ? System.nanoTime() : 0;
		rebuildLiveTimed(level, tick);
		if (io.github.w133y.bettersnow.Profiling.ON) {
			long dt = System.nanoTime() - t0;
			io.github.w133y.bettersnow.Profiling.LIVE_NANOS.addAndGet(dt);
			io.github.w133y.bettersnow.Profiling.LIVE_MAX.accumulateAndGet(dt, Math::max);
			io.github.w133y.bettersnow.Profiling.LIVE_CALLS.incrementAndGet();
		}
	}

	/**
	 * Each tick visits an eighth of the zone (so the work is spread evenly, with no spikes) and
	 * rebuilds the visited columns whose snow changed shape since they were built; new or
	 * invalidated columns are built right away.
	 */
	private static void rebuildLiveTimed(ClientLevel level, long tick) {
		if (dropCols) {
			dropCols = false;
			COLS.clear();
		}
		liveDrawn = raw;
		int slice = (int) (tick & 7);
		// Every column is rebuilt from scratch once in a while: chunk loads, biome edits and far
		// torches are caught without listening for each of them.
		int sweepAt = (int) (tick >> 3) & 31;
		if (slice == 0 && sweepAt == 0) {
			// Forget columns well outside the zone.
			COLS.values().removeIf(c -> Math.abs(c.x - liveX) > LIVE_RADIUS + 16 || Math.abs(c.z - liveZ) > LIVE_RADIUS + 16);
		}
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		// New columns are built a limited number per tick, so a new zone costs a few short ticks
		// instead of one long frame.
		int budget = NEW_COLUMNS_PER_TICK;
		boolean unbuilt = false;
		for (int x = liveX - LIVE_RADIUS; x <= liveX + LIVE_RADIUS; x++) {
			for (int z = liveZ - LIVE_RADIUS; z <= liveZ + LIVE_RADIUS; z++) {
				long k = key(x, z);
				Col c = COLS.get(k);
				if (c == null) {
					c = new Col(x, z);
					COLS.put(k, c);
				}
				if (Float.isNaN(c.built)) {
					if (budget-- > 0) {
						build(level, c, p);
					} else {
						unbuilt = true;
					}
					continue;
				}
				int h = x * 7 + z * 13;
				if ((h & 7) != slice) {
					continue;
				}
				if (((h >> 3) & 31) == sweepAt || (c.built != raw && c.changesBetween(c.built, raw) && !c.inert)) {
					build(level, c, p);
				} else {
					relight(level, c, p);
				}
			}
		}
		if (zonePending && !unbuilt) {
			// The whole zone is drawn live now: take its snow out of the chunk meshes.
			zonePending = false;
			remeshZone(level, liveX, liveZ);
		}
	}

	/** Snow of one column at the exact current level. */
	private static void build(ClientLevel level, Col c, BlockPos.MutableBlockPos p) {
		if (io.github.w133y.bettersnow.Profiling.ON) {
			io.github.w133y.bettersnow.Profiling.LIVE_BUILDS.incrementAndGet();
		}
		c.built = raw;
		BUILD.clear();
		BUILD_BLOCKS.clear();
		BUILD_ENDS.clear();
		eligible = 0;
		int x = c.x, z = c.z;
		covered = raw > 0f && SnowField.columnCovered(x, z, raw);
		p.set(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1, z);
		BlockState st = level.getBlockState(p);
		if (st.is(net.minecraft.tags.BlockTags.LEAVES)) {
			// The canopy's snow stays in the leaves' own mesh (shaders sway leaves, see SnowyModel);
			// with snow under trees, the ground below it is live.
			if (BetterSnowConfig.get().snowUnderTrees) {
				p.set(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1, z);
				liveColumn(level, p, level.getBlockState(p));
			}
		} else {
			liveColumn(level, p, st);
		}
		c.inert = eligible == 0;
		c.blocks = BUILD_BLOCKS.isEmpty() ? NONE : BUILD_BLOCKS.toIntArray();
		if (BUILD_ENDS.isEmpty()) {
			c.quads = NONE;
			return;
		}
		int[] q = new int[BUILD.size() * QUAD_INTS];
		int[] at = {0, 0};
		BUILD.forEach(v -> {
			while (at[0] >= BUILD_ENDS.getInt(at[1])) {
				at[1]++;
			}
			int o = at[0]++ * QUAD_INTS;
			org.joml.Vector3fc n = v.faceNormal();
			float shade = n.y() > 0.5f ? 1f : n.y() < -0.5f ? 0.5f : Math.abs(n.x()) > Math.abs(n.z()) ? 0.6f : 0.8f;
			q[o] = at[1];
			q[o + 1] = Float.floatToRawIntBits(n.x());
			q[o + 2] = Float.floatToRawIntBits(n.y());
			q[o + 3] = Float.floatToRawIntBits(n.z());
			for (int i = 0; i < 4; i++) {
				int w = o + 4 + i * 6;
				q[w] = Float.floatToRawIntBits(v.x(i));
				q[w + 1] = Float.floatToRawIntBits(v.y(i));
				q[w + 2] = Float.floatToRawIntBits(v.z(i));
				q[w + 3] = Float.floatToRawIntBits(v.u(i));
				q[w + 4] = Float.floatToRawIntBits(v.v(i));
				q[w + 5] = ARGB.scaleRGB(v.color(i), shade);
			}
		});
		c.quads = q;
	}

	/** Fences, plants and the like stand in the snow: snow lies on them and on the ground below. */
	private static void liveColumn(ClientLevel level, BlockPos.MutableBlockPos p, BlockState st) {
		for (int k = 0; k < 3; k++) {
			liveCap(level, p, st);
			if (k == 2 || !SnowRules.isPhantomHost(st)) {
				break;
			}
			p.move(Direction.DOWN);
			st = level.getBlockState(p);
		}
	}

	/**
	 * Flat snow on one block top for the live layer, shaped by the exact level. Only caps the
	 * chunk mesh leaves out (see SnowyModel): drifted snow under overhangs and snow around
	 * plants standing in real snow stay in the chunk mesh.
	 */
	private static void liveCap(ClientLevel level, BlockPos.MutableBlockPos pos, BlockState st) {
		if (!SnowRules.virtualSurfaceAllowed(level, pos, st) || SnowRules.groundUnderPhantom(level, pos)
			|| SnowRules.topReach(level, pos, st) < 1f) {
			return;
		}
		eligible++;
		if (!covered) {
			return;
		}
		int before = BUILD.size();
		io.github.w133y.bettersnow.snow.SnowMesher.emitCap(BUILD.emitter(), level, pos, SnowRules.profileOf(st), 1f, 0f, raw, null, true, true, false);
		if (BUILD.size() == before) {
			return;
		}
		BUILD_BLOCKS.add(pos.getX());
		BUILD_BLOCKS.add(pos.getY());
		BUILD_BLOCKS.add(pos.getZ());
		BUILD_BLOCKS.add(lightAbove(level, pos));
		BUILD_ENDS.add(BUILD.size());
	}

	private static int lightAbove(ClientLevel level, BlockPos pos) {
		BlockPos up = pos.above();
		return LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, up), level.getBrightness(LightLayer.SKY, up));
	}

	/** Light changes (a torch nearby) without rebuilding the geometry. */
	private static void relight(ClientLevel level, Col c, BlockPos.MutableBlockPos p) {
		int[] b = c.blocks;
		for (int i = 0; i < b.length; i += 4) {
			b[i + 3] = lightAbove(level, p.set(b[i], b[i + 1], b[i + 2]));
		}
	}

	public static void render(LevelRenderContext ctx) {
		if ((!live && overlap <= 0) || zonePending || COLS.isEmpty() || liveDrawn <= 0f || SnowSprites.snow == null) {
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
		ctx.submitNodeCollector().submitCustomGeometry(ps, RenderTypes.cutoutMovingBlock(), (pose, buf) -> {
			for (Col c : COLS.values()) {
				int[] q = c.quads, b = c.blocks;
				if (q.length == 0 || Math.abs(c.x - liveX) > LIVE_RADIUS || Math.abs(c.z - liveZ) > LIVE_RADIUS) {
					continue;
				}
				for (int o = 0; o < q.length; o += QUAD_INTS) {
					int bi = q[o] * 4;
					float ox = b[bi], oy = b[bi + 1], oz = b[bi + 2];
					int light = b[bi + 3];
					float nx = Float.intBitsToFloat(q[o + 1]), ny = Float.intBitsToFloat(q[o + 2]), nz = Float.intBitsToFloat(q[o + 3]);
					for (int i = 0; i < 4; i++) {
						int w = o + 4 + i * 6;
						buf.addVertex(pose, ox + Float.intBitsToFloat(q[w]), oy + Float.intBitsToFloat(q[w + 1]), oz + Float.intBitsToFloat(q[w + 2]))
							.setColor(q[w + 5]).setUv(Float.intBitsToFloat(q[w + 3]), Float.intBitsToFloat(q[w + 4]))
							.setLight(light).setNormal(pose, nx, ny, nz);
					}
				}
			}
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
				if (o.has("windX") && o.has("windZ")) {
					SnowField.setWind(new int[]{o.get("windX").getAsInt(), o.get("windZ").getAsInt()});
				}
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
				int[] wind = SnowField.windDir();
				if (wind != null) {
					o.addProperty("windX", wind[0]);
					o.addProperty("windZ", wind[1]);
				}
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
		zonePending = false;
		COLS.clear();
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
