package io.github.w133y.bettersnow.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.github.w133y.bettersnow.BetterSnow;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Single config file shared by the Mod Menu screen and the Sodium page. */
public final class BetterSnowConfig {
	public enum PhantomMode {
		/** At least 3 of the 4 horizontal neighbours are snow. */
		THREE_OF_FOUR,
		/** Snow neighbours are at least as many as open-air neighbours. */
		PREFER_SNOW,
		/** Snow neighbours must outnumber open-air neighbours. */
		PREFER_AIR,
		/** Every non-solid neighbour must be snow. */
		ONLY_SNOW
	}

	public enum Preset { LOW, MEDIUM, HIGH, CUSTOM }

	// Snow
	public boolean caps = true;
	public boolean fringe = true;
	public boolean phantomSnow = true;
	public PhantomMode phantomMode = PhantomMode.PREFER_SNOW;
	/** Allow small breaks in caps on thin parts (rails, wall tops). */
	public boolean capGaps = true;
	public boolean whiteLeaves = true;
	/** Snow reaches the ground under trees (as if falling through the leaves). */
	public boolean snowUnderTrees = true;
	public boolean footprints = true;

	// Animations
	public boolean animations = true;
	public float animationSpeed = 1.0f;
	public int growTicks = 70;
	public int meltTicks = 100;
	public int waveDelayTicks = 3;
	public boolean animationParticles = true;

	// Frost and icicles
	public boolean frost = true;
	public float frostStrength = 0.7f;
	public boolean icicles = true;
	/** Chance that an eligible eave position gets an icicle. */
	public float icicleChance = 0.35f;
	public boolean icicleDrips = true;

	// Temperature and virtual weather
	/** Added to biome temperature; negative values make the world colder. */
	public float temperatureOffset = 0.0f;
	public boolean snowEverywhere = false;
	/** Off by default: snow where the world has none is an opt-in look. */
	public boolean virtualSnow = false;
	public boolean persistVirtualSnow = false;

	// Performance
	public Preset preset = Preset.HIGH;

	/** Config file layout version (migrations below). */
	public int configVersion = CURRENT_VERSION;
	private static final int CURRENT_VERSION = 2;
	public int animationDistance = 48;
	public int maxAnimations = 512;

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static BetterSnowConfig instance = new BetterSnowConfig();

	public static BetterSnowConfig get() {
		return instance;
	}

	private static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve(BetterSnow.MOD_ID + ".json");
	}

	public static void load() {
		Path file = path();
		if (Files.exists(file)) {
			try {
				BetterSnowConfig loaded = GSON.fromJson(Files.readString(file), BetterSnowConfig.class);
				if (loaded != null) {
					instance = loaded.sanitized();
				}
			} catch (Exception e) {
				BetterSnow.LOGGER.warn("Failed to read config, using defaults", e);
			}
		}
		save();
	}

	public static void save() {
		try {
			Files.writeString(path(), GSON.toJson(instance));
		} catch (IOException e) {
			BetterSnow.LOGGER.warn("Failed to write config", e);
		}
	}

	public BetterSnowConfig copy() {
		return GSON.fromJson(GSON.toJson(this), BetterSnowConfig.class);
	}

	public static void set(BetterSnowConfig config) {
		instance = config.sanitized();
		save();
	}

	private BetterSnowConfig sanitized() {
		if (configVersion < 2) {
			// Version 2 turned virtual snow off by default.
			virtualSnow = false;
		}
		configVersion = CURRENT_VERSION;
		if (phantomMode == null) phantomMode = PhantomMode.PREFER_SNOW;
		if (preset == null) preset = Preset.CUSTOM;
		animationSpeed = clamp(animationSpeed, 0.25f, 4f);
		growTicks = Math.clamp(growTicks, 5, 200);
		meltTicks = Math.clamp(meltTicks, 5, 200);
		waveDelayTicks = Math.clamp(waveDelayTicks, 0, 20);
		frostStrength = clamp(frostStrength, 0f, 1f);
		icicleChance = clamp(icicleChance, 0f, 1f);
		temperatureOffset = clamp(temperatureOffset, -2f, 2f);
		animationDistance = Math.clamp(animationDistance, 8, 128);
		maxAnimations = Math.clamp(maxAnimations, 16, 4096);
		return this;
	}

	public void applyPreset(Preset p) {
		preset = p;
		switch (p) {
			case LOW -> { animations = false; animationParticles = false; capGaps = false; animationDistance = 24; maxAnimations = 64; icicleDrips = false; }
			case MEDIUM -> { animations = true; animationParticles = false; animationDistance = 32; maxAnimations = 256; icicleDrips = true; }
			case HIGH -> { animations = true; animationParticles = true; animationDistance = 48; maxAnimations = 512; icicleDrips = true; }
			case CUSTOM -> { }
		}
	}

	private static float clamp(float v, float lo, float hi) {
		return Float.isNaN(v) ? lo : Math.max(lo, Math.min(hi, v));
	}
}
