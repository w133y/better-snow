package io.github.w133y.bettersnow.mixin;

import io.github.w133y.bettersnow.anim.SnowAnimations;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
	/** Runs before the section is queued for re-meshing, so animations can hide their targets. */
	@Inject(method = "sendBlockUpdated", at = @At("HEAD"))
	private void bettersnow$onBlockUpdated(BlockPos pos, BlockState old, BlockState current, int flags, CallbackInfo ci) {
		SnowAnimations.onBlockChanged((ClientLevel) (Object) this, pos, old, current);
		io.github.w133y.bettersnow.virtual.VirtualSnow.onBlockChanged(pos);
	}
}
