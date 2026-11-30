package io.github.w133y.bettersnow.test;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Builds a snowy test scene and takes screenshots from several angles.
 * Screenshots are reviewed by hand; this test only fails if the game crashes.
 */
public class SnowSceneTest implements FabricClientGameTest {
	private static final int Y = -60;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Boolean.getBoolean("bettersnow.demo")) {
			demo(context);
			return;
		}
		if (System.getProperty("bettersnow.pack") != null) {
			packRun(context, System.getProperty("bettersnow.pack"));
			return;
		}
		if (System.getProperty("bettersnow.build") != null) {
			buildRun(context, System.getProperty("bettersnow.build"));
			return;
		}
		if (System.getProperty("bettersnow.map") != null) {
			mapRun(context, System.getProperty("bettersnow.map"));
			return;
		}
		if (System.getProperty("bettersnow.bench") != null) {
			benchRun(context, !"off".equals(System.getProperty("bettersnow.bench")));
			return;
		}
		if (System.getProperty("bettersnow.gif") != null) {
			gifRun(context);
			return;
		}
		if (Boolean.getBoolean("bettersnow.terrain")) {
			terrainOnly(context);
			return;
		}
		context.runOnClient(mc -> {
			TestMc.hideHud(mc);
			mc.options.renderDistance().set(6);
		});
		try (TestSingleplayerContext sp = context.worldBuilder().create()) {
			TestServerContext server = sp.getServer();
			TestMc.waitForChunksRender(sp);
			buildScene(server);
			context.waitTicks(40);
			TestMc.waitForChunksRender(sp);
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
			TestMc.shot(context, "anim_grow_early");
			context.waitTicks(22);
			TestMc.shot(context, "anim_grow_mid");
			context.waitTicks(60);
			TestMc.waitForChunksRender(sp);
			TestMc.shot(context, "anim_grow_done");
			server.runCommand("setblock 1 " + Y + " 20 snow[layers=3]");
			context.waitTicks(12);
			TestMc.shot(context, "anim_layer_mid");
			context.waitTicks(50);
			// The layer gains layers: grows from its old height, no jump.
			server.runCommand("setblock 1 " + Y + " 20 snow[layers=6]");
			context.waitTicks(25);
			TestMc.shot(context, "anim_layer_up_mid");
			context.waitTicks(70);
			server.runCommand("setblock 1 " + Y + " 20 air");
			context.waitTicks(20);
			TestMc.shot(context, "anim_melt_mid");
			context.waitTicks(100);
			// A fence joins the capped one: only the new rail's snow settles in.
			server.runCommand("setblock -1 " + Y + " 20 oak_fence");
			context.waitTicks(30);
			TestMc.shot(context, "anim_fence_join_mid");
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
			TestMc.shot(context, "screen_modmenu");
			// Hovering an option shows its description, PC load and a preview picture.
			hoverOption(context, "fringe");
			context.waitTicks(20);
			TestMc.shot(context, "screen_preview");
			context.setScreen(() -> null);
			if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium")) {
				context.runOnClient(mc -> {
					try {
						TestMc.setScreen(mc, sodiumPage());
					} catch (Exception e) {
						throw new RuntimeException(e);
					}
				});
				context.waitTicks(5);
				TestMc.shot(context, "screen_sodium");
				context.setScreen(() -> null);
			}

			// Virtual snow on plains: colder via the temperature offset, rain falls as snow and settles in patches.
			context.runOnClient(mc -> {
				io.github.w133y.bettersnow.config.BetterSnowConfig cfg = io.github.w133y.bettersnow.config.BetterSnowConfig.get().copy();
				cfg.temperatureOffset = -0.8f;
				cfg.virtualSnow = true;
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
			TestMc.shot(context, "fence_v_grow_a");
			context.waitTicks(25);
			TestMc.shot(context, "fence_v_grow_b");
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

			terrain(context, sp, server);

			// Frost: dawn in a cold (taiga) biome.
			server.runCommand("time set 23500");
			context.waitTicks(20);
			TestMc.waitForChunksRender(sp);
			shoot(context, sp, server, "frost", "19.5 -58.3 13.5 0 32");
		}
	}

	/** Guided tour at watching speed (-Pdemo): the camera flies through the scene while snow grows and melts. */
	private static void demo(ClientGameTestContext context) {
		context.runOnClient(mc -> mc.options.renderDistance().set(6));
		try (TestSingleplayerContext sp = context.worldBuilder().create()) {
			TestServerContext s = sp.getServer();
			TestMc.waitForChunksRender(sp);
			buildScene(s);
			cmd(s, "title @a times 5 90 15");
			context.waitTicks(40);
			TestMc.waitForChunksRender(sp);
			cmd(s, "fillbiome " + (TX - 4) + " -64 " + (TZ - 4) + " " + (TX + 18) + " -40 " + (TZ + 18) + " minecraft:snowy_plains");
			buildTerrain(s, TX, TZ, true);
			context.waitTicks(40);
			TestMc.waitForChunksRender(sp);
			String[] at = {at(TX, 7, 5.5, -6, 0, 35)};

			// 1. Uneven ground in a snowy biome.
			say(s, "Сніг на схилі: бахрома звисає з країв");
			hold(context, s, at[0], 90);
			String hill = at(TX, 7.5, 3.2, 6.5, 90, 28);
			at[0] = fly(context, s, at[0], hill, 70);
			context.waitTicks(30);
			say(s, "Ставлю блок: сніг і бахрома лягають по пікселях");
			set(s, TX + 4, Y + 1, TZ + 8, "cobblestone");
			context.waitTicks(130);
			String field = at(TX, 9.5, 2.4, 2.5, 0, 38);
			at[0] = fly(context, s, at[0], field, 80);
			say(s, "Огорожа серед шарів: сніг у ній на висоті шарів");
			context.waitTicks(30);
			set(s, TX + 11, Y, TZ + 6, "oak_fence");
			context.waitTicks(140);
			say(s, "Під деревом теж лежить сніг (перемикач у налаштуваннях)");
			context.waitTicks(100);

			// 2. Fences on snow.
			at[0] = fly(context, s, at[0], "0.5 -59.0 18.3 0 25", 90);
			say(s, "Ставлю огорожу: сніг наростає по пікселях");
			context.waitTicks(30);
			set(s, 0, Y, 20, "oak_fence");
			context.waitTicks(140);
			say(s, "Друга огорожа: сніг лягає лише на нову перекладину");
			set(s, -1, Y, 20, "oak_fence");
			context.waitTicks(140);

			// 3. Snowfall on plains: piles up in noise patches, lies through the night, melts in the sun.
			context.runOnClient(mc -> {
				io.github.w133y.bettersnow.config.BetterSnowConfig cfg = io.github.w133y.bettersnow.config.BetterSnowConfig.get().copy();
				cfg.temperatureOffset = -0.8f;
				cfg.virtualSnow = true;
				io.github.w133y.bettersnow.config.BetterSnowConfig.set(cfg);
			});
			buildTerrain(s, VX, TZ, false);
			String vclose = at(VX, 10.4, 1.6, 4.0, 40, 30), vwide = at(VX, 7, 5.5, -6, 0, 35);
			at[0] = fly(context, s, at[0], vwide, 100);
			TestMc.waitForChunksRender(sp);
			say(s, "Рівнина без снігу. Починається снігопад");
			cmd(s, "weather rain");
			context.waitTicks(40);
			say(s, "Сніг накопичується латками за шумом");
			ramp(context, 0f, 0.9f, 360, sp, null);
			at[0] = fly(context, s, at[0], vclose, 70);
			say(s, "На огорожі й схилі бахрома звисає з країв");
			context.waitTicks(100);
			say(s, "Ніч: сніг не тане");
			cmd(s, "weather clear");
			cmd(s, "time set 18000");
			context.waitTicks(120);
			say(s, "Вранці сонце топить сніг проталинами");
			cmd(s, "time set 1000");
			ramp(context, 0.9f, 0.3f, 260, sp, null);
			at[0] = fly(context, s, at[0], vwide, 60);
			ramp(context, 0.3f, 0f, 160, sp, null);
			context.waitTicks(40);
			context.runOnClient(mc -> io.github.w133y.bettersnow.config.BetterSnowConfig.set(new io.github.w133y.bettersnow.config.BetterSnowConfig()));
			cmd(s, "time set 6000");

			// 4. Footprints appear under a wolf, then fade.
			at[0] = fly(context, s, at[0], "-8 -57.5 -10 -60 35", 80);
			say(s, "Сліди вовка: з'являються під лапами");
			cmd(s, "summon wolf -6 " + Y + " -4 {Silent:1b}");
			context.waitTicks(10);
			for (int i = 0; i <= 64; i++) {
				double x = -8 + i * 0.25;
				cmd(s, "tp @e[type=wolf] " + (x + 1.5) + " " + Y + " -4 -90 0");
				cmd(s, "tp @p " + (x - 2) + " -57.5 -10 -60 35");
				context.waitTick();
			}
			cmd(s, "kill @e[type=wolf]");
			at[0] = fly(context, s, "14 -57.5 -10 -60 35", "0 -56.5 -11 0 45", 60);
			context.waitTicks(40);
			say(s, "Старі сліди поступово блякнуть");
			context.runOnClient(mc -> io.github.w133y.bettersnow.decor.Footprints.ageForTesting(20 * 150 - 20 * 12));
			context.waitTicks(260);
			say(s, "Кінець демо");
			context.waitTicks(80);
		}
	}

	/**
	 * Snow on a real build (-Pmap=<world folder>): the save is copied into the test run, opened,
	 * and the house is shot bare, under virtual snowfall and in a snowy biome.
	 */
	private static void mapRun(ClientGameTestContext context, String source) {
		context.runOnClient(mc -> {
			TestMc.hideHud(mc);
			mc.options.renderDistance().set(6);
		});
		java.nio.file.Path from = java.nio.file.Path.of(source);
		java.nio.file.Path save = context.computeOnClient(mc -> mc.gameDirectory.toPath().resolve("saves").resolve(from.getFileName().toString()));
		try {
			copyTree(from, save);
			java.nio.file.Files.deleteIfExists(save.resolve("session.lock"));
		} catch (java.io.IOException e) {
			throw new AssertionError("could not copy the map", e);
		}
		try (TestSingleplayerContext sp = new net.fabricmc.fabric.impl.client.gametest.world.TestWorldSaveImpl(context, save).open()) {
			TestServerContext s = sp.getServer();
			cmd(s, "gamemode spectator @a");
			cmd(s, "time set 6000");
			cmd(s, "weather clear");
			// Gridspire Manor stands at x 574..590, y 69..87, z -173..-154; the porch is on its south side.
			int[] manor = {574, 69, -173, 590, 87, -154};
			snowPhases(context, sp, s, manor, manor, "m_", new String[][]{{"porch", "584 71.5 -149 160 20"}});
		}
	}

	/**
	 * Snow on a build from a Litematica schematic (-Pschematic=<file.litematic>): pasted into a flat
	 * test world, then shot like a map (see {@link #snowPhases}).
	 */
	private static void buildRun(ClientGameTestContext context, String file) {
		context.runOnClient(mc -> {
			TestMc.hideHud(mc);
			mc.options.renderDistance().set(6);
		});
		try (TestSingleplayerContext sp = context.worldBuilder().create()) {
			TestServerContext s = sp.getServer();
			settle(context, sp);
			cmd(s, "gamemode spectator @a");
			cmd(s, "time set 6000");
			cmd(s, "weather clear");
			int[] pasted;
			try {
				pasted = s.computeOnServer(server -> pasteLitematic(server.overworld(), java.nio.file.Path.of(file), new net.minecraft.core.BlockPos(0, Y - 1, 0)));
			} catch (java.io.IOException e) {
				throw new AssertionError("could not read " + file, e);
			}
			int[] box = pasted;
			int[] core = s.computeOnServer(server -> coreBox(server.overworld(), box));
			System.out.println("[bettersnow-test] build box " + java.util.Arrays.toString(box) + " house " + java.util.Arrays.toString(core));
			snowPhases(context, sp, s, box, core, "b_", null);
		}
	}

	/**
	 * Places every region of a Litematica schematic with its minimum corner at {@code at};
	 * returns the build's bounds {x1, y1, z1, x2, y2, z2}. Block entities are left out.
	 */
	private static int[] pasteLitematic(net.minecraft.server.level.ServerLevel level, java.nio.file.Path file, net.minecraft.core.BlockPos at) throws java.io.IOException {
		net.minecraft.nbt.CompoundTag root = net.minecraft.nbt.NbtIo.readCompressed(file, net.minecraft.nbt.NbtAccounter.unlimitedHeap());
		net.minecraft.nbt.CompoundTag regions = root.getCompoundOrEmpty("Regions");
		// The schematic's own minimum corner over all regions, so the paste starts at `at`.
		int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
		for (String name : regions.keySet()) {
			net.minecraft.nbt.CompoundTag r = regions.getCompoundOrEmpty(name);
			int[] p = vec(r.getCompoundOrEmpty("Position")), sz = vec(r.getCompoundOrEmpty("Size"));
			minX = Math.min(minX, p[0] + Math.min(0, sz[0] + 1));
			minY = Math.min(minY, p[1] + Math.min(0, sz[1] + 1));
			minZ = Math.min(minZ, p[2] + Math.min(0, sz[2] + 1));
		}
		int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
		net.minecraft.core.BlockPos.MutableBlockPos m = new net.minecraft.core.BlockPos.MutableBlockPos();
		for (String name : regions.keySet()) {
			net.minecraft.nbt.CompoundTag r = regions.getCompoundOrEmpty(name);
			int[] p = vec(r.getCompoundOrEmpty("Position")), sz = vec(r.getCompoundOrEmpty("Size"));
			int sx = Math.abs(sz[0]), sy = Math.abs(sz[1]), szz = Math.abs(sz[2]);
			int ox = p[0] + Math.min(0, sz[0] + 1) - minX, oy = p[1] + Math.min(0, sz[1] + 1) - minY, oz = p[2] + Math.min(0, sz[2] + 1) - minZ;
			net.minecraft.nbt.ListTag pal = r.getListOrEmpty("BlockStatePalette");
			net.minecraft.world.level.block.state.BlockState[] states = new net.minecraft.world.level.block.state.BlockState[pal.size()];
			for (int i = 0; i < states.length; i++) {
				states[i] = readState(pal.getCompoundOrEmpty(i));
			}
			long[] data = r.getLongArray("BlockStates").orElse(new long[0]);
			int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, states.length - 1)));
			long mask = (1L << bits) - 1;
			for (int y = 0; y < sy; y++) {
				for (int z = 0; z < szz; z++) {
					for (int x = 0; x < sx; x++) {
						long index = ((long) y * szz + z) * sx + x;
						long start = index * bits;
						int a = (int) (start >> 6), b = (int) ((start + bits - 1) >> 6), off = (int) (start & 63);
						long v = a == b ? data[a] >>> off & mask : (data[a] >>> off | data[b] << (64 - off)) & mask;
						net.minecraft.world.level.block.state.BlockState st = states[(int) v];
						if (st.isAir()) {
							continue;
						}
						m.set(at.getX() + ox + x, at.getY() + oy + y, at.getZ() + oz + z);
						level.setBlock(m, st, net.minecraft.world.level.block.Block.UPDATE_CLIENTS | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
						box[0] = Math.min(box[0], m.getX());
						box[1] = Math.min(box[1], m.getY());
						box[2] = Math.min(box[2], m.getZ());
						box[3] = Math.max(box[3], m.getX());
						box[4] = Math.max(box[4], m.getY());
						box[5] = Math.max(box[5], m.getZ());
					}
				}
			}
		}
		return box;
	}

	/** Bounds of the part of a build standing more than 6 blocks above its lowest block (the house, not its garden). */
	private static int[] coreBox(net.minecraft.server.level.ServerLevel level, int[] box) {
		int[] core = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
		for (int x = box[0]; x <= box[3]; x++) {
			for (int z = box[2]; z <= box[5]; z++) {
				int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
				if (top > box[1] + 6) {
					core[0] = Math.min(core[0], x);
					core[2] = Math.min(core[2], z);
					core[3] = Math.max(core[3], x);
					core[5] = Math.max(core[5], z);
					core[4] = Math.max(core[4], top);
				}
			}
		}
		if (core[0] == Integer.MAX_VALUE) {
			return box;
		}
		core[1] = box[1];
		return core;
	}

	/** A block state from a schematic palette entry ({Name, Properties}); unknown blocks become air. */
	@SuppressWarnings({"unchecked", "rawtypes"})
	private static net.minecraft.world.level.block.state.BlockState readState(net.minecraft.nbt.CompoundTag tag) {
		var id = net.minecraft.resources.Identifier.tryParse(tag.getStringOr("Name", "minecraft:air"));
		net.minecraft.world.level.block.Block block = id == null ? null : net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(id);
		if (block == null) {
			return net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
		}
		net.minecraft.world.level.block.state.BlockState st = block.defaultBlockState();
		net.minecraft.nbt.CompoundTag props = tag.getCompoundOrEmpty("Properties");
		for (String key : props.keySet()) {
			net.minecraft.world.level.block.state.properties.Property p = block.getStateDefinition().getProperty(key);
			if (p != null) {
				java.util.Optional v = p.getValue(props.getStringOr(key, ""));
				if (v.isPresent()) {
					st = st.setValue(p, (Comparable) v.get());
				}
			}
		}
		return st;
	}

	private static int[] vec(net.minecraft.nbt.CompoundTag t) {
		return new int[]{t.getIntOr("x", 0), t.getIntOr("y", 0), t.getIntOr("z", 0)};
	}

	/**
	 * The four looks at a build: bare, under virtual snowfall, in a snowy biome, and in winter
	 * with real snow layers. Camera positions come from the build's bounds; {@code extra} adds
	 * hand-placed views ({name, "x y z yaw pitch"}).
	 */
	private static void snowPhases(ClientGameTestContext context, TestSingleplayerContext sp, TestServerContext s, int[] box, int[] core, String prefix,
			String[][] extra) {
		// Views look at the house itself (core); the snowy area covers the whole build (box).
		double cx = (core[0] + core[3] + 1) / 2.0, cz = (core[2] + core[5] + 1) / 2.0;
		int w = core[3] - core[0] + 1, d = core[5] - core[2] + 1, h = core[4] - core[1] + 1;
		double r = Math.max(Math.max(w, d), 12);
		double eye = core[1] + h * 0.45 + 2;
		java.util.List<String[]> views = new java.util.ArrayList<>(java.util.List.of(
			new String[]{"south", cx + " " + eye + " " + (core[5] + 1 + r * 0.8) + " 180 14"},
			new String[]{"corner", (core[3] + 1 + r * 0.55) + " " + (core[4] + r * 0.3) + " " + (core[5] + 1 + r * 0.55) + " 135 30"},
			new String[]{"roof", cx + " " + (core[4] + 6) + " " + (core[5] + 3) + " 180 50"},
			new String[]{"west", (core[0] - r * 0.8) + " " + eye + " " + cz + " -90 14"},
			new String[]{"north", cx + " " + eye + " " + (core[2] - r * 0.8) + " 0 14"},
			new String[]{"top", ((box[0] + box[3] + 1) / 2.0) + " " + (core[4] + Math.max(box[3] - box[0], box[5] - box[2]) * 0.55) + " " + ((box[2] + box[5] + 1) / 2.0) + " 180 90"}));
		if (extra != null) {
			views.addAll(java.util.List.of(extra));
		}
		cmd(s, "tp @p " + views.get(1)[1]);
		context.waitTicks(100);
		settle(context, sp);
		for (String[] v : views) {
			shootMap(context, sp, s, prefix + "bare_" + v[0], v[1]);
		}

		// Virtual snowfall.
		context.runOnClient(mc -> {
			io.github.w133y.bettersnow.config.BetterSnowConfig cfg = io.github.w133y.bettersnow.config.BetterSnowConfig.get().copy();
			cfg.temperatureOffset = -0.8f;
				cfg.virtualSnow = true;
			io.github.w133y.bettersnow.config.BetterSnowConfig.set(cfg);
		});
		cmd(s, "tp @p " + views.get(1)[1]);
		cmd(s, "weather rain");
		ramp(context, 0f, 0.45f, 120, sp, prefix + "virtual_grow");
		context.waitTicks(20);
		TestMc.shot(context, prefix + "virtual_45");
		ramp(context, 0.45f, 1f, 120, sp, null);
		// A clear night: the snow stays and is baked back into the chunk mesh.
		cmd(s, "weather clear");
		cmd(s, "time set 18000");
		context.waitTicks(80);
		cmd(s, "time set 6000");
		context.waitTicks(5);
		for (String[] v : views) {
			shootMap(context, sp, s, prefix + "virtual_" + v[0], v[1]);
		}
		context.runOnClient(mc -> {
			io.github.w133y.bettersnow.config.BetterSnowConfig.set(new io.github.w133y.bettersnow.config.BetterSnowConfig());
			io.github.w133y.bettersnow.virtual.VirtualSnow.setForTesting(mc.level, 0f);
		});
		context.waitTicks(60);

		// Natural snow: the grounds become a snowy biome.
		int margin = 32, y0 = Math.max(-64, box[1] - 12), y1 = box[4] + 16;
		for (int x = box[0] - margin; x <= box[3] + margin; x += 16) {
			for (int z = box[2] - margin; z <= box[5] + margin; z += 16) {
				for (int y = y0; y <= y1; y += 64) {
					cmd(s, "fillbiome " + x + " " + y + " " + z + " " + (x + 15) + " " + Math.min(y1, y + 63) + " " + (z + 15) + " minecraft:snowy_taiga");
				}
			}
		}
		context.waitTicks(80);
		settle(context, sp);
		for (String[] v : views) {
			shootMap(context, sp, s, prefix + "snowy_" + v[0], v[1]);
		}

		// Winter: real snow layers (1-3, from noise) on every open surface around the build.
		int x0 = box[0] - margin + 4, x1 = box[3] + margin - 4, z0 = box[2] - margin + 4, z1 = box[5] + margin - 4;
		s.runOnServer(server -> {
			net.minecraft.server.level.ServerLevel lv = server.overworld();
			net.minecraft.world.level.block.state.BlockState snow = net.minecraft.world.level.block.Blocks.SNOW.defaultBlockState();
			for (int x = x0; x <= x1; x++) {
				for (int z = z0; z <= z1; z++) {
					net.minecraft.core.BlockPos top = lv.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, new net.minecraft.core.BlockPos(x, 0, z));
					if (!lv.getBlockState(top).isAir() || !snow.canSurvive(lv, top)) {
						continue;
					}
					int layers = 1 + (int) (2.99 * io.github.w133y.bettersnow.core.Noise.value2(x / 5f, z / 5f, 7));
					lv.setBlock(top, snow.setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, layers), 2);
				}
			}
		});
		context.waitTicks(80);
		settle(context, sp);
		for (String[] v : views) {
			shootMap(context, sp, s, prefix + "winter_" + v[0], v[1]);
		}
	}

	/** Waits for chunks to render, but a real map may still be generating far chunks: then just go on. */
	private static void settle(ClientGameTestContext context, TestSingleplayerContext sp) {
		try {
			TestMc.waitForChunksRender(sp);
		} catch (AssertionError e) {
			context.waitTicks(20);
		}
	}

	private static void shootMap(ClientGameTestContext context, TestSingleplayerContext sp, TestServerContext server, String name, String tp) {
		server.runCommand("tp @p " + tp);
		context.waitTicks(30);
		settle(context, sp);
		context.waitTicks(5);
		TestMc.shot(context, name);
	}

	private static void copyTree(java.nio.file.Path from, java.nio.file.Path to) throws java.io.IOException {
		try (var paths = java.nio.file.Files.walk(from)) {
			for (java.nio.file.Path p : (Iterable<java.nio.file.Path>) paths::iterator) {
				java.nio.file.Path target = to.resolve(from.relativize(p).toString());
				if (java.nio.file.Files.isDirectory(p)) {
					java.nio.file.Files.createDirectories(target);
				} else {
					java.nio.file.Files.copy(p, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
				}
			}
		}
	}

	/**
	 * The terrain run under a resource pack (-Ppack=<pack folder>), e.g. a 32 px snow texture:
	 * the snow grid and every generated snow texture must follow the pack.
	 */
	private static void packRun(ClientGameTestContext context, String folder) {
		java.nio.file.Path from = java.nio.file.Path.of(folder);
		String name = from.getFileName().toString();
		java.nio.file.Path to = context.computeOnClient(mc -> mc.gameDirectory.toPath().resolve("resourcepacks").resolve(name));
		try {
			copyTree(from, to);
		} catch (java.io.IOException e) {
			throw new AssertionError("could not copy the pack", e);
		}
		java.util.concurrent.CompletableFuture<?> reload = context.computeOnClient(mc -> {
			var repo = mc.getResourcePackRepository();
			repo.reload();
			java.util.List<String> selected = new java.util.ArrayList<>(repo.getSelectedIds());
			selected.add("file/" + name);
			repo.setSelected(selected);
			mc.options.updateResourcePacks(repo);
			return mc.reloadResourcePacks();
		});
		context.waitFor(mc -> reload.isDone(), 20 * 120);
		context.waitTicks(20);
		int[] seen = context.computeOnClient(mc -> new int[]{io.github.w133y.bettersnow.snow.TopProfile.N,
			io.github.w133y.bettersnow.snow.SnowSprites.fringe[0].sprite().contents().width(),
			io.github.w133y.bettersnow.snow.SnowSprites.snow.sprite().contents().width()});
		System.out.println("[bettersnow-test] pack " + name + ": grid " + seen[0] + ", fringe " + seen[1] + " px, snow " + seen[2] + " px");
		if (seen[0] != seen[2] || seen[1] != seen[2]) {
			throw new AssertionError("snow grid/textures do not follow the pack: " + java.util.Arrays.toString(seen));
		}
		terrainOnly(context);
	}

	/** Puts the mouse over the settings row of an option (by its translated name). */
	private static void hoverOption(ClientGameTestContext context, String key) {
		double[] at = context.computeOnClient(mc -> {
			String name = net.minecraft.client.resources.language.I18n.get("bettersnow.option." + key);
			net.minecraft.client.gui.components.AbstractWidget w = findWidget(TestMc.screen(mc), name);
			if (w == null) {
				throw new AssertionError("no settings row for " + name);
			}
			double scale = mc.getWindow().getGuiScale();
			return new double[]{(w.getX() + w.getWidth() / 2.0) * scale, (w.getY() + w.getHeight() / 2.0) * scale};
		});
		context.getInput().setCursorPos(at[0], at[1]);
	}

	private static net.minecraft.client.gui.components.AbstractWidget findWidget(net.minecraft.client.gui.components.events.ContainerEventHandler c, String name) {
		for (net.minecraft.client.gui.components.events.GuiEventListener l : c.children()) {
			if (l instanceof net.minecraft.client.gui.components.AbstractWidget w && w.getMessage().getString().startsWith(name)) {
				return w;
			}
			if (l instanceof net.minecraft.client.gui.components.events.ContainerEventHandler inner) {
				net.minecraft.client.gui.components.AbstractWidget w = findWidget(inner, name);
				if (w != null) {
					return w;
				}
			}
		}
		return null;
	}

	// --- performance bench (-Pbench=on|off, with -Pprofile) ---------------------------------

	/**
	 * Plays a typical session in a generated world (render distance 12) and reports, per phase,
	 * how long each client tick + frame took and how much re-meshing the mod asked for. With
	 * "off" every Better Snow feature is disabled, which gives the baseline to compare with.
	 */
	private static void benchRun(ClientGameTestContext context, boolean on) {
		java.util.List<Long> loops = new java.util.ArrayList<>();
		long[] last = {0};
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			long now = System.nanoTime();
			if (last[0] != 0) {
				loops.add(now - last[0]);
			}
			last[0] = now;
		});
		context.runOnClient(mc -> {
			TestMc.hideHud(mc);
			mc.options.renderDistance().set(12);
			io.github.w133y.bettersnow.config.BetterSnowConfig cfg = io.github.w133y.bettersnow.config.BetterSnowConfig.get().copy();
			if (on) {
				// The settings the slowdown was reported with: virtual snow everywhere.
				cfg.virtualSnow = true;
				cfg.temperatureOffset = -2f;
			} else {
				cfg.caps = cfg.fringe = cfg.phantomSnow = cfg.capGaps = cfg.whiteLeaves = false;
				cfg.snowUnderTrees = cfg.footprints = cfg.animations = cfg.frost = cfg.icicles = cfg.virtualSnow = false;
			}
			io.github.w133y.bettersnow.config.BetterSnowConfig.set(cfg);
		});
		try (TestSingleplayerContext sp = context.worldBuilder().adjustSettings(ui -> {
			var presets = ui.getSettings().worldgenLoadContext().lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET);
			ui.setWorldType(new net.minecraft.client.gui.screens.worldselection.WorldCreationUiState.WorldTypeEntry(
				presets.getOrThrow(net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL)));
			ui.setSeed(GIF_SEED);
			ui.setGenerateStructures(true);
		}).create()) {
			TestServerContext s = sp.getServer();
			cmd(s, "gamemode spectator @a");
			cmd(s, "time set 2500");
			cmd(s, "weather clear");
			int[] v = s.computeOnServer(server -> village(server, net.minecraft.world.level.levelgen.structure.BuiltinStructures.VILLAGE_PLAINS));
			double y = v[1] + 18;
			arrive(context, sp, s, look(v[0], y, v[2], v[0] + 40, v[1], v[2]));
			benchPhase(context, loops, "idle", 200, null);
			benchPhase(context, loops, "fly", 400, i -> cmd(s, "tp @p " + look(v[0] + i * 0.6, y, v[2], v[0] + i * 0.6 + 40, v[1], v[2])));
			benchPhase(context, loops, "settle after fly", 200, null);
			cmd(s, "weather rain");
			benchPhase(context, loops, "snowfall", 600, null);
			cmd(s, "weather thunder");
			benchPhase(context, loops, "thunder", 200, null);
			cmd(s, "weather clear");
			benchPhase(context, loops, "clearing", 300, null);
			cmd(s, "time set 12000");
			benchPhase(context, loops, "dusk", 240, i -> cmd(s, "time add 25"));
			cmd(s, "time set 23000");
			benchPhase(context, loops, "dawn", 160, i -> cmd(s, "time add 25"));
		}
	}

	private static void benchPhase(ClientGameTestContext context, java.util.List<Long> loops, String name, int ticks,
			java.util.function.IntConsumer perTick) {
		context.runOnClient(mc -> {
			loops.clear();
			io.github.w133y.bettersnow.Profiling.reset();
		});
		// Wall-clock marks to split the JFR samples by phase.
		System.out.println("[bettersnow-bench] begin " + name + " " + java.time.LocalTime.now());
		for (int i = 0; i < ticks; i++) {
			if (perTick != null) {
				perTick.accept(i);
			}
			context.waitTick();
		}
		context.runOnClient(mc -> {
			long[] t = loops.stream().mapToLong(Long::longValue).sorted().toArray();
			double avg = java.util.Arrays.stream(t).average().orElse(0) / 1e6;
			double p99 = t.length == 0 ? 0 : t[Math.min(t.length - 1, (int) (t.length * 0.99))] / 1e6;
			double max = t.length == 0 ? 0 : t[t.length - 1] / 1e6;
			System.out.println("[bettersnow-bench] end " + name + " " + java.time.LocalTime.now());
			System.out.printf("[bettersnow-bench] %-16s loop avg %6.2f ms, p99 %7.2f ms, max %7.2f ms | %s%n",
				name, avg, p99, max, io.github.w133y.bettersnow.Profiling.report());
		});
	}

	// --- frame sequences for the mod page (-Pgif) ------------------------------------------

	private static final String GIF_SEED = "1209";

	/**
	 * Frame sequences for the mod page (-Pgif, best with -PwithIris=<shader pack>): a normal world,
	 * a plains village under virtual snowfall, a snowy village from all sides and snow settling on
	 * freshly placed blocks. Frames are gif_<scene>_NNN.png; tools/make_gifs.py makes the GIFs.
	 */
	private static void gifRun(ClientGameTestContext context) {
		context.runOnClient(mc -> {
			TestMc.hideHud(mc);
			mc.options.renderDistance().set(8);
		});
		try (TestSingleplayerContext sp = context.worldBuilder().adjustSettings(ui -> {
			var presets = ui.getSettings().worldgenLoadContext().lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET);
			ui.setWorldType(new net.minecraft.client.gui.screens.worldselection.WorldCreationUiState.WorldTypeEntry(
				presets.getOrThrow(net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL)));
			ui.setSeed(GIF_SEED);
			ui.setGenerateStructures(true);
		}).create()) {
			TestServerContext s = sp.getServer();
			cmd(s, "gamemode spectator @a");
			// No random ticks: vanilla would melt the snow layers next to the lantern mid-shot.
			cmd(s, "gamerule random_tick_speed 0");
			cmd(s, "time set 2500");
			cmd(s, "weather clear");
			int[] plains = s.computeOnServer(server -> village(server, net.minecraft.world.level.levelgen.structure.BuiltinStructures.VILLAGE_PLAINS));
			int[] snowy = s.computeOnServer(server -> village(server, net.minecraft.world.level.levelgen.structure.BuiltinStructures.VILLAGE_SNOWY));
			System.out.println("[bettersnow-test] gif villages: plains " + java.util.Arrays.toString(plains) + ", snowy " + java.util.Arrays.toString(snowy));
			// -Pgif=true shoots every scene, -Pgif=winter,settle only those.
			String only = System.getProperty("bettersnow.gif");
			java.util.function.Predicate<String> want = n -> only.equals("true") || java.util.List.of(only.split(",")).contains(n);
			if (want.test("winter")) gifWinter(context, sp, s, snowy);
			if (want.test("settle")) gifSettle(context, sp, s, snowy);
			if (want.test("snowfall")) gifSnowfall(context, sp, s, plains);
		}
	}

	/** The nearest village of a kind: {x, ground y, z} of its centre. */
	private static int[] village(net.minecraft.server.MinecraftServer server,
			net.minecraft.resources.ResourceKey<net.minecraft.world.level.levelgen.structure.Structure> kind) {
		net.minecraft.server.level.ServerLevel level = server.overworld();
		var structures = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
		var found = level.getChunkSource().getGenerator().findNearestMapStructure(level,
			net.minecraft.core.HolderSet.direct(structures.getOrThrow(kind)), net.minecraft.core.BlockPos.ZERO, 100, false);
		if (found == null) {
			throw new AssertionError("no " + kind.identifier() + " near spawn for seed " + GIF_SEED);
		}
		net.minecraft.core.BlockPos p = found.getFirst();
		return new int[]{p.getX(), height(level, net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p.getX(), p.getZ()), p.getZ()};
	}

	/** Height of a column, generating its chunk first (an ungenerated column would read as the world bottom). */
	private static int height(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.levelgen.Heightmap.Types type, int x, int z) {
		level.getChunk(x >> 4, z >> 4);
		return level.getHeight(type, x, z);
	}

	/** A "x y z yaw pitch" pose at (px, py, pz) looking at (tx, ty, tz). */
	private static String look(double px, double py, double pz, double tx, double ty, double tz) {
		double dx = tx - px, dy = ty - py, dz = tz - pz;
		double yaw = Math.toDegrees(Math.atan2(-dx, dz)), pitch = Math.toDegrees(Math.atan2(-dy, Math.sqrt(dx * dx + dz * dz)));
		return px + " " + py + " " + pz + " " + yaw + " " + pitch;
	}

	/** Teleports and waits until the chunks around are generated and drawn. */
	private static void arrive(ClientGameTestContext context, TestSingleplayerContext sp, TestServerContext s, String pose) {
		cmd(s, "tp @p " + pose);
		// The world generates while ticks run; then one wait for the chunks to be drawn (in a normal
		// world some far chunk is always missing, so that wait may end on its timeout: never loop it).
		context.waitTicks(200);
		settle(context, sp);
		context.waitTicks(20);
	}

	private static void frame(ClientGameTestContext context, String scene, int i) {
		TestMc.shot(context, String.format("gif_%s_%03d", scene, i));
	}

	/** A snowy village from every side: the camera circles it once. */
	private static void gifWinter(ClientGameTestContext context, TestSingleplayerContext sp, TestServerContext s, int[] v) {
		double r = 30, h = 17;
		arrive(context, sp, s, look(v[0], v[1] + h, v[2] + r, v[0], v[1], v[2]));
		for (int i = 0; i < 72; i++) {
			double a = Math.toRadians(i * 5);
			cmd(s, "tp @p " + look(v[0] + Math.sin(a) * r, v[1] + h, v[2] + Math.cos(a) * r, v[0], v[1] + 2, v[2]));
			context.waitTicks(2);
			frame(context, "winter", i);
		}
	}

	/**
	 * Snow settling on freshly placed blocks in a snowy place: a fence, a lantern on a post,
	 * stairs and a barrel, each one gaining its cap and fringe pixel by pixel.
	 */
	private static void gifSettle(ClientGameTestContext context, TestSingleplayerContext sp, TestServerContext s, int[] v) {
		int[] spot = s.computeOnServer(server -> flatSpot(server.overworld(), v[0], v[2]));
		int x = spot[0], y = spot[1], z = spot[2];
		System.out.println("[bettersnow-test] gif settle spot " + java.util.Arrays.toString(spot));
		// A dark lean-to behind the scene: contrast for the white caps, and its roof edge carries
		// a fringe and icicles. Built before the camera arrives, so its snow has long settled.
		cmd(s, "fill " + x + " " + y + " " + z + " " + (x + 6) + " " + (y + 2) + " " + z + " spruce_planks");
		cmd(s, "fill " + x + " " + y + " " + (z + 1) + " " + x + " " + (y + 2) + " " + (z + 1) + " spruce_log");
		cmd(s, "fill " + (x + 6) + " " + y + " " + (z + 1) + " " + (x + 6) + " " + (y + 2) + " " + (z + 1) + " spruce_log");
		cmd(s, "fill " + x + " " + (y + 3) + " " + z + " " + (x + 6) + " " + (y + 3) + " " + (z + 1) + " spruce_planks");
		arrive(context, sp, s, look(x + 3.5, y + 2.3, z + 8.6, x + 3.5, y + 0.8, z + 2.8));
		String[][] steps = {
			{"2 0 3", "oak_fence"}, {"3 0 3", "oak_fence"}, {"4 0 3", "oak_fence"}, {"3 1 3", "lantern"},
			{"1 0 3", "spruce_stairs[facing=east]"}, {"5 0 3", "barrel[facing=up]"}, {"0 0 3", "spruce_slab"}, {"6 0 3", "spruce_trapdoor[half=bottom]"},
		};
		int f = 0;
		for (int i = 0; i < 6; i++) {
			context.waitTicks(2);
			frame(context, "settle", f++);
		}
		for (String[] step : steps) {
			String[] o = step[0].split(" ");
			set(s, x + Integer.parseInt(o[0]), y + Integer.parseInt(o[1]), z + Integer.parseInt(o[2]), step[1]);
			for (int i = 0; i < 4; i++) {
				context.waitTicks(2);
				frame(context, "settle", f++);
			}
		}
		for (int i = 0; i < 44; i++) {
			context.waitTicks(2);
			frame(context, "settle", f++);
		}
		// What each placed block ended up with (snow flags, parts an animation still hides, light).
		for (String[] step : steps) {
			String[] o = step[0].split(" ");
			net.minecraft.core.BlockPos bp = new net.minecraft.core.BlockPos(x + Integer.parseInt(o[0]), y + Integer.parseInt(o[1]), z + Integer.parseInt(o[2]));
			context.runOnClient(mc -> System.out.println("[bettersnow-test] settle " + step[1] + " flags "
				+ io.github.w133y.bettersnow.snow.SnowyModel.computeFlags(mc.level, bp, mc.level.getBlockState(bp))
				+ " hidden " + io.github.w133y.bettersnow.anim.SnowAnimations.hiddenMask(bp)
				+ " light " + mc.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, bp.above())));
		}
	}

	/**
	 * A flat 7x6 patch of snow-covered ground near (cx, cz), away from buildings, with open view
	 * from the south (where the camera stands): {x, y, z}, y = the snow level.
	 */
	private static int[] flatSpot(net.minecraft.server.level.ServerLevel level, int cx, int cz) {
		var type = net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING;
		for (int r = 16; r <= 96; r += 2) {
			for (int deg = 0; deg < 360; deg += 15) {
				int x0 = cx + (int) Math.round(Math.cos(Math.toRadians(deg)) * r), z0 = cz + (int) Math.round(Math.sin(Math.toRadians(deg)) * r);
				int y0 = height(level, type, x0, z0);
				boolean ok = true;
				for (int dx = 0; dx <= 6 && ok; dx++) {
					for (int dz = 0; dz <= 5 && ok; dz++) {
						int y = height(level, type, x0 + dx, z0 + dz);
						net.minecraft.core.BlockPos ground = new net.minecraft.core.BlockPos(x0 + dx, y - 1, z0 + dz);
						net.minecraft.world.level.block.state.BlockState top = level.getBlockState(ground.above());
						ok = y == y0 && level.getFluidState(ground).isEmpty() && level.getBlockState(ground).isSolidRender()
							&& (top.isAir() || top.is(net.minecraft.world.level.block.Blocks.SNOW));
					}
				}
				// Nothing tall between the patch and the camera.
				for (int dx = 1; dx <= 6 && ok; dx++) {
					for (int dz = 6; dz <= 9 && ok; dz++) {
						ok = height(level, type, x0 + dx, z0 + dz) <= y0 + 1;
					}
				}
				if (ok) {
					return new int[]{x0, y0, z0};
				}
			}
		}
		throw new AssertionError("no flat snowy spot near the snowy village");
	}

	/**
	 * Virtual snowfall over a plains village: snow settles in patches that spread and join, then
	 * the sun melts it back to green. Frames are 8 ticks apart so the live layer is exact in each.
	 */
	private static void gifSnowfall(ClientGameTestContext context, TestSingleplayerContext sp, TestServerContext s, int[] v) {
		arrive(context, sp, s, s.computeOnServer(server -> clearView(server.overworld(), v, 24, 13)));
		context.runOnClient(mc -> {
			io.github.w133y.bettersnow.config.BetterSnowConfig cfg = io.github.w133y.bettersnow.config.BetterSnowConfig.get().copy();
			cfg.virtualSnow = true;
			cfg.temperatureOffset = -0.8f;
			io.github.w133y.bettersnow.config.BetterSnowConfig.set(cfg);
		});
		context.waitTicks(20);
		cmd(s, "weather rain");
		context.waitTicks(60);
		int f = 0;
		for (int i = 0; i < 6; i++) {
			context.waitTicks(8);
			frame(context, "snowfall", f++);
		}
		for (int i = 1; i <= 64; i++) {
			virtualLevel(context, i / 64f);
			context.waitTicks(8);
			frame(context, "snowfall", f++);
		}
		cmd(s, "weather clear");
		for (int i = 0; i < 10; i++) {
			context.waitTicks(8);
			frame(context, "snowfall", f++);
		}
		for (int i = 1; i <= 40; i++) {
			virtualLevel(context, 1f - i / 40f);
			context.waitTicks(8);
			frame(context, "snowfall", f++);
		}
	}

	/**
	 * A pose r blocks from the village centre, h above it, looking at it from the side with the
	 * clearest view (fewest trees or houses in the way of rays to points around the centre).
	 */
	private static String clearView(net.minecraft.server.level.ServerLevel level, int[] v, double r, double h) {
		String best = null;
		int bestHits = Integer.MAX_VALUE;
		for (int deg = 0; deg < 360; deg += 30) {
			double a = Math.toRadians(deg);
			double px = v[0] + Math.sin(a) * r, py = v[1] + h, pz = v[2] + Math.cos(a) * r;
			level.getChunk((int) Math.floor(px) >> 4, (int) Math.floor(pz) >> 4);
			if (!level.getBlockState(net.minecraft.core.BlockPos.containing(px, py, pz)).isAir()) {
				continue;
			}
			int hits = 0;
			for (int tx = -6; tx <= 6; tx += 6) {
				for (int tz = -6; tz <= 6; tz += 6) {
					var hit = level.clip(new net.minecraft.world.level.ClipContext(new net.minecraft.world.phys.Vec3(px, py, pz),
						new net.minecraft.world.phys.Vec3(v[0] + tx, v[1] + 1, v[2] + tz), net.minecraft.world.level.ClipContext.Block.VISUAL,
						net.minecraft.world.level.ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty()));
					// A hit close to the target is the ground there, not something in the way.
					if (hit.getType() != net.minecraft.world.phys.HitResult.Type.MISS
						&& hit.getLocation().distanceTo(new net.minecraft.world.phys.Vec3(v[0] + tx, v[1] + 1, v[2] + tz)) > 4) {
						hits++;
					}
				}
			}
			if (hits < bestHits) {
				bestHits = hits;
				best = look(px, py, pz, v[0], v[1], v[2]);
			}
		}
		System.out.println("[bettersnow-test] gif view " + best + " (" + bestHits + " of 9 rays blocked)");
		return best;
	}

	/** Only the terrain part of the run (-Pterrain), for quicker checks. */
	private static void terrainOnly(ClientGameTestContext context) {
		context.runOnClient(mc -> {
			TestMc.hideHud(mc);
			mc.options.renderDistance().set(6);
		});
		try (TestSingleplayerContext sp = context.worldBuilder().create()) {
			TestServerContext s = sp.getServer();
			TestMc.waitForChunksRender(sp);
			cmd(s, "time set 6000");
			cmd(s, "weather clear");
			cmd(s, "gamemode spectator @a");
			terrain(context, sp, s);
		}
	}

	private static final int TX = 30, TZ = -6, VX = 60;

	/**
	 * Uneven ground: a stepped hill with a slab and stairs, a field of snow layers of three
	 * heights with a fence across it and plants in it, a wall and a small tree. Built once in a
	 * snowy biome (real snow, animations of every kind) and once in plains (virtual snowfall).
	 */
	private static void buildTerrain(TestServerContext s, int ox, int oz, boolean layers) {
		cmd(s, "fill " + (ox - 2) + " " + Y + " " + (oz - 2) + " " + (ox + 16) + " " + (Y + 8) + " " + (oz + 15) + " air");
		cmd(s, "fill " + ox + " " + Y + " " + oz + " " + (ox + 4) + " " + Y + " " + (oz + 12) + " grass_block");
		cmd(s, "fill " + (ox + 1) + " " + (Y + 1) + " " + (oz + 2) + " " + (ox + 3) + " " + (Y + 1) + " " + (oz + 10) + " grass_block");
		cmd(s, "fill " + (ox + 2) + " " + (Y + 2) + " " + (oz + 4) + " " + (ox + 2) + " " + (Y + 2) + " " + (oz + 8) + " stone");
		set(s, ox + 4, Y + 1, oz + 3, "stone_slab[type=bottom]");
		set(s, ox + 4, Y + 1, oz + 5, "oak_stairs[facing=west]");
		set(s, ox + 3, Y + 2, oz + 2, "oak_fence[west=true]");
		set(s, ox + 2, Y + 2, oz + 2, "oak_fence[east=true,west=true]");
		set(s, ox + 1, Y + 2, oz + 2, "oak_fence[east=true]");
		if (layers) {
			cmd(s, "fill " + (ox + 6) + " " + Y + " " + oz + " " + (ox + 12) + " " + Y + " " + (oz + 3) + " snow[layers=2]");
			cmd(s, "fill " + (ox + 6) + " " + Y + " " + (oz + 4) + " " + (ox + 12) + " " + Y + " " + (oz + 7) + " snow[layers=4]");
			cmd(s, "fill " + (ox + 6) + " " + Y + " " + (oz + 8) + " " + (ox + 12) + " " + Y + " " + (oz + 11) + " snow[layers=6]");
			set(s, ox + 11, Y, oz + 6, "air");
			set(s, ox + 7, Y, oz + 5, "fern");
			set(s, ox + 11, Y, oz + 1, "poppy");
			set(s, ox + 7, Y, oz + 9, "short_grass");
		}
		for (int z = oz; z <= oz + 11; z++) {
			String props = (z > oz ? "north=true" : "") + (z > oz && z < oz + 11 ? "," : "") + (z < oz + 11 ? "south=true" : "");
			set(s, ox + 9, Y, z, "oak_fence[" + props + "]");
		}
		cmd(s, "fill " + (ox + 5) + " " + Y + " " + (oz + 9) + " " + (ox + 5) + " " + Y + " " + (oz + 11) + " cobblestone_wall");
		cmd(s, "fill " + (ox + 13) + " " + Y + " " + (oz + 12) + " " + (ox + 13) + " " + (Y + 2) + " " + (oz + 12) + " oak_log");
		cmd(s, "fill " + (ox + 12) + " " + (Y + 3) + " " + (oz + 11) + " " + (ox + 14) + " " + (Y + 4) + " " + (oz + 13) + " oak_leaves[persistent=true]");
	}

	private static String at(int ox, double x, double y, double z, double yaw, double pitch) {
		return (ox + x) + " " + (Y + y) + " " + (TZ + z) + " " + yaw + " " + pitch;
	}

	/** Animations on uneven ground, real snow and virtual snowfall. */
	private static void terrain(ClientGameTestContext context, TestSingleplayerContext sp, TestServerContext s) {
		cmd(s, "fillbiome " + (TX - 4) + " -64 " + (TZ - 4) + " " + (TX + 18) + " -40 " + (TZ + 18) + " minecraft:snowy_plains");
		buildTerrain(s, TX, TZ, true);
		buildTerrain(s, VX, TZ, false);
		context.waitTicks(60);
		String wide = at(TX, 7, 5.5, -6, 0, 35), hill = at(TX, 7.5, 3.2, 6.5, 90, 28), field = at(TX, 9.5, 2.4, 2.5, 0, 38);
		shoot(context, sp, s, "t_wide", wide);
		shoot(context, sp, s, "t_hill", hill);
		shoot(context, sp, s, "t_field", field);
		shoot(context, sp, s, "t_fence_close", at(TX, 10.4, 1.4, 4.6, 40, 30));
		shoot(context, sp, s, "t_hill_fence", at(TX, 2, 3.6, -1.2, 0, 35));
		shoot(context, sp, s, "t_tree", at(TX, 15.5, 2.2, 8.5, 40, 25));

		// A snow layer (vanilla block) lands on the capped hill step, rises, then goes: the fringe below follows.
		shoot(context, sp, s, "t_anim_before", hill);
		set(s, TX + 3, Y + 2, TZ + 9, "snow[layers=3]");
		frames(context, "t_layer", 12, 18, 30);
		context.waitTicks(60);
		set(s, TX + 3, Y + 2, TZ + 9, "snow[layers=6]");
		frames(context, "t_layer_up", 20);
		context.waitTicks(80);
		set(s, TX + 3, Y + 2, TZ + 9, "air");
		frames(context, "t_layer_melt", 15, 25);
		context.waitTicks(80);
		snap(context, sp, "t_layer_gone");

		// A block placed on the hill: its cap and drape settle in.
		set(s, TX + 4, Y + 1, TZ + 8, "cobblestone");
		frames(context, "t_block", 15, 25);
		context.waitTicks(80);

		// A fence put into the gap in the layered field: flat snow inside it settles at the layers' height.
		cmd(s, "tp @p " + field);
		context.waitTicks(10);
		set(s, TX + 11, Y, TZ + 6, "oak_fence");
		frames(context, "t_phantom", 15, 30);
		context.waitTicks(80);
		snap(context, sp, "t_phantom_done");
		set(s, TX + 11, Y, TZ + 6, "air");
		frames(context, "t_phantom_melt", 20);
		context.waitTicks(80);

		// Virtual snowfall over the same ground in plains.
		context.runOnClient(mc -> {
			io.github.w133y.bettersnow.config.BetterSnowConfig cfg = io.github.w133y.bettersnow.config.BetterSnowConfig.get().copy();
			cfg.temperatureOffset = -0.8f;
				cfg.virtualSnow = true;
			io.github.w133y.bettersnow.config.BetterSnowConfig.set(cfg);
		});
		String vwide = at(VX, 7, 5.5, -6, 0, 35), vclose = at(VX, 10.4, 1.4, 4.6, 40, 30), vhill = at(VX, 7.5, 3.2, 6.5, 90, 28);
		if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("immersivevfx")) {
			// ImmersiveVFX support: its weather must see a snowy biome where virtual snow falls.
			context.runOnClient(mc -> {
				try {
					var biomes = mc.level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
					java.lang.reflect.Method of = Class.forName("com.shinyflvres.immersivevfx.profile.BedrockTags")
						.getMethod("of", net.minecraft.core.Holder.class);
					Object plains = of.invoke(null, biomes.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS));
					Object snowy = of.invoke(null, biomes.getOrThrow(net.minecraft.world.level.biome.Biomes.SNOWY_PLAINS));
					System.out.println("[bettersnow-test] ivfx plains tags " + plains + " snowy " + snowy
						+ " placement hook " + io.github.w133y.bettersnow.compat.ImmersiveVfxCompat.placementHooked());
					if (!plains.equals(snowy) || !io.github.w133y.bettersnow.compat.ImmersiveVfxCompat.placementHooked()) {
						throw new AssertionError("ImmersiveVFX support is not active");
					}
				} catch (ReflectiveOperationException e) {
					throw new AssertionError(e);
				}
			});
		}
		shoot(context, sp, s, "v_before", vwide);
		context.runOnClient(mc -> io.github.w133y.bettersnow.Profiling.reset());
		cmd(s, "weather rain");
		// Let the game see the snowfall start on bare ground first (with a wind mod the field then
		// turns to the wind: patches along it, drifts behind obstacles).
		context.waitTicks(40);
		ramp(context, 0f, 0.5f, 80, sp, "v_grow_mid");
		// Low and close at the hill's edge while the snow is live: no hairline under its top edge.
		shoot(context, sp, s, "v_edge", at(VX, 6.6, 1.45, 6.5, 90, 14));
		shoot(context, sp, s, "v_wide2", vwide);
		context.waitTicks(30);
		snap(context, sp, "v_50");
		ramp(context, 0.5f, 0.9f, 60, sp, null);
		context.waitTicks(30);
		snap(context, sp, "v_90");
		context.runOnClient(mc -> System.out.println("[bettersnow-test] profile virtual snowfall: " + io.github.w133y.bettersnow.Profiling.report()));
		context.runOnClient(mc -> System.out.println("[bettersnow-test] wind: available " + io.github.w133y.bettersnow.compat.Wind.available()
			+ ", settled " + java.util.Arrays.toString(io.github.w133y.bettersnow.compat.Wind.settled())
			+ ", field " + java.util.Arrays.toString(io.github.w133y.bettersnow.core.SnowField.windDir())));
		shoot(context, sp, s, "v_close", vclose);
		shoot(context, sp, s, "v_hill", vhill);
		// From the other side: with a wind mod, snow is plastered on the faces turned to the wind.
		shoot(context, sp, s, "v_wind", at(VX, 7, 5.5, 22, 180, 35));
		shoot(context, sp, s, "v_tree", at(VX, 15.5, 2.2, 8.5, 40, 25));
		// Clear night: the snow just lies there.
		cmd(s, "weather clear");
		cmd(s, "time set 18000");
		float[] night = new float[2];
		context.waitTicks(60);
		context.runOnClient(mc -> night[0] = io.github.w133y.bettersnow.virtual.VirtualSnow.amount());
		context.waitTicks(120);
		context.runOnClient(mc -> night[1] = io.github.w133y.bettersnow.virtual.VirtualSnow.amount());
		System.out.println("[bettersnow-test] night melt: " + night[0] + " -> " + night[1]);
		if (night[1] < night[0] - 1e-4f) {
			throw new AssertionError("virtual snow melted at night: " + night[0] + " -> " + night[1]);
		}
		cmd(s, "time set 6000");
		cmd(s, "tp @p " + vclose);
		context.waitTicks(10);
		ramp(context, 0.9f, 0.3f, 80, sp, "v_melt_close");
		cmd(s, "tp @p " + vwide);
		ramp(context, 0.3f, 0f, 60, sp, "v_melt_wide");
		context.runOnClient(mc -> {
			io.github.w133y.bettersnow.config.BetterSnowConfig.set(new io.github.w133y.bettersnow.config.BetterSnowConfig());
			io.github.w133y.bettersnow.virtual.VirtualSnow.setForTesting(mc.level, 0f);
		});
		context.waitTicks(40);
	}

	/** Screenshots at the given tick offsets after a change, named name_a, name_b, ... */
	private static void frames(ClientGameTestContext context, String name, int... ticks) {
		int done = 0;
		for (int i = 0; i < ticks.length; i++) {
			context.waitTicks(ticks[i] - done);
			done = ticks[i];
			TestMc.shot(context, name + "_" + (char) ('a' + i));
		}
	}

	private static void say(TestServerContext s, String text) {
		cmd(s, "title @a subtitle \"" + text + "\"");
		cmd(s, "title @a title \"\"");
	}

	private static void hold(ClientGameTestContext context, TestServerContext s, String pose, int ticks) {
		cmd(s, "tp @p " + pose);
		context.waitTicks(ticks);
	}

	/** Moves the camera smoothly between two "x y z yaw pitch" poses; returns the end pose. */
	private static String fly(ClientGameTestContext context, TestServerContext s, String from, String to, int ticks) {
		double[] a = pose(from), b = pose(to);
		for (int i = 1; i <= ticks; i++) {
			double t = i / (double) ticks;
			t = t * t * (3 - 2 * t);
			StringBuilder c = new StringBuilder("tp @p");
			for (int k = 0; k < 5; k++) c.append(' ').append(a[k] + (b[k] - a[k]) * t);
			cmd(s, c.toString());
			context.waitTick();
		}
		return to;
	}

	private static double[] pose(String p) {
		String[] v = p.split(" ");
		double[] r = new double[5];
		for (int i = 0; i < 5; i++) r[i] = Double.parseDouble(v[i]);
		return r;
	}

	/** Moves the virtual snow level linearly over some ticks; screenshots halfway if named. */
	private static void ramp(ClientGameTestContext context, float from, float to, int ticks, TestSingleplayerContext sp, String midShot) {
		for (int i = 1; i <= ticks; i++) {
			float v = from + (to - from) * i / ticks;
			virtualLevel(context, v);
			context.waitTick();
			if (midShot != null && i == ticks / 2) {
				TestMc.shot(context, midShot);
			}
		}
	}

	private static void virtualLevel(ClientGameTestContext context, float value) {
		context.runOnClient(mc -> io.github.w133y.bettersnow.virtual.VirtualSnow.setForTesting(mc.level, value));
	}

	private static void snap(ClientGameTestContext context, TestSingleplayerContext sp, String name) {
		TestMc.waitForChunksRender(sp);
		context.waitTicks(5);
		TestMc.shot(context, name);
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
		TestMc.waitForChunksRender(sp);
		context.waitTicks(5);
		TestMc.shot(context, name);
	}

	private static final String[][] SHOTS = {
		{"overview", "0 -54 -5 0 35"},
		{"fences_close", "-3.5 -58.6 2.2 0 28"},
		{"walls_close", "3.5 -58.6 2.2 0 28"},
		{"stairs_close", "-3 -58.4 5.6 0 32"},
		{"misc_close", "3.5 -58.4 5.6 0 32"},
		{"plants_close", "0 -58.3 9.0 0 35"},
		{"cliff", "16.5 -56.5 2.5 45 22"},
		{"icicles", "-12 -58.6 2.5 0 -8"},
		{"icicles_close", "-12 -59.4 3.4 0 -12"},
		{"leaves", "-13 -58.2 18.5 180 25"},
		{"stairs_iso", "10.5 -58.6 -7.5 0 30"},
		{"stairs_detail", "-4.5 -59.0 6.3 -20 30"},
		{"phantom_side", "-7 -57.8 -15.5 20 32"},
		{"trees_big", "-54 -40 -26 0 18"},
		{"trees_canopy", "-62 -44 -6 -10 12"},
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

		// Fences and snow layers (z = -12..-8): a fence in a layer field open to the north must end in a
		// snow side there (no cut edge, no bare fence under the sheet); a fence next to a single
		// layer stays as it is.
		cmd(s, "fill -12 " + Y + " -11 -8 " + Y + " -9 snow[layers=4]");
		set(s, -10, Y, -10, "oak_fence");
		set(s, -10, Y, -11, "air");
		set(s, -4, Y, -10, "oak_fence");
		set(s, -4, Y, -9, "snow[layers=4]");

		// Big trees in snowy taiga (x = -70..-42, away from the other test areas): every leaf of a
		// snowy tree greys, not just the top. (fillbiome takes at most 32768 blocks per command.)
		for (int z = -12; z <= 24; z += 12) {
			cmd(s, "fillbiome -72 -64 " + z + " -40 -20 " + (z + 11) + " minecraft:snowy_taiga");
		}
		cmd(s, "place feature minecraft:mega_spruce -64 " + Y + " 4");
		cmd(s, "place feature minecraft:fancy_oak -54 " + Y + " 4");
		cmd(s, "place feature minecraft:spruce -46 " + Y + " 2");
		cmd(s, "place feature minecraft:birch -46 " + Y + " 10");
		cmd(s, "place feature minecraft:dark_oak -56 " + Y + " 14");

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
		set(s, 5, Y, 8, "iron_chain");
		set(s, 6, Y, 8, "cauldron");

		// Row 3 (z = 11..15): real snow ground with plants and a fence standing in it.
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
