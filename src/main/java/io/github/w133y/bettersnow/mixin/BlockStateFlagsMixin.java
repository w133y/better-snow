package io.github.w133y.bettersnow.mixin;

import io.github.w133y.bettersnow.snow.StateFlags;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Stores {@link StateFlags} on every block state. */
@Mixin(BlockBehaviour.BlockStateBase.class)
abstract class BlockStateFlagsMixin implements StateFlags {
	@Unique
	private byte bettersnow$flags;

	@Override
	public byte bettersnow$flags() {
		return bettersnow$flags;
	}

	@Override
	public void bettersnow$setFlags(byte flags) {
		bettersnow$flags = flags;
	}
}
