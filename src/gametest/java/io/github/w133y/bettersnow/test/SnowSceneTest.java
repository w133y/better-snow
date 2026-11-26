package io.github.w133y.bettersnow.test;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;

/**
 * Builds a snowy test scene and takes screenshots from several angles.
 * Screenshots are reviewed by hand; this test only fails if the game crashes.
 */
public class SnowSceneTest implements FabricClientGameTest {
	private static final int Y = -60;

	@Override
	public void runTest(ClientGameTestContext context) {
		context.runOnClient(mc -> {
			if (!mc.gui.hud.isHidden()) mc.gui.hud.toggle();
			mc.options.renderDistance().set(6);
		});
		try (TestSingleplayerContext sp = context.worldBuilder().create()) {
			TestServerContext server = sp.getServer();
			sp.getConnection().waitForChunksRender();
			buildScene(server);
			context.waitTicks(40);
			sp.getConnection().waitForChunksRender();
			for (String[] shot : SHOTS) {
				shoot(context, sp, server, shot[0], shot[1]);
			}
			// Heavy snowfall piled up: deeper caps, longer icicles.
			context.runOnClient(mc -> io.github.w133y.bettersnow.snow.NaturalSnow.setForTesting(1f));
			context.waitTicks(20);
			shoot(context, sp, server, "fences_deep", "-3.5 -58.6 2.2 0 28");
			shoot(context, sp, server, "icicles_deep", "-12 -59.4 3.4 0 -12");

			// Same view without the lantern's light, to tell block light from snow colour.
			server.runCommand("setblock 2 " + (Y + 1) + " 8 air");
			context.waitTicks(20);
			shoot(context, sp, server, "fences_nolight", "-3.5 -58.6 2.2 0 28");

			// Animations: place a fence (grow), then break it (melt).
			shoot(context, sp, server, "anim_before", "0.5 -59.0 18.3 0 25");
			server.runCommand("setblock 0 " + Y + " 20 oak_fence");
			context.waitTicks(18);
			context.takeScreenshot(TestScreenshotOptions.of("anim_grow_early").withSize(1280, 720).disableCounterPrefix());
			context.waitTicks(22);
			context.takeScreenshot(TestScreenshotOptions.of("anim_grow_mid").withSize(1280, 720).disableCounterPrefix());
			context.waitTicks(60);
			sp.getConnection().waitForChunksRender();
			context.takeScreenshot(TestScreenshotOptions.of("anim_grow_done").withSize(1280, 720).disableCounterPrefix());
			server.runCommand("setblock 1 " + Y + " 20 snow[layers=3]");
			context.waitTicks(12);
			context.takeScreenshot(TestScreenshotOptions.of("anim_layer_mid").withSize(1280, 720).disableCounterPrefix());
			context.waitTicks(50);
			// The layer gains layers: grows from its old height, no jump.
			server.runCommand("setblock 1 " + Y + " 20 snow[layers=6]");
			context.waitTicks(25);
			context.takeScreenshot(TestScreenshotOptions.of("anim_layer_up_mid").withSize(1280, 720).disableCounterPrefix());
			context.waitTicks(70);
			server.runCommand("setblock 1 " + Y + " 20 air");
			context.waitTicks(20);
			context.takeScreenshot(TestScreenshotOptions.of("anim_melt_mid").withSize(1280, 720).disableCounterPrefix());
			context.waitTicks(100);
			// A fence joins the capped one: only the new rail's snow settles in.
			server.runCommand("setblock -1 " + Y + " 20 oak_fence");
			context.waitTicks(30);
			context.takeScreenshot(TestScreenshotOptions.of("anim_fence_join_mid").withSize(1280, 720).disableCounterPrefix());
			context.waitTicks(100);
			snap(context, sp, "anim_fence_join_done");

			// Footprints: the player walks over capped ground and over snow layers; a wolf follows.
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a resistance 60 255 true");
			server.runCommand("summon wolf -6 " + Y + " -4 {Silent:1b}");
			context.waitTicks(10);
			for (int i = 0; i <= 64; i++) {
				double x = -8 + i * 0.25;
				server.runCommand("tp @p " + x + " " + Y + " -6 -90 0");
				server.runCommand("tp @e[type=wolf] " + (x + 1.5) + " " + Y + " -4 -90 0");
				context.waitTick();
			}
			for (int i = 0; i <= 52; i++) {
				server.runCommand("tp @p " + (-6.5 + i * 0.25) + " " + Y + " 15.5 -90 0");
				context.waitTick();
			}
			server.runCommand("kill @e[type=wolf]");
			server.runCommand("gamemode spectator @a");
			shoot(context, sp, server, "footprints", "0 -56.5 -11 0 45");
			shoot(context, sp, server, "footprints_layers", "0 -57 10.5 0 45");
			shoot(context, sp, server, "footprints_close", "-2 -58.3 -8 0 50");
			context.runOnClient(mc -> io.github.w133y.bettersnow.decor.Footprints.ageForTesting(20 * 150 - 20 * 20));
			shoot(context, sp, server, "footprints_fading", "0 -56.5 -11 0 45");

			// Settings screens.
			context.setScreen(() -> new io.github.w133y.bettersnow.config.BetterSnowScreen(null));
			context.waitTicks(5);
			context.takeScreenshot(TestScreenshotOptions.of("screen_modmenu").withSize(1280, 720).disableCounterPrefix());
			context.setScreen(() -> null);
			if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium")) {
				context.runOnClient(mc -> {
					try {
						mc.gui.setScreen(sodiumPage());
					} catch (Exception e) {
						throw new RuntimeException(e);
					}
				});
				context.waitTicks(5);
				context.takeScreenshot(TestScreenshotOptions.of("screen_sodium").withSize(1280, 720).disableCounterPrefix());
				context.setScreen(() -> null);
			}

			// Virtual snow on plains: colder via the temperature offset, rain falls as snow and settles in patches.
			context.runOnClient(mc -> {
				io.github.w133y.bettersnow.config.BetterSnowConfig cfg = io.github.w133y.bettersnow.config.BetterSnowConfig.get().copy();
				cfg.temperatureOffset = -0.8f;
				io.github.w133y.bettersnow.config.BetterSnowConfig.set(cfg);
			});
			server.runCommand("fill -50 " + Y + " -10 -30 " + Y + " 10 air");
			server.runCommand("fill -44 " + Y + " -2 -40 " + Y + " -2 oak_fence[east=true,west=true]");
			server.runCommand("weather rain");
			shoot(context, sp, server, "virtual_before", "-40 -56 -10 0 30");
			// Snow piles up continuously (as in real weather, only faster), then melts back.
			ramp(context, 0f, 0.5f, 100, sp, "virtual_grow_mid");
			context.waitTicks(60);
			snap(context, sp, "virtual_50");
			ramp(context, 0.5f, 0.85f, 60, sp, null);
			context.waitTicks(60);
			snap(context, sp, "virtual_85");
			shoot(context, sp, server, "virtual_close", "-37.5 -58.2 -6.5 30 45");
			server.runCommand("tp @p -40 -56 -10 0 30");
			context.waitTicks(20);
			ramp(context, 0.85f, 0.3f, 100, sp, "virtual_melt_mid");
			context.waitTicks(60);
			snap(context, sp, "virtual_30");
			shoot(context, sp, server, "virtual_close_30", "-37.5 -58.2 -6.5 30 45");
			// Close-up of the fence while snow settles on it and melts off again.
			server.runCommand("tp @p -41.5 -59.0 -4.3 0 30");
			ramp(context, 0.3f, 0f, 40, sp, null);
			context.waitTicks(120);
			snap(context, sp, "fence_v_bare");
			ramp(context, 0f, 0.9f, 60, sp, null);
			context.waitTicks(20);
			context.takeScreenshot(TestScreenshotOptions.of("fence_v_grow_a").withSize(1280, 720).disableCounterPrefix());
			context.waitTicks(25);
			context.takeScreenshot(TestScreenshotOptions.of("fence_v_grow_b").withSize(1280, 720).disableCounterPrefix());
			context.waitTicks(120);
			snap(context, sp, "fence_v_full");
			server.runCommand("weather clear");
			ramp(context, 0.9f, 0.4f, 60, sp, "fence_v_melt_a");
			ramp(context, 0.4f, 0f, 60, sp, "fence_v_melt_b");
			server.runCommand("weather clear");
			context.runOnClient(mc -> {
				io.github.w133y.bettersnow.config.BetterSnowConfig.set(new io.github.w133y.bettersnow.config.BetterSnowConfig());
				io.github.w133y.bettersnow.virtual.VirtualSnow.setForTesting(mc.level, 0f);
			});
			context.waitTicks(40);

			// Frost: dawn in a cold (taiga) biome.
			server.runCommand("time set 23500");
			context.waitTicks(20);
			sp.getConnection().waitForChunksRender();
			shoot(context, sp, server, "frost", "19.5 -58.3 13.5 0 32");
		}
	}

	/** Moves the virtual snow level linearly over some ticks; screenshots halfway if named. */
	private static void ramp(ClientGameTestContext context, float from, float to, int ticks, TestSingleplayerContext sp, String midShot) {
		for (int i = 1; i <= ticks; i++) {
			float v = from + (to - from) * i / ticks;
			virtualLevel(context, v);
			context.waitTick();
			if (midShot != null && i == ticks / 2) {
				context.takeScreenshot(TestScreenshotOptions.of(midShot).withSize(1280, 720).disableCounterPrefix());
			}
		}
	}

	private static void virtualLevel(ClientGameTestContext context, float value) {
		context.runOnClient(mc -> io.github.w133y.bettersnow.virtual.VirtualSnow.setForTesting(mc.level, value));
	}

	private static void snap(ClientGameTestContext context, TestSingleplayerContext sp, String name) {
		sp.getConnection().waitForChunksRender();
		context.waitTicks(5);
		context.takeScreenshot(TestScreenshotOptions.of(name).withSize(1280, 720).disableCounterPrefix());
	}

	/** Opens Sodium's settings on Better Snow's first page (reflection: Sodium is optional). */
	private static net.minecraft.client.gui.screens.Screen sodiumPage() throws Exception {
		Object config = Class.forName("net.caffeinemc.mods.sodium.client.config.ConfigManager").getField("CONFIG").get(null);
		for (Object mod : (java.util.List<?>) config.getClass().getMethod("getModOptions").invoke(config)) {
			if ("bettersnow".equals(mod.getClass().getMethod("configId").invoke(mod))) {
				Object page = ((java.util.List<?>) mod.getClass().getMethod("pages").invoke(mod)).get(0);
				Class<?> screen = Class.forName("net.caffeinemc.mods.sodium.client.gui.VideoSettingsScreen");
				Class<?> pageType = Class.forName("net.caffeinemc.mods.sodium.client.config.structure.OptionPage");
				return (net.minecraft.client.gui.screens.Screen) screen.getMethod("createScreen", net.minecraft.client.gui.screens.Screen.class, pageType).invoke(null, null, page);
			}
		}
		throw new IllegalStateException("Better Snow not registered with Sodium");
	}

	private static void shoot(ClientGameTestContext context, TestSingleplayerContext sp, TestServerContext server, String name, String tp) {
		server.runCommand("tp @p " + tp);
		context.waitTicks(10);
		sp.getConnection().waitForChunksRender();
		context.waitTicks(5);
		context.takeScreenshot(TestScreenshotOptions.of(name).withSize(1280, 720).disableCounterPrefix());
	}

	private static final String[][] SHOTS = {
		{"overview", "0 -54 -5 0 35"},
		{"fences_close", "-3.5 -58.6 2.2 0 28"},
		{"walls_close", "3.5 -58.6 2.2 0 28"},
		{"stairs_close", "-3 -58.4 5.6 0 32"},
		{"misc_close", "3.5 -58.4 5.6 0 32"},
		{"phantom_close", "0 -58.3 9.0 0 35"},
		{"cliff", "16.5 -56.5 2.5 45 22"},
		{"icicles", "-12 -58.6 2.5 0 -8"},
		{"icicles_close", "-12 -59.4 3.4 0 -12"},
		{"leaves", "-13 -58.2 18.5 180 25"},
		{"stairs_iso", "10.5 -58.6 -7.5 0 30"},
		{"stairs_detail", "-4.5 -59.0 6.3 -20 30"},
	};

	private static void cmd(TestServerContext s, String c) {
		s.runCommand(c);
	}

	private static void set(TestServerContext s, int x, int y, int z, String block) {
		cmd(s, "setblock " + x + " " + y + " " + z + " " + block);
	}

	private static void buildScene(TestServerContext s) {
		cmd(s, "time set 6000");
		cmd(s, "weather clear");
		cmd(s, "fillbiome -24 -64 -16 23 -53 31 minecraft:snowy_plains");
		cmd(s, "gamemode spectator @a");
		cmd(s, "fill -20 " + Y + " -20 20 " + (Y + 10) + " 30 air");

		// Row 1 (z = 5): fence line, wall line.
		for (int x = -6; x <= -1; x++) {
			String st = "oak_fence[" + (x > -6 ? "west=true," : "") + (x < -1 ? "east=true" : "") + "]";
			set(s, x, Y, 5, st.replace(",]", "]"));
		}
		set(s, -6, Y, 6, "oak_fence[north=true]");
		set(s, -6, Y, 5, "oak_fence[east=true,south=true]");
		for (int x = 1; x <= 6; x++) {
			String st = "cobblestone_wall[" + (x > 1 ? "west=low," : "") + (x < 6 ? "east=low" : "") + (x == 1 || x == 6 ? ",up=true" : "") + "]";
			set(s, x, Y, 5, st.replace("[,", "[").replace(",]", "]"));
		}

		// Row 2 (z = 8): stairs, slabs, full blocks, lantern on a post, hopper.
		set(s, -6, Y, 8, "oak_stairs[facing=north]");
		set(s, -5, Y, 8, "oak_stairs[facing=east]");
		set(s, -4, Y, 8, "stone_brick_stairs[facing=south]");
		set(s, -3, Y, 8, "oak_slab[type=bottom]");
		set(s, -2, Y, 8, "oak_slab[type=top]");
		set(s, -1, Y, 8, "oak_planks");
		set(s, 0, Y, 8, "oak_planks");
		set(s, 1, Y, 8, "stone");
		set(s, 2, Y, 8, "oak_fence");
		set(s, 2, Y + 1, 8, "lantern");
		set(s, 3, Y, 8, "hopper");
		set(s, 4, Y, 8, "oak_leaves[persistent=true]");
		set(s, 5, Y, 8, "chain");
		set(s, 6, Y, 8, "cauldron");

		// Row 3 (z = 11..15): real snow ground with plants and a fence inside (phantom snow).
		cmd(s, "fill -6 " + Y + " 11 6 " + Y + " 15 snow[layers=1]");
		set(s, -4, Y, 12, "short_grass");
		set(s, -3, Y, 13, "poppy");
		set(s, -2, Y, 12, "fern");
		set(s, 0, Y, 13, "dandelion");
		set(s, 2, Y, 12, "oak_fence[east=true]");
		set(s, 3, Y, 12, "oak_fence[west=true,east=true]");
		set(s, 4, Y, 12, "oak_fence[west=true]");
		set(s, 1, Y, 14, "oak_sapling");

		// Cliff (x = 10..14): stacked grass blocks with snow on top, for fringe.
		cmd(s, "fill 10 " + Y + " 6 14 " + (Y + 2) + " 10 dirt");
		cmd(s, "fill 10 " + (Y + 2) + " 6 14 " + (Y + 2) + " 10 grass_block[snowy=true]");
		cmd(s, "fill 10 " + (Y + 3) + " 6 14 " + (Y + 3) + " 10 snow[layers=1]");
		set(s, 12, Y + 3, 8, "oak_fence");

		// Isolated stairs and slabs for close inspection (x = 8..13, z = -4).
		set(s, 8, Y, -4, "oak_stairs[facing=east]");
		set(s, 10, Y, -4, "oak_stairs[facing=north]");
		set(s, 12, Y, -4, "oak_slab[type=bottom]");
		set(s, 13, Y, -4, "oak_stairs[facing=south,half=top]");

		// Roof (x = -14..-10, z = 6..10) with snow on top: eaves for icicles.
		for (int[] c : new int[][]{{-14, 7}, {-10, 7}, {-14, 10}, {-10, 10}}) {
			cmd(s, "fill " + c[0] + " " + Y + " " + c[1] + " " + c[0] + " " + (Y + 2) + " " + c[1] + " oak_log");
		}
		cmd(s, "fill -15 " + (Y + 3) + " 6 -9 " + (Y + 3) + " 11 spruce_planks");
		cmd(s, "fill -15 " + (Y + 4) + " 6 -9 " + (Y + 4) + " 11 snow[layers=2]");

		// Leaves with snow on top (x = -14..-12, z = 13..15).
		cmd(s, "fill -14 " + Y + " 13 -12 " + (Y + 1) + " 15 spruce_leaves[persistent=true]");
		cmd(s, "fill -14 " + (Y + 2) + " 13 -12 " + (Y + 2) + " 15 snow[layers=1]");
		set(s, -11, Y, 14, "oak_leaves[persistent=true]");

		// Frost field in a cold, snow-free biome.
		cmd(s, "fillbiome 16 -64 16 23 -53 23 minecraft:taiga");
		cmd(s, "fill 16 " + Y + " 16 23 " + Y + " 23 short_grass");
		cmd(s, "fill 18 " + Y + " 18 20 " + Y + " 20 air");
		set(s, 21, Y, 17, "fern");
		set(s, 17, Y, 21, "tall_grass[half=lower]");
		set(s, 17, Y + 1, 21, "tall_grass[half=upper]");
	}
}
