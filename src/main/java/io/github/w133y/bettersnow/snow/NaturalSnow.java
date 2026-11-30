package io.github.w133y.bettersnow.snow;

import io.github.w133y.bettersnow.BetterSnow;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;

/**
 * How much snow lies in naturally snowy places right now. Caps and icicles scale with it:
 * snowfall piles caps up, clear weather lets the snow settle (it never goes below the settled
 * depth - in a snowy biome there is always snow).
 */
public final class NaturalSnow {
	public static final float SETTLED = 0.55f;
	private static final float STEP = 1f / 16f;
	private static final float GROW_PER_TICK = 1f / (20 * 150);
	private static final float SETTLE_PER_TICK = 1f / (20 * 900);

	private static float raw = 0.8f;
	private static volatile float level = 0.8f;
	private static int steps;
	private static boolean wasSnowing;

	private NaturalSnow() {
	}

	/** Current depth factor SETTLED..1 used by meshing. */
	public static float level() {
		return level;
	}

	public static void tick(ClientLevel world) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return;
		}
		BlockPos at = mc.player.blockPosition();
		boolean snowing = world.isRaining() && Climate.naturallySnowy(world, at);
		if (snowing && !wasSnowing) {
			io.github.w133y.bettersnow.compat.Wind.snowfallStarted(io.github.w133y.bettersnow.virtual.VirtualSnow.amount() <= 0f);
		}
		wasSnowing = snowing;
		if (snowing) {
			raw = Math.min(1f, raw + GROW_PER_TICK * world.getRainLevel(1f));
		} else {
			raw = Math.max(SETTLED, raw - SETTLE_PER_TICK);
		}
		float q = Math.round(raw / STEP) * STEP;
		if (q != level) {
			level = q;
			// A small step, invisible far away: the whole view only every third time.
			if (++steps % 3 == 0) {
				BetterSnow.remeshLoaded();
			} else {
				BetterSnow.remeshNear();
			}
		}
	}

	public static void reset() {
		raw = 0.8f;
		level = 0.8f;
	}

	/** Test hook. */
	public static void setForTesting(float value) {
		raw = value;
		level = value;
		BetterSnow.remeshLoaded();
	}
}
