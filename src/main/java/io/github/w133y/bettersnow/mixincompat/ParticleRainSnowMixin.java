package io.github.w133y.bettersnow.mixincompat;

import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.snow.Climate;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Particle Rain support: it asks the biome itself what falls, so where Winter Coat's virtual
 * snow falls it would draw rain. Its one helper for that is told it snows there (its snow
 * particles then also drift with its wind).
 */
@Pseudo
@Mixin(targets = "pigcart.particlerain.VersionUtil")
abstract class ParticleRainSnowMixin {
	@Inject(method = "getPrecipitationAt", at = @At("RETURN"), cancellable = true)
	private static void bettersnow$virtualSnowfall(Level level, Holder<Biome> biome, BlockPos pos, CallbackInfoReturnable<Biome.Precipitation> cir) {
		if (cir.getReturnValue() == Biome.Precipitation.RAIN && BetterSnowConfig.get().virtualSnow
			&& level instanceof ClientLevel client && Climate.virtualSnowfall(client, pos)) {
			cir.setReturnValue(Biome.Precipitation.SNOW);
		}
	}
}
