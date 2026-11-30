package io.github.w133y.bettersnow.compat;

import io.github.w133y.bettersnow.BetterSnow;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Wind from mods that simulate it: WindLink (a shared, terrain-aware wind field) or Particle Rain
 * (its own gusty wind). Without either there is no wind and nothing here changes anything.
 *
 * <p>Two views of it: the wind right now (falling snow drifts with it) and the prevailing wind,
 * averaged over a few minutes (where snow piles up: drifts behind obstacles, snow plastered on
 * windward faces, patches stretched along it). Both are read through method handles, so neither
 * mod is needed to build or run Winter Coat.
 */
public final class Wind {
	/** Ticks between samples of the wind at the player. */
	private static final int SAMPLE_TICKS = 10;
	/** Time constant of the prevailing wind average, in ticks (about two minutes). */
	private static final float AVERAGE_TICKS = 2400f;
	/** Drift of falling snow in blocks per tick at full wind. */
	private static final float DRIFT = 0.12f;

	private static MethodHandle particleRainWind;
	private static MethodHandle windLinkTarget, windLinkKnown, windLinkVx, windLinkVz;
	private static boolean resolved;

	/** Wind now, as a unit direction times a strength 0..1. */
	private static float nowX, nowZ;
	/** Prevailing wind (averaged), same units. */
	private static float avgX, avgZ;
	/** Falling snow drift accumulated so far (blocks), and that of the tick before (it only grows: doubles). */
	private static double driftX, driftZ, lastDriftX, lastDriftZ;
	private static int ticks;
	/** Strength (blocks per tick) that counts as full wind, from the strongest seen. */
	private static float scale = 1e-3f;

	private Wind() {
	}

	/** Whether a wind mod is present at all. */
	public static boolean available() {
		resolve();
		return particleRainWind != null || windLinkTarget != null;
	}

	private static void resolve() {
		if (resolved) {
			return;
		}
		resolved = true;
		MethodHandles.Lookup lookup = MethodHandles.lookup();
		FabricLoader loader = FabricLoader.getInstance();
		if (loader.isModLoaded("windlink")) {
			try {
				Class<?> data = Class.forName("com.plunderpixels.wind.api.PlunderWindData");
				Class<?> sample = Class.forName("com.plunderpixels.windsource.WindSample");
				windLinkTarget = lookup.findStatic(data, "targetFor",
						MethodType.methodType(sample, String.class, String.class, Level.class, double.class, double.class, double.class))
					.asType(MethodType.methodType(Object.class, String.class, String.class, Level.class, double.class, double.class, double.class));
				windLinkKnown = lookup.findVirtual(sample, "known", MethodType.methodType(boolean.class))
					.asType(MethodType.methodType(boolean.class, Object.class));
				windLinkVx = lookup.findVirtual(sample, "vx", MethodType.methodType(double.class))
					.asType(MethodType.methodType(double.class, Object.class));
				windLinkVz = lookup.findVirtual(sample, "vz", MethodType.methodType(double.class))
					.asType(MethodType.methodType(double.class, Object.class));
			} catch (ReflectiveOperationException | RuntimeException e) {
				windLinkTarget = null;
				BetterSnow.LOGGER.info("WindLink is installed but its wind could not be read: {}", e.toString());
			}
		}
		if (loader.isModLoaded("particlerain")) {
			try {
				Class<?> pr = Class.forName("pigcart.particlerain.ParticleRain");
				particleRainWind = lookup.findStatic(pr, "getWind",
						MethodType.methodType(org.joml.Vector3f.class, double.class, double.class, double.class));
			} catch (ReflectiveOperationException | RuntimeException e) {
				BetterSnow.LOGGER.info("Particle Rain is installed but its wind could not be read: {}", e.toString());
			}
		}
	}

	/** Raw wind (blocks per tick) at a point into out[0..1], or false when there is none. */
	private static boolean sample(ClientLevel level, double x, double y, double z, float[] out) {
		try {
			if (windLinkTarget != null) {
				Object s = (Object) windLinkTarget.invokeExact(BetterSnow.MOD_ID, "snow", (Level) level, x, y, z);
				if (s != null && (boolean) windLinkKnown.invokeExact(s)) {
					out[0] = (float) (double) windLinkVx.invokeExact(s);
					out[1] = (float) (double) windLinkVz.invokeExact(s);
					return true;
				}
			}
			if (particleRainWind != null) {
				org.joml.Vector3f v = (org.joml.Vector3f) particleRainWind.invokeExact(x, y, z);
				out[0] = v.x;
				out[1] = v.z;
				return true;
			}
		} catch (Throwable t) {
			BetterSnow.LOGGER.warn("Reading the wind failed; going on without it", t);
			windLinkTarget = null;
			particleRainWind = null;
		}
		return false;
	}

	/** Main thread, once per tick. */
	public static void tick(ClientLevel level) {
		if (!available()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return;
		}
		lastDriftX = driftX;
		lastDriftZ = driftZ;
		if (ticks++ % SAMPLE_TICKS == 0) {
			float[] w = new float[2];
			// High up, out of the ground's shelter: Particle Rain has no wind below y 50 (its direction is the same).
			if (sample(level, mc.player.getX(), Math.max(mc.player.getY(), 100.0), mc.player.getZ(), w)) {
				float len = (float) Math.sqrt(w[0] * w[0] + w[1] * w[1]);
				scale = Math.max(scale * 0.9995f, len);
				nowX = w[0] / scale;
				nowZ = w[1] / scale;
			} else {
				nowX = nowZ = 0f;
			}
			if (ticks == 1) {
				// The first sample in a world: the wind blowing now is the best guess of the prevailing one.
				avgX = nowX;
				avgZ = nowZ;
			}
			float k = SAMPLE_TICKS / AVERAGE_TICKS;
			avgX += (nowX - avgX) * k;
			avgZ += (nowZ - avgZ) * k;
		}
		driftX += nowX * DRIFT;
		driftZ += nowZ * DRIFT;
	}

	/** The wind the lying snow fell in (8 compass steps {x, z}), or null. */
	private static int[] settled;

	/**
	 * Snow starts falling: from now on it settles in the prevailing wind (snow plastered on
	 * windward faces). The virtual snow field turns to it only while no virtual snow lies, so
	 * snow that is already there never changes shape.
	 */
	public static void snowfallStarted(boolean fieldFree) {
		if (!available()) {
			return;
		}
		int[] dir = prevailing();
		boolean changed = !java.util.Arrays.equals(dir, settled);
		settled = dir;
		if (fieldFree && !java.util.Arrays.equals(dir, io.github.w133y.bettersnow.core.SnowField.windDir())) {
			io.github.w133y.bettersnow.core.SnowField.setWind(dir);
			io.github.w133y.bettersnow.virtual.VirtualSnow.invalidate();
			changed = true;
		}
		if (changed) {
			BetterSnow.remeshLoaded();
		}
	}

	/** The wind the lying snow fell in (8 compass steps {x, z}), or null. */
	public static int[] settled() {
		return settled;
	}

	public static void reset() {
		settled = null;
		io.github.w133y.bettersnow.core.SnowField.setWind(null);
		nowX = nowZ = avgX = avgZ = 0f;
		driftX = driftZ = lastDriftX = lastDriftZ = 0;
		ticks = 0;
	}

	/**
	 * Sideways texture shift for a column of vanilla falling snow at (x, z), so its flakes drift
	 * with the wind: the drift so far, projected on the column's face (which turns to the camera).
	 */
	public static float columnDrift(int x, int z, float partialTick) {
		if (nowX == 0f && nowZ == 0f && driftX == 0f && driftZ == 0f) {
			return 0f;
		}
		Vec3 cam = io.github.w133y.bettersnow.Mc.cameraPos();
		float dx = (float) (x + 0.5 - cam.x), dz = (float) (z + 0.5 - cam.z);
		float len = (float) Math.sqrt(dx * dx + dz * dz);
		if (len < 1e-3f) {
			return 0f;
		}
		double wx = lastDriftX + (driftX - lastDriftX) * partialTick, wz = lastDriftZ + (driftZ - lastDriftZ) * partialTick;
		// The face runs along (-dz, dx); moving the texture back moves the flakes forward. The
		// texture repeats every block, so only the fraction matters (kept small for float).
		double shift = -(wx * -dz + wz * dx) / len;
		return (float) (shift - Math.floor(shift));
	}

	/**
	 * Prevailing wind direction as one of 8 compass steps {x, z} (each -1, 0 or 1), or null when
	 * there is no steady wind.
	 */
	public static int[] prevailing() {
		float len = (float) Math.sqrt(avgX * avgX + avgZ * avgZ);
		if (len < 0.2f) {
			return null;
		}
		double a = Math.atan2(avgZ, avgX);
		int sector = (int) Math.round(a / (Math.PI / 4)) & 7;
		int[][] dirs = {{1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}, {0, -1}, {1, -1}};
		return dirs[sector];
	}
}
