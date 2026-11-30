package io.github.w133y.bettersnow.core;

/**
 * Self-check of the snow field (plain main, run by `gradlew coreCheck`):
 * 1. monotonic - a spot never loses snow while the level rises (snow only gathers);
 * 2. smooth - depth changes little between neighbouring pixels, so patches have soft edges
 *    and blend into each other instead of meeting at steps;
 * 3. gradual - coverage grows steadily with the level instead of jumping all at once;
 * 4. the block onset grid is exactly the per-pixel onset;
 * 5. columnCovered never misses a covered snow pixel, and the pixel onset bounds hold;
 * 6. snow lands before it covers: dust (scattered flakes) first, thickening, then snow.
 */
public final class SnowFieldTest {
	public static void main(String[] args) {
		int n = 0;
		float maxStep = 0f;
		for (int x = -2000; x < 2000; x += 7) {
			for (int z = -2000; z < 2000; z += 11) {
				float prev = 0f;
				for (float l = 0.05f; l <= 1.0001f; l += 0.05f) {
					float d = SnowField.depth(x, z, l);
					if (d + 1e-6f < prev) {
						throw new AssertionError("snow decreased while accumulating at " + x + "," + z);
					}
					prev = d;
					maxStep = Math.max(maxStep, Math.abs(d - SnowField.depth(x + 1, z, l)));
					maxStep = Math.max(maxStep, Math.abs(d - SnowField.depth(x, z + 1, l)));
				}
				n++;
			}
		}
		if (maxStep > 0.3f) {
			throw new AssertionError("depth jumps by " + maxStep + " between neighbouring pixels");
		}
		float last = 0f;
		StringBuilder curve = new StringBuilder();
		for (float l = 0.1f; l <= 1.0001f; l += 0.1f) {
			int covered = 0, total = 0;
			for (int x = -3000; x < 3000; x += 13) {
				for (int z = -3000; z < 3000; z += 17) {
					total++;
					if (pixelCovered(x, z, l)) covered++;
				}
			}
			float frac = covered / (float) total;
			if (frac - last > 0.35f) {
				throw new AssertionError("coverage jumps from " + last + " to " + frac + " at level " + l);
			}
			last = frac;
			curve.append(String.format("%.0f%% ", frac * 100));
		}
		if (last < 0.95f) {
			throw new AssertionError("full accumulation leaves too much bare ground: " + last);
		}
		// 4. the block grid is exactly the per-pixel onset (meshing and the live layer rely on it),
		//    with round patches and turned to a wind (straight and diagonal).
		float[] grid = new float[SnowField.GRID * SnowField.GRID];
		for (int[] wind : new int[][]{null, {1, 0}, {-1, 1}, {0, -1}}) {
		SnowField.setWind(wind);
		for (int bx = -300; bx < 300; bx += 37) {
			for (int bz = -300; bz < 300; bz += 41) {
				SnowField.onsetGrid(bx, bz, grid);
				float[] range = new float[2];
				SnowField.onsetRange(bx, bz, range);
				for (float v : grid) {
					if (v < range[0] || v > range[1]) {
						throw new AssertionError("onset " + v + " outside its range " + range[0] + ".." + range[1] + " at " + bx + "," + bz);
					}
				}
				for (int gz = 0; gz < SnowField.GRID; gz++) {
					for (int gx = 0; gx < SnowField.GRID; gx++) {
						float want = SnowField.onset(bx * 16f + gx, bz * 16f + gz);
						if (grid[gx + gz * SnowField.GRID] != want) {
							throw new AssertionError("onset grid differs at " + bx + "," + bz + " " + gx + "," + gz
								+ " wind " + java.util.Arrays.toString(wind));
						}
					}
				}
			}
		}
		}
		SnowField.setWind(null);
		// 5. columnCovered never misses a covered pixel (16 and 32 pixels per block).
		for (int x = -200; x < 200; x += 3) {
			for (int z = -200; z < 200; z += 5) {
				SnowField.onsetGrid(x, z, grid);
				float[] range = new float[2];
				SnowField.onsetRange(x, z, range);
				for (int res : new int[]{16, 32}) {
					float min = 2f;
					for (int pz = 0; pz < res; pz++) {
						for (int px = 0; px < res; px++) {
							float v = SnowField.pixelOnset(SnowField.smoothAtPixel(grid, px, pz, res), x * res + px, z * res + pz, res);
							if (v < SnowField.pixelLow(range[0]) - 1e-5f || v > SnowField.pixelHigh(range[1]) + 1e-5f) {
								throw new AssertionError("pixel onset " + v + " outside its bounds at " + x + "," + z);
							}
							min = Math.min(min, v);
						}
					}
					for (float l = 0.02f; l <= 1.0001f; l += 0.07f) {
						if (SnowField.coveredAt(min, l) && !SnowField.columnCovered(x, z, l)) {
							throw new AssertionError("columnCovered misses snow at " + x + "," + z + " level " + l + " res " + res);
						}
					}
				}
			}
		}
		// 6. snow lands before it covers: a pixel is dusted (flakes on bare ground) before it is
		//    covered, and its dust only thickens while the level rises.
		int dustedFirst = 0, pixels = 0;
		for (int x = 0; x < 4000; x += 3) {
			for (int z = 0; z < 400; z += 7) {
				float smooth = (SnowField.onset(x, z) + SnowField.onset(x + 1, z) + SnowField.onset(x, z + 1) + SnowField.onset(x + 1, z + 1)) * 0.25f;
				float rand = SnowField.dustRand(x, z, 16);
				int lastStage = 0;
				boolean dusted = false;
				for (float l = 0.005f; l <= 1.0001f; l += 0.005f) {
					if (pixelCovered(x, z, l)) {
						break;
					}
					int d = SnowField.dustStage(smooth, l, rand);
					if (d < lastStage) {
						throw new AssertionError("dust thinned while snow gathered at " + x + "," + z);
					}
					lastStage = d;
					dusted |= d > 0;
				}
				pixels++;
				if (dusted) {
					dustedFirst++;
				}
			}
		}
		if (dustedFirst < pixels * 0.9f) {
			throw new AssertionError("snow covers without dusting first: " + dustedFirst + " of " + pixels);
		}
		System.out.println("ok: " + n + " spots monotonic, max neighbour step " + maxStep + ", coverage by level: " + curve
			+ ", dusted before covered: " + dustedFirst + "/" + pixels);
	}

	/** Whether world pixel (x, z) (16 per block) has snow at a level, as the mesher decides it. */
	private static boolean pixelCovered(int x, int z, float level) {
		float smooth = (SnowField.onset(x, z) + SnowField.onset(x + 1, z) + SnowField.onset(x, z + 1) + SnowField.onset(x + 1, z + 1)) * 0.25f;
		return SnowField.coveredAt(SnowField.pixelOnset(smooth, x, z, 16), level);
	}
}
