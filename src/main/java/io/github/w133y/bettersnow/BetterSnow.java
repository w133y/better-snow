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
		io.github.w133y.bettersnow.compat.ResiduumLink.init();
		net.fabricmc.fabric.api.client.rendering.v1.ClientTooltipComponentCallback.EVENT.register(
			c -> c instanceof io.github.w133y.bettersnow.config.PreviewTooltip.Data d ? new io.github.w133y.bettersnow.config.PreviewTooltip(d.pic()) : null);
		ModelLoadingPlugin.register(ctx -> {
			TopProfile.clearCache();
			SnowRules.clearCaches();
			SnowyModel.forgetModels();
			boolean[] spritesBaked = {false};
			ctx.modifyBlockModelAfterBake().register((model, c) -> {
				if (!spritesBaked[0]) {
					spritesBaked[0] = true;
					SnowSprites.bake(c.baker());
					io.github.w133y.bettersnow.virtual.VirtualSnow.invalidate();
				}
				return SnowyModel.wrap(c.state(), model);
			});
		});
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			if (mc.level == null || mc.isPaused()) {
				return;
			}
			io.github.w133y.bettersnow.compat.Wind.tick(mc.level);
			Frost.tick(mc.level);
			VirtualSnow.tick(mc.level);
			NaturalSnow.tick(mc.level);
			SnowAnimations.tick(mc.level);
			Drips.tick(mc.level);
			Footprints.tick(mc.level);
			Remesher.tick(mc.level);
		});
		LevelRenderEvents.COLLECT_SUBMITS.register(SnowAnimations::render);
		LevelRenderEvents.COLLECT_SUBMITS.register(VirtualSnow::render);
		LevelRenderEvents.COLLECT_SUBMITS.register(Footprints::render);
		// Tags (leaves...) are bound on joining: the cached block state flags must follow.
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> SnowRules.clearCaches());
		net.fabricmc.fabric.api.event.lifecycle.v1.CommonLifecycleEvents.TAGS_LOADED.register((registries, client) -> SnowRules.clearCaches());
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			SnowAnimations.clear();
			Footprints.clear();
			VirtualSnow.reset();
			NaturalSnow.reset();
			Remesher.clear();
			io.github.w133y.bettersnow.compat.Wind.reset();
		});
	}

	/** Full renderer reload, for settings changes that alter what is meshed everywhere. */
	public static void remeshAll() {
		Minecraft mc = Minecraft.getInstance();
		io.github.w133y.bettersnow.virtual.VirtualSnow.invalidate();
		if (mc.level != null) {
			Mc.remeshAll();
		}
	}

	/**
	 * Re-mesh the snow-bearing part of the whole view, spread over the next ticks nearest first
	 * (see {@link Remesher}).
	 */
	public static void remeshLoaded() {
		Remesher.request(Remesher.ALL);
	}

	/**
	 * Re-mesh only the close range: for small, gradual changes (a frost or snow-depth step) that
	 * are invisible far away. Every few steps a full {@link #remeshLoaded} catches the rest up.
	 */
	public static void remeshNear() {
		Remesher.request(Remesher.NEAR);
	}
}
