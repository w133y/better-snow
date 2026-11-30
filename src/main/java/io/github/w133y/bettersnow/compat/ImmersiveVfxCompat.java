package io.github.w133y.bettersnow.compat;

import io.github.w133y.bettersnow.BetterSnow;
import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.snow.Climate;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Support for ImmersiveVFX (client effects overhaul by Shinyflvres). Reached through reflection
 * and an optional mixin, so Winter Coat neither needs it nor breaks without it.
 *
 * <ul>
 * <li>ImmersiveVFX lets a placed block spring into place; snow waits until it has landed
 *     instead of settling in mid-air.</li>
 * <li>ImmersiveVFX draws its own weather from biome tags. Where Winter Coat turns rain into
 *     virtual snowfall, its weather and ambience follow as for a snowy plain (see
 *     {@code ImmersiveVfxTagsMixin}).</li>
 * </ul>
 */
public final class ImmersiveVfxCompat {
	public static final boolean LOADED = FabricLoader.getInstance().isModLoaded("immersivevfx");
	private static final MethodHandle PLACING = find();

	private ImmersiveVfxCompat() {
	}

	private static MethodHandle find() {
		if (!LOADED) {
			return null;
		}
		try {
			Class<?> c = Class.forName("com.shinyflvres.immersivevfx.client.SmoothBlockPlace");
			return MethodHandles.publicLookup().findStatic(c, "hidden", MethodType.methodType(boolean.class, long.class));
		} catch (ReflectiveOperationException | LinkageError e) {
			BetterSnow.LOGGER.warn("ImmersiveVFX found, but its block placement hook is not: snow will not wait for placed blocks", e);
			return null;
		}
	}

	/** Whether the block placement hook was found (for tests). */
	public static boolean placementHooked() {
		return PLACING != null;
	}

	/** Whether ImmersiveVFX is still springing this block into place. */
	public static boolean placing(BlockPos pos) {
		if (PLACING == null) {
			return false;
		}
		try {
			return (boolean) PLACING.invokeExact(pos.asLong());
		} catch (Throwable t) {
			return false;
		}
	}

	/**
	 * The biome ImmersiveVFX should take this one for: a snowy plain where Winter Coat makes it
	 * snow (temperature offset or "snow everywhere"), otherwise null (no change).
	 */
	public static Holder<Biome> coldStandIn(Holder<Biome> biome) {
		BetterSnowConfig cfg = BetterSnowConfig.get();
		if (!cfg.virtualSnow) {
			return null;
		}
		Biome b = biome.value();
		float t = b.getBaseTemperature();
		if (!b.hasPrecipitation() || t < Climate.SNOW_THRESHOLD) {
			return null; // dry, or snowy already
		}
		if (!cfg.snowEverywhere && t + cfg.temperatureOffset >= Climate.SNOW_THRESHOLD) {
			return null;
		}
		var level = Minecraft.getInstance().level;
		if (level == null) {
			return null;
		}
		return level.registryAccess().lookupOrThrow(Registries.BIOME).get(Biomes.SNOWY_PLAINS).orElse(null);
	}
}
