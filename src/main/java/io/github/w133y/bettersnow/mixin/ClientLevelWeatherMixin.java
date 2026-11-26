package io.github.w133y.bettersnow.mixin;

import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.snow.Climate;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Client-side precipitation type, used for the weather effect, rain splashes and rain sounds.
 * Only ClientLevel is touched, so the (integrated) server's real weather never changes.
 */
@Mixin(ClientLevel.class)
abstract class ClientLevelWeatherMixin {
	@Inject(method = "getPrecipitationAt", at = @At("RETURN"), cancellable = true)
	private void bettersnow$virtualSnowfall(BlockPos pos, CallbackInfoReturnable<Biome.Precipitation> cir) {
		if (cir.getReturnValue() == Biome.Precipitation.RAIN && BetterSnowConfig.get().virtualSnow
			&& Climate.virtualSnowfall((ClientLevel) (Object) this, pos)) {
			cir.setReturnValue(Biome.Precipitation.SNOW);
		}
	}
}
