package io.github.w133y.bettersnow.mixincompat;

import io.github.w133y.bettersnow.compat.ImmersiveVfxCompat;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.BitSet;

/**
 * ImmersiveVFX picks weather, fog and ambience from biome tags. Where Winter Coat makes it
 * snow, report the tags of a snowy plain, so its weather shows snow instead of rain over the
 * snow piling up. Applied only when ImmersiveVFX is installed; never required.
 */
@Pseudo
@Mixin(targets = "com.shinyflvres.immersivevfx.profile.BedrockTags", remap = false)
abstract class ImmersiveVfxTagsMixin {
	@Shadow
	public static BitSet of(Holder<Biome> biome) {
		throw new AssertionError();
	}

	@Inject(method = "of", at = @At("RETURN"), cancellable = true, require = 0, remap = false)
	private static void bettersnow$virtualSnowfall(Holder<Biome> biome, CallbackInfoReturnable<BitSet> cir) {
		Holder<Biome> cold = ImmersiveVfxCompat.coldStandIn(biome);
		if (cold != null) {
			cir.setReturnValue(of(cold));
		}
	}
}
