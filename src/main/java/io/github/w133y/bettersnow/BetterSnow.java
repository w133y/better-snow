package io.github.w133y.bettersnow;

import io.github.w133y.bettersnow.anim.SnowAnimations;
import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.decor.Drips;
import io.github.w133y.bettersnow.decor.Footprints;
import io.github.w133y.bettersnow.decor.Frost;
import io.github.w133y.bettersnow.snow.Climate;
import io.github.w133y.bettersnow.snow.NaturalSnow;
import io.github.w133y.bettersnow.snow.SnowRules;
import io.github.w133y.bettersnow.snow.SnowSprites;
import io.github.w133y.bettersnow.snow.SnowyModel;
import io.github.w133y.bettersnow.snow.TopProfile;
import io.github.w133y.bettersnow.virtual.VirtualSnow;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.ColorResolverRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class BetterSnow implements ClientModInitializer {
	public static final String MOD_ID = "bettersnow";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}

	@Override
	public void onInitializeClient() {
		BetterSnowConfig.load();
		// Snow textures are built from the snow texture in use (see SnowTextures).
		io.github.w133y.bettersnow.mixin.SpriteSourcesAccessor.bettersnow$idMapper().put(id("snow_textures"), io.github.w133y.bettersnow.snow.SnowTextures.CODEC);
		ColorResolverRegistry.register(Climate.RESOLVER);
		net.fabricmc.fabric.api.client.rendering.v1.ClientTooltipComponentCallback.EVENT.register(
			c -> c instanceof io.github.w133y.bettersnow.config.PreviewTooltip.Data d ? new io.github.w133y.bettersnow.config.PreviewTooltip(d.pic()) : null);
		ModelLoadingPlugin.register(ctx -> {
			TopProfile.clearCache();
			SnowRules.clearCaches();
			boolean[] spritesBaked = {false};
			ctx.modifyBlockModelAfterBake().register((model, c) -> {
				if (!spritesBaked[0]) {
					spritesBaked[0] = true;
					SnowSprites.bake(c.baker());
					io.github.w133y.bettersnow.virtual.VirtualSnow.invalidate();
				}
				return new SnowyModel(model);
			});
		});
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			if (mc.level == null || mc.isPaused()) {
				return;
			}
			Frost.tick(mc.level);
			VirtualSnow.tick(mc.level);
			NaturalSnow.tick(mc.level);
			SnowAnimations.tick(mc.level);
			Drips.tick(mc.level);
			Footprints.tick(mc.level);
		});
		LevelRenderEvents.COLLECT_SUBMITS.register(SnowAnimations::render);
		LevelRenderEvents.COLLECT_SUBMITS.register(VirtualSnow::render);
		LevelRenderEvents.COLLECT_SUBMITS.register(Footprints::render);
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			SnowAnimations.clear();
			Footprints.clear();
			VirtualSnow.reset();
			NaturalSnow.reset();
		});
	}

	/** Full renderer reload, for settings changes that alter what is meshed everywhere. */
	public static void remeshAll() {
		Minecraft mc = Minecraft.getInstance();
		io.github.w133y.bettersnow.virtual.VirtualSnow.invalidate();
		if (mc.level != null) {
			mc.levelExtractor.allChanged();
		}
	}

	/**
	 * Queue the sections within render distance that can hold snow decoration for re-meshing,
	 * without a renderer reload: per chunk only the height band of its surface (down to the
	 * lowest ground nearby, where snow drifts under overhangs and frost forms), not the caves
	 * below or the empty sky above.
	 */
	public static void remeshLoaded() {
		Minecraft mc = Minecraft.getInstance();
		net.minecraft.client.multiplayer.ClientLevel level = mc.level;
		if (level == null || mc.player == null) {
			return;
		}
		int r = mc.options.getEffectiveRenderDistance();
		int pcx = SectionPos.blockToSectionCoord(mc.player.getBlockX());
		int pcz = SectionPos.blockToSectionCoord(mc.player.getBlockZ());
		// Lowest ground and highest top per chunk, with a ring of neighbours around the range.
		int d = 2 * r + 3;
		int[] low = new int[d * d], high = new int[d * d];
		for (int i = 0; i < d; i++) {
			for (int j = 0; j < d; j++) {
				net.minecraft.world.level.chunk.LevelChunk c = level.getChunkSource().getChunk(pcx - r - 1 + i, pcz - r - 1 + j,
					net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
				int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
				if (c != null) {
					for (int x = 0; x < 16; x++) {
						for (int z = 0; z < 16; z++) {
							lo = Math.min(lo, c.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z));
							hi = Math.max(hi, c.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z));
						}
					}
				}
				low[i + j * d] = lo;
				high[i + j * d] = hi;
			}
		}
		for (int i = 1; i < d - 1; i++) {
			for (int j = 1; j < d - 1; j++) {
				int hi = high[i + j * d];
				if (hi == Integer.MIN_VALUE) {
					continue; // not loaded
				}
				int lo = Integer.MAX_VALUE;
				for (int a = -1; a <= 1; a++) {
					for (int b = -1; b <= 1; b++) {
						lo = Math.min(lo, low[i + a + (j + b) * d]);
					}
				}
				// Phantom snow sits up to two blocks under a host's top; frost and drift a few blocks in.
				int sy0 = Math.max(level.getMinSectionY(), SectionPos.blockToSectionCoord(lo - 4));
				int sy1 = Math.min(level.getMaxSectionY(), SectionPos.blockToSectionCoord(hi + 1));
				int cx = pcx - r - 1 + i, cz = pcz - r - 1 + j;
				mc.levelExtractor.setSectionRangeDirty(cx, sy0, cz, cx, sy1, cz);
			}
		}
	}
}
