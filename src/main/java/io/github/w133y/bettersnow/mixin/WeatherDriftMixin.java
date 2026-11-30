package io.github.w133y.bettersnow.mixin;

import io.github.w133y.bettersnow.compat.Wind;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

/**
 * Vanilla falling snow drifts with the wind of a wind mod (see {@link Wind}): each snow column's
 * texture slides sideways along the column as the wind blows, so the flakes fall at a slant.
 * Without a wind mod the shift is zero.
 */
@Mixin(WeatherEffectRenderer.class)
abstract class WeatherDriftMixin {
	@ModifyArgs(method = "createSnowColumnInstance",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer$ColumnInstance;<init>(IIIIFFI)V"))
	private void bettersnow$drift(Args args) {
		float drift = Wind.columnDrift(args.<Integer>get(0), args.<Integer>get(1),
			Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false));
		if (drift != 0f) {
			args.set(4, args.<Float>get(4) + drift);
		}
	}
}
