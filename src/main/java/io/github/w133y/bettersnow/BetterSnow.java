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
		ColorResolverRegistry.register(Climate.RESOLVER);
		ModelLoadingPlugin.register(ctx -> {
			TopProfile.clearCache();
			SnowRules.clearCaches();
			boolean[] spritesBaked = {false};
			ctx.modifyBlockModelAfterBake().register((model, c) -> {
				if (!spritesBaked[0]) {
					spritesBaked[0] = true;
					SnowSprites.bake(c.baker());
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
		if (mc.level != null) {
			mc.levelExtractor.allChanged();
		}
	}

	/** Queue every section within render distance for re-meshing, without a renderer reload. */
	public static void remeshLoaded() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || mc.player == null) {
			return;
		}
		int r = mc.options.getEffectiveRenderDistance();
		int cx = SectionPos.blockToSectionCoord(mc.player.getBlockX());
		int cz = SectionPos.blockToSectionCoord(mc.player.getBlockZ());
		mc.levelExtractor.setSectionRangeDirty(cx - r, mc.level.getMinSectionY(), cz - r, cx + r, mc.level.getMaxSectionY(), cz + r);
	}
}
