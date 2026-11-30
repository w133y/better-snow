package io.github.w133y.bettersnow;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.Arrays;

/**
 * Re-meshes the snow-bearing part of the world in the background of play: a request queues
 * the chunk columns in range nearest first, and each tick only a few of them are marked dirty,
 * so the renderer never gets thousands of sections at once (that is a frame-time spike and,
 * repeated, a constant drain on the chunk builders). Per column only the height band that can
 * hold snow decoration is re-meshed, not the caves below or the sky above.
 */
public final class Remesher {
	/** Whole view (render distance). */
	public static final int ALL = Integer.MAX_VALUE;
	/** Close range: the part of the view where a small change is visible at all. */
	public static final int NEAR = 64;
	/** Chunk columns marked dirty per tick: a full view at render distance 12 takes about a second. */
	private static final int COLUMNS_PER_TICK = 48;

	/** Columns to do, nearest first, as chunk keys; done up to {@link #cursor}. */
	private static final LongArrayList QUEUE = new LongArrayList();
	private static int cursor;
	/** Radius (blocks) of the sweep in progress, and of the next one requested (-1 = none). */
	private static int activeRadius = -1, requested = -1;
	/** Per column of the current sweep: lowest ground (high 32 bits) and highest top (low 32 bits). */
	private static final Long2LongOpenHashMap HEIGHTS = new Long2LongOpenHashMap();
	private static final long UNLOADED = Long.MIN_VALUE;
	private static int[] offsets = new int[0];
	private static int offsetsRange = -1;
	/** Near-only requests left the far chunks a step behind, since tick {@link #nearAt}. */
	private static boolean farBehind;
	private static int nearAt, ticks;
	/** Ticks without near requests after which the far chunks catch up. */
	private static final int CATCH_UP_TICKS = 200;

	private Remesher() {
	}

	/** Re-mesh everything within {@code radius} blocks of the player, spread over the next ticks. */
	public static void request(int radius) {
		requested = Math.max(requested, radius);
		if (radius == ALL) {
			farBehind = false;
		} else {
			farBehind = true;
			nearAt = ticks;
		}
		if (Profiling.ON) {
			Profiling.REMESH_SWEEPS.incrementAndGet();
		}
	}

	public static void clear() {
		QUEUE.clear();
		cursor = 0;
		activeRadius = requested = -1;
		HEIGHTS.clear();
		farBehind = false;
	}

	/** Main thread, once per tick. */
	public static void tick(ClientLevel level) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return;
		}
		int pcx = SectionPos.blockToSectionCoord(mc.player.getBlockX());
		int pcz = SectionPos.blockToSectionCoord(mc.player.getBlockZ());
		ticks++;
		if (farBehind && ticks - nearAt > CATCH_UP_TICKS) {
			request(ALL);
		}
		if (requested >= 0) {
			boolean running = cursor < QUEUE.size();
			if (running && requested <= activeRadius) {
				// The sweep under way covers it: its nearest columns go first again, the rest of
				// the sweep follows on (restarting it each time could leave the far end undone).
				prepend(mc, pcx, pcz, requested);
			} else {
				// A wider request starts over from the player, within the larger radius.
				enqueue(mc, pcx, pcz, running ? Math.max(requested, activeRadius) : requested);
			}
			requested = -1;
		}
		int done = 0;
		while (cursor < QUEUE.size() && done < COLUMNS_PER_TICK) {
			long k = QUEUE.getLong(cursor++);
			column(level, (int) (k >> 32), (int) k);
			done++;
		}
		if (cursor >= QUEUE.size() && !QUEUE.isEmpty()) {
			QUEUE.clear();
			cursor = 0;
			activeRadius = -1;
			HEIGHTS.clear();
		}
	}

	private static void enqueue(Minecraft mc, int pcx, int pcz, int radius) {
		int r = mc.options.getEffectiveRenderDistance() + 1;
		if (radius != ALL) {
			r = Math.min(r, (radius >> 4) + 1);
		}
		if (r != offsetsRange) {
			offsets = ringOrder(r);
			offsetsRange = r;
		}
		QUEUE.clear();
		cursor = 0;
		HEIGHTS.clear();
		activeRadius = radius;
		for (int o : offsets) {
			int cx = pcx + (short) (o >> 16), cz = pcz + (short) o;
			QUEUE.add(((long) cx << 32) | (cz & 0xFFFFFFFFL));
		}
	}

	/** Puts the columns within {@code radius} in front of the rest of the sweep under way. */
	private static void prepend(Minecraft mc, int pcx, int pcz, int radius) {
		int r = Math.min(mc.options.getEffectiveRenderDistance() + 1, (radius >> 4) + 1);
		int[] near = ringOrder(r);
		it.unimi.dsi.fastutil.longs.LongOpenHashSet seen = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(near.length);
		LongArrayList next = new LongArrayList(near.length + QUEUE.size() - cursor);
		for (int o : near) {
			long k = ((long) (pcx + (short) (o >> 16)) << 32) | ((pcz + (short) o) & 0xFFFFFFFFL);
			seen.add(k);
			next.add(k);
		}
		for (int i = cursor; i < QUEUE.size(); i++) {
			long k = QUEUE.getLong(i);
			if (!seen.contains(k)) {
				next.add(k);
			}
		}
		QUEUE.clear();
		QUEUE.addAll(next);
		cursor = 0;
	}

	/** Offsets (dx << 16 | dz & 0xFFFF) of the square of radius r, sorted by distance. */
	private static int[] ringOrder(int r) {
		int n = 2 * r + 1;
		long[] keyed = new long[n * n];
		int i = 0;
		for (int dx = -r; dx <= r; dx++) {
			for (int dz = -r; dz <= r; dz++) {
				keyed[i++] = ((long) (dx * dx + dz * dz) << 32) | (((dx & 0xFFFF) << 16 | (dz & 0xFFFF)) & 0xFFFFFFFFL);
			}
		}
		Arrays.sort(keyed);
		int[] out = new int[keyed.length];
		for (int j = 0; j < keyed.length; j++) {
			out[j] = (int) keyed[j];
		}
		return out;
	}

	/** Marks the snow band of one chunk column dirty: from the lowest ground nearby to its top. */
	private static void column(ClientLevel level, int cx, int cz) {
		long own = heights(level, cx, cz);
		if (own == UNLOADED) {
			return;
		}
		int lo = (int) (own >> 32), hi = (int) own;
		for (int a = -1; a <= 1; a++) {
			for (int b = -1; b <= 1; b++) {
				long h = heights(level, cx + a, cz + b);
				if (h != UNLOADED) {
					lo = Math.min(lo, (int) (h >> 32));
				}
			}
		}
		columnBand(level, cx, cz, lo, hi);
	}

	/**
	 * Marks the given chunk columns dirty right away (small areas that must update this frame,
	 * like the live snow zone), each only in its snow band.
	 */
	public static void columnsNow(ClientLevel level, int cx0, int cz0, int cx1, int cz1) {
		for (int cx = cx0; cx <= cx1; cx++) {
			for (int cz = cz0; cz <= cz1; cz++) {
				column(level, cx, cz);
			}
		}
		if (QUEUE.isEmpty()) {
			HEIGHTS.clear(); // no sweep is using the cache: do not keep heights that may go stale
		}
	}

	private static void columnBand(ClientLevel level, int cx, int cz, int lo, int hi) {
		// Phantom snow sits up to two blocks under a host's top; frost and drift a few blocks in.
		int sy0 = Math.max(level.getMinSectionY(), SectionPos.blockToSectionCoord(lo - 4));
		int sy1 = Math.min(level.getMaxSectionY(), SectionPos.blockToSectionCoord(hi + 1));
		Mc.remeshSections(cx, sy0, cz, cx, sy1, cz);
	}

	/** Lowest ground and highest top of a loaded chunk column (cached for the sweep). */
	private static long heights(ClientLevel level, int cx, int cz) {
		long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
		long cached = HEIGHTS.getOrDefault(key, Long.MAX_VALUE);
		if (cached != Long.MAX_VALUE) {
			return cached;
		}
		LevelChunk c = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
		long v = UNLOADED;
		if (c != null) {
			int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
			for (int x = 0; x < 16; x++) {
				for (int z = 0; z < 16; z++) {
					lo = Math.min(lo, c.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z));
					hi = Math.max(hi, c.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z));
				}
			}
			v = ((long) lo << 32) | (hi & 0xFFFFFFFFL);
		}
		HEIGHTS.put(key, v);
		return v;
	}
}
