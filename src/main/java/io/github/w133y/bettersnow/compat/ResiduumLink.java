package io.github.w133y.bettersnow.compat;

import io.github.w133y.bettersnow.BetterSnow;
import io.github.w133y.bettersnow.decor.Footprints;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.multiplayer.ClientLevel;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Proxy;

/**
 * Winter Coat working together with Residuum, when it is installed; without it nothing here does anything. All of it
 * goes through Residuum's public API (com.w1z4r_d.residuum.api.ResiduumApi) by reflection, so Winter Coat needs no
 * Residuum to build or to run:
 * <ul>
 * <li>Winter Coat's snow masks show in Residuum's texture editor, to redraw and to take along in its presets and packs;</li>
 * <li>Residuum's footprints are pressed into Winter Coat's snow (caps, the flat snow among layers, virtual snow), and
 * while Residuum draws footprints, Winter Coat leaves its own off so there is one set of them.</li>
 * </ul>
 */
public final class ResiduumLink {
	private static final String API = "com.w1z4r_d.residuum.api.ResiduumApi";
	private static MethodHandle isOn;

	private ResiduumLink() {
	}

	public static void init() {
		if (!FabricLoader.getInstance().isModLoaded("residuum")) {
			return;
		}
		try {
			Class<?> api = Class.forName(API);
			if (api.getField("VERSION").getInt(null) < 1) {
				return;
			}
			api.getMethod("addTextures", String.class, String.class, String.class)
				.invoke(null, BetterSnow.MOD_ID, "textures/snowmask/", "Winter Coat");
			Class<?> surface = Class.forName(API + "$SnowSurface");
			Object snow = Proxy.newProxyInstance(ResiduumLink.class.getClassLoader(), new Class<?>[] {surface}, (self, method, args) ->
				switch (method.getName()) {
					case "top" -> args[0] instanceof ClientLevel level
						? (double) Footprints.surfaceTop(level, (double) args[1], (double) args[2], (double) args[3]) : Double.NaN;
					case "hashCode" -> System.identityHashCode(self);
					case "equals" -> self == args[0];
					case "toString" -> "Winter Coat snow";
					default -> null;
				});
			api.getMethod("addSnowSurface", surface).invoke(null, snow);
			isOn = MethodHandles.publicLookup().findStatic(api, "isOn", MethodType.methodType(boolean.class, String.class));
			BetterSnow.LOGGER.info("Linked with Residuum: snow masks in its texture editor, its footprints on Winter Coat's snow");
		} catch (ReflectiveOperationException | RuntimeException e) {
			BetterSnow.LOGGER.warn("Residuum is installed but could not be linked with", e);
		}
	}

	/** Whether Residuum draws footprints now, so Winter Coat leaves its own off. */
	public static boolean residuumPrints() {
		if (isOn == null) {
			return false;
		}
		try {
			return (boolean) isOn.invokeExact("footprints");
		} catch (Throwable e) {
			return false;
		}
	}
}
