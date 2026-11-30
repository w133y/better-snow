package io.github.w133y.bettersnow;

import java.util.List;
import net.minecraft.world.level.levelgen.synth.PerlinSimplexNoise;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;

/**
 * The few calls that differ between Minecraft versions. Each supported version has its own copy
 * in src/mc/<version>/java; the build picks one with -Pmc (this one is for 26.1).
 */
// ponytail: one class per version; switch to Stonecutter when a port (1.21.x) brings many differences.
public final class Mc {
	// Same construction as Biome.TEMPERATURE_NOISE so the height snow line matches vanilla.
	private static final PerlinSimplexNoise TEMPERATURE_NOISE = new PerlinSimplexNoise(new WorldgenRandom(new LegacyRandomSource(1234L)), List.of(0));

	private Mc() {
	}

	/** The noise term of Biome.getHeightAdjustedTemperature at a column. */
	public static float temperatureNoise(int x, int z) {
		return (float) (TEMPERATURE_NOISE.getValue(x / 8.0F, z / 8.0F, false) * 8.0);
	}

	/** Re-meshes every loaded section. */
	public static void remeshAll() {
		Minecraft.getInstance().levelRenderer.allChanged();
	}

	/** Re-meshes the sections in the given section-coordinate box. */
	public static void remeshSections(int x0, int y0, int z0, int x1, int y1, int z1) {
		if (Profiling.ON) {
			Profiling.REMESH_SECTIONS.addAndGet((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1));
		}
		Minecraft.getInstance().levelRenderer.setSectionRangeDirty(x0, y0, z0, x1, y1, z1);
	}

	/** Where the camera is. */
	public static net.minecraft.world.phys.Vec3 cameraPos() {
		return Minecraft.getInstance().gameRenderer.getMainCamera().position();
	}

	/** Shades a quad as a top face whatever way it faces. */
	public static void shadeAsTop(QuadEmitter e) {
		e.diffuseShade(false);
	}
}
