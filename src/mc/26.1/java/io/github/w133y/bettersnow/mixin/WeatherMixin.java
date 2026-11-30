package io.github.w133y.bettersnow.mixin;

import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.snow.Climate;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Client-side precipitation type, used for the weather effect, rain splashes and rain sounds.
 * In 26.1 the weather renderer asks its own helper (later versions ask ClientLevel), so the
 * (integrated) server's real weather never changes.
 */
@Mixin(WeatherEffectRenderer.class)
abstract class WeatherMixin {
	@Inject(method = "getPrecipitationAt", at = @At("RETURN"), cancellable = true)
	private void bettersnow$virtualSnowfall(Level level, BlockPos pos, CallbackInfoReturnable<Biome.Precipitation> cir) {
		if (cir.getReturnValue() == Biome.Precipitation.RAIN && BetterSnowConfig.get().virtualSnow
			&& level instanceof ClientLevel client && Climate.virtualSnowfall(client, pos)) {
			cir.setReturnValue(Biome.Precipitation.SNOW);
		}
	}
}
