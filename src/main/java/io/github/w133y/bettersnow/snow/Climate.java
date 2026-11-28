package io.github.w133y.bettersnow.snow;

import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.virtual.VirtualSnow;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;

/**
 * Client-side climate queries usable from chunk-meshing threads.
 *
 * <p>Biome data is read through {@link BlockAndTintGetter#getBlockTint} with a custom
 * {@link ColorResolver} that packs temperature and precipitation into a colour. Both vanilla
 * and Sodium support custom resolvers on their meshing threads, and the biome-blend averaging
 * gives smooth climate borders for free.
 */
public final class Climate {
	private static final float T_MIN = -1.0f;
	private static final float T_RANGE = 3.0f;
	public static final float SNOW_THRESHOLD = 0.15f;
	// Same construction as Biome.TEMPERATURE_NOISE so the height snow line matches vanilla.
	private static final SimplexNoise HEIGHT_NOISE = new SimplexNoise(new WorldgenRandom(new LegacyRandomSource(1234L)), true);

	public static final ColorResolver RESOLVER = (biome, x, z) -> encode(biome);

	private Climate() {
	}

	private static int encode(Biome biome) {
		float t = biome.getBaseTemperature();
		int r = Math.clamp(Math.round((t - T_MIN) / T_RANGE * 255f), 0, 255);
		int g = biome.hasPrecipitation() ? 255 : 0;
		return 0xFF000000 | r << 16 | g << 8;
	}

	private static int seaLevel() {
		ClientLevel level = Minecraft.getInstance().level;
		return level != null ? level.getSeaLevel() : 63;
	}

	/** Raw sample: returns NaN when no biome data is available (e.g. the empty getter). */
	private static int sample(BlockAndTintGetter level, BlockPos pos) {
		return level.getBlockTint(pos, RESOLVER);
	}

	/** Biome temperature at a position including height cooling, without the configured offset. */
	public static float baseTemperature(BlockAndTintGetter level, BlockPos pos) {
		return baseTemperature(sample(level, pos), pos);
	}

	/** {@link #baseTemperature} from an already taken sample (each sample is a biome lookup). */
	private static float baseTemperature(int c, BlockPos pos) {
		if (c == -1) {
			return 2f;
		}
		float t = ((c >> 16) & 0xFF) / 255f * T_RANGE + T_MIN;
		int snowLevel = seaLevel() + 17;
		if (pos.getY() > snowLevel) {
			float v = HEIGHT_NOISE.get(pos.getX() / 8.0F, pos.getZ() / 8.0F) * 8.0f;
			t -= (v + pos.getY() - snowLevel) * 0.05f / 40.0f;
		}
		return t;
	}

	/** Temperature as this mod sees it: biome temperature plus the configured offset. */
	public static float temperature(BlockAndTintGetter level, BlockPos pos) {
		return baseTemperature(level, pos) + BetterSnowConfig.get().temperatureOffset;
	}

	public static boolean hasPrecipitation(BlockAndTintGetter level, BlockPos pos) {
		return hasPrecipitation(sample(level, pos));
	}

	private static boolean hasPrecipitation(int c) {
		return c != -1 && ((c >> 8) & 0xFF) >= 128;
	}

	/** Vanilla snow climate: snow lies here permanently, so decorations are permanent too. */
	public static boolean naturallySnowy(BlockAndTintGetter level, BlockPos pos) {
		int c = sample(level, pos);
		return hasPrecipitation(c) && baseTemperature(c, pos) < SNOW_THRESHOLD;
	}

	/** Rain here, but this mod shows snow (see {@link #virtualSnowfall}), from one sample. */
	private static boolean virtualSnowfall(int c, BlockPos pos) {
		if (!hasPrecipitation(c)) {
			return false;
		}
		float t = baseTemperature(c, pos);
		if (t < SNOW_THRESHOLD) {
			return false; // naturally snowy
		}
		BetterSnowConfig cfg = BetterSnowConfig.get();
		return cfg.snowEverywhere || t + cfg.temperatureOffset < SNOW_THRESHOLD;
	}

	/**
	 * Where vanilla would rain but this mod shows snow: colder through the temperature offset,
	 * or the "snow everywhere" mode. Snow here is virtual: drawn by the client only.
	 */
	public static boolean virtualSnowfall(BlockAndTintGetter level, BlockPos pos) {
		return virtualSnowfall(sample(level, pos), pos);
	}

	/** True where this mod shows snow decoration right now. */
	public static boolean snowyAt(BlockAndTintGetter level, BlockPos pos) {
		int c = sample(level, pos);
		if (hasPrecipitation(c) && baseTemperature(c, pos) < SNOW_THRESHOLD) {
			return true;
		}
		return VirtualSnow.amount() > 0f && BetterSnowConfig.get().virtualSnow
			&& VirtualSnow.coversColumn(pos.getX(), pos.getZ()) && virtualSnowfall(c, pos);
	}
}
