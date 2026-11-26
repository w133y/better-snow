package io.github.w133y.bettersnow.config;

import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.ObjIntConsumer;
import java.util.function.ToIntFunction;

/**
 * Every user-facing option, described once. The Mod Menu screen and the Sodium page are both
 * built from this list, so they always show the same options and write the same config file.
 */
public final class ConfigOptions {
	public enum Group { SNOW, ANIMATIONS, FROST, TEMPERATURE, PERFORMANCE }

	public sealed interface Opt permits Bool, Int, Choice {
		String key();

		Group group();

		/** Whether changing it requires re-meshing the world. */
		boolean remesh();

		default Component name() {
			return Component.translatable("bettersnow.option." + key());
		}

		default Component tooltip() {
			return Component.translatable("bettersnow.option." + key() + ".tooltip");
		}
	}

	public record Bool(String key, Group group, boolean remesh,
			Function<BetterSnowConfig, Boolean> get, BiConsumer<BetterSnowConfig, Boolean> set) implements Opt {
	}

	public record Int(String key, Group group, boolean remesh, int min, int max, int step,
			ToIntFunction<BetterSnowConfig> get, ObjIntConsumer<BetterSnowConfig> set, IntFunction<Component> format) implements Opt {
	}

	public record Choice<E extends Enum<E>>(String key, Group group, boolean remesh, Class<E> type,
			Function<BetterSnowConfig, E> get, BiConsumer<BetterSnowConfig, E> set) implements Opt {
		public Component valueName(E value) {
			return Component.translatable("bettersnow.option." + key + "." + value.name().toLowerCase());
		}
	}

	private static IntFunction<Component> px10() {
		return v -> Component.literal(String.format("%.1f px", v / 10f));
	}

	private static IntFunction<Component> percent() {
		return v -> Component.literal(v + "%");
	}

	private static IntFunction<Component> ticks() {
		return v -> Component.literal(String.format("%.1f s", v / 20f));
	}

	private static IntFunction<Component> blocks() {
		return v -> Component.literal(v + " m");
	}

	public static final List<Opt> ALL = List.of(
		// Snow
		new Bool("caps", Group.SNOW, true, c -> c.caps, (c, v) -> c.caps = v),
		new Bool("fringe", Group.SNOW, true, c -> c.fringe, (c, v) -> c.fringe = v),
		new Bool("phantom_snow", Group.SNOW, true, c -> c.phantomSnow, (c, v) -> c.phantomSnow = v),
		new Choice<>("phantom_mode", Group.SNOW, true, BetterSnowConfig.PhantomMode.class, c -> c.phantomMode, (c, v) -> c.phantomMode = v),
		new Int("cap_thickness", Group.SNOW, true, 5, 40, 1, c -> Math.round(c.capThickness * 10), (c, v) -> c.capThickness = v / 10f, px10()),
		new Int("cap_roughness", Group.SNOW, true, 0, 100, 5, c -> Math.round(c.capRoughness * 100), (c, v) -> c.capRoughness = v / 100f, percent()),
		new Bool("cap_gaps", Group.SNOW, true, c -> c.capGaps, (c, v) -> c.capGaps = v),
		new Bool("footprints", Group.SNOW, false, c -> c.footprints, (c, v) -> c.footprints = v),
		// Animations
		new Bool("animations", Group.ANIMATIONS, false, c -> c.animations, (c, v) -> c.animations = v),
		new Int("animation_speed", Group.ANIMATIONS, false, 25, 400, 25, c -> Math.round(c.animationSpeed * 100), (c, v) -> c.animationSpeed = v / 100f, percent()),
		new Int("grow_ticks", Group.ANIMATIONS, false, 5, 200, 5, c -> c.growTicks, (c, v) -> c.growTicks = v, ticks()),
		new Int("melt_ticks", Group.ANIMATIONS, false, 5, 200, 5, c -> c.meltTicks, (c, v) -> c.meltTicks = v, ticks()),
		new Int("wave_delay", Group.ANIMATIONS, false, 0, 20, 1, c -> c.waveDelayTicks, (c, v) -> c.waveDelayTicks = v, ticks()),
		new Bool("animation_particles", Group.ANIMATIONS, false, c -> c.animationParticles, (c, v) -> c.animationParticles = v),
		// Frost, icicles, leaves
		new Bool("frost", Group.FROST, true, c -> c.frost, (c, v) -> c.frost = v),
		new Int("frost_strength", Group.FROST, true, 0, 100, 5, c -> Math.round(c.frostStrength * 100), (c, v) -> c.frostStrength = v / 100f, percent()),
		new Bool("icicles", Group.FROST, true, c -> c.icicles, (c, v) -> c.icicles = v),
		new Int("icicle_chance", Group.FROST, true, 0, 100, 5, c -> Math.round(c.icicleChance * 100), (c, v) -> c.icicleChance = v / 100f, percent()),
		new Bool("icicle_drips", Group.FROST, false, c -> c.icicleDrips, (c, v) -> c.icicleDrips = v),
		new Bool("white_leaves", Group.FROST, true, c -> c.whiteLeaves, (c, v) -> c.whiteLeaves = v),
		// Temperature and virtual weather
		new Int("temperature_offset", Group.TEMPERATURE, true, -200, 200, 5,
			c -> Math.round(c.temperatureOffset * 100), (c, v) -> c.temperatureOffset = v / 100f,
			v -> Component.literal(String.format("%+.2f", v / 100f))),
		new Bool("snow_everywhere", Group.TEMPERATURE, true, c -> c.snowEverywhere, (c, v) -> c.snowEverywhere = v),
		new Bool("virtual_snow", Group.TEMPERATURE, true, c -> c.virtualSnow, (c, v) -> c.virtualSnow = v),
		new Bool("persist_virtual_snow", Group.TEMPERATURE, false, c -> c.persistVirtualSnow, (c, v) -> c.persistVirtualSnow = v),
		// Performance
		new Choice<>("preset", Group.PERFORMANCE, true, BetterSnowConfig.Preset.class, c -> c.preset, BetterSnowConfig::applyPreset),
		new Int("animation_distance", Group.PERFORMANCE, false, 8, 128, 8, c -> c.animationDistance, (c, v) -> c.animationDistance = v, blocks()),
		new Int("max_animations", Group.PERFORMANCE, false, 16, 4096, 16, c -> c.maxAnimations, (c, v) -> c.maxAnimations = v, v -> Component.literal(Integer.toString(v)))
	);

	public static Component groupName(Group g) {
		return Component.translatable("bettersnow.group." + g.name().toLowerCase());
	}

	private ConfigOptions() {
	}
}
