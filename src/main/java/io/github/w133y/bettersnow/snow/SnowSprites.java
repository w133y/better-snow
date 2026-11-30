package io.github.w133y.bettersnow.snow;

import io.github.w133y.bettersnow.BetterSnow;
import io.github.w133y.bettersnow.core.SnowField;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.resources.Identifier;

/** Materials used by generated snow geometry, refreshed on every model bake. */
public final class SnowSprites {
	public static final int FRINGE_VARIANTS = 4;

	public static volatile Material.Baked snow;
	public static volatile Material.Baked[] fringe = new Material.Baked[FRINGE_VARIANTS];
	public static volatile Material.Baked[] leaves = new Material.Baked[2];
	public static volatile Material.Baked[] frost = new Material.Baked[4];
	public static volatile Material.Baked footprintBoot;
	public static volatile Material.Baked footprintPaw;
	public static volatile Material.Baked[] icicles = new Material.Baked[4];
	/** Dust on bare ground before snow covers it: [stage 1..3][variant]. */
	public static volatile Material.Baked[][] dust = new Material.Baked[SnowField.DUST_STAGES][2];

	private SnowSprites() {
	}

	public static void bake(ModelBaker baker) {
		snow = get(baker, Identifier.withDefaultNamespace("block/snow"));
		// The snow grid follows the snow texture's resolution (a 32 px pack gives 1/32 snow pixels).
		int grid = SnowTextures.gridFor(snow.sprite().contents().width());
		if (grid != TopProfile.N) {
			TopProfile.N = grid;
			TopProfile.clearCache();
		}
		SnowMesher.grid(grid);
		Material.Baked[] f = new Material.Baked[FRINGE_VARIANTS];
		for (int i = 0; i < FRINGE_VARIANTS; i++) {
			f[i] = get(baker, BetterSnow.id("block/snow_fringe_" + i));
		}
		fringe = f;
		leaves = new Material.Baked[]{get(baker, BetterSnow.id("block/leaves_snow_0")), get(baker, BetterSnow.id("block/leaves_snow_1"))};
		Material.Baked[] fr = new Material.Baked[4];
		for (int i = 0; i < fr.length; i++) {
			fr[i] = get(baker, BetterSnow.id("block/frost_" + i));
		}
		frost = fr;
		footprintBoot = get(baker, BetterSnow.id("block/footprint_boot"));
		footprintPaw = get(baker, BetterSnow.id("block/footprint_paw"));
		Material.Baked[] ic = new Material.Baked[4];
		for (int i = 0; i < ic.length; i++) {
			ic[i] = get(baker, BetterSnow.id("block/icicle_" + i));
		}
		icicles = ic;
		Material.Baked[][] du = new Material.Baked[SnowField.DUST_STAGES][2];
		for (int i = 0; i < SnowField.DUST_STAGES; i++) {
			for (int j = 0; j < 2; j++) {
				du[i][j] = get(baker, BetterSnow.id("block/snow_dust_" + (i + 1) + "_" + j));
			}
		}
		dust = du;
	}

	private static Material.Baked get(ModelBaker baker, Identifier id) {
		return baker.materials().get(new Material(id), () -> BetterSnow.MOD_ID + " generated snow");
	}
}
