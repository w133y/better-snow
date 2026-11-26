package io.github.w133y.bettersnow.decor;

import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.snow.SnowRules;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;

/** Meltwater dripping from icicle tips in sunshine. */
public final class Drips {
	private static final RandomSource RANDOM = RandomSource.create();
	private static final int SAMPLES = 40;
	private static final int RADIUS = 14;

	private Drips() {
	}

	public static void tick(ClientLevel level) {
		BetterSnowConfig cfg = BetterSnowConfig.get();
		Minecraft mc = Minecraft.getInstance();
		if (!cfg.icicles || !cfg.icicleDrips || mc.player == null || !level.isBrightOutside() || level.isRaining()) {
			return;
		}
		BlockPos center = mc.player.blockPosition();
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		Icicles.Icicle[] ics = new Icicles.Icicle[Icicles.MAX_PER_BLOCK];
		for (int i = 0; i < SAMPLES; i++) {
			p.set(center.getX() + RANDOM.nextInt(2 * RADIUS + 1) - RADIUS, center.getY() + RANDOM.nextInt(13) - 4,
				center.getZ() + RANDOM.nextInt(2 * RADIUS + 1) - RADIUS);
			BlockState s = level.getBlockState(p);
			if (s.isAir() || !level.getBlockState(p.below()).isAir() || level.getBrightness(LightLayer.SKY, p.below()) < 13) {
				continue;
			}
			boolean snowy = SnowRules.snowAbove(level, p) || SnowRules.capEligible(level, p, s);
			if (!Icicles.at(level, p, s, snowy)) {
				continue;
			}
			int n = Icicles.layout(level, p, ics);
			if (n == 0) {
				continue;
			}
			Icicles.Icicle ic = ics[RANDOM.nextInt(n)];
			level.addParticle(ParticleTypes.DRIPPING_WATER, p.getX() + ic.x(), p.getY() - ic.length() * 0.85 + 0.02, p.getZ() + ic.z(), 0, 0, 0);
		}
	}
}
