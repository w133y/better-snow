package io.github.w133y.bettersnow.core;

/**
 * Self-check of the snow field (plain main, run by `gradlew coreCheck`):
 * 1. monotonic - a spot never loses snow while the level rises (snow only gathers);
 * 2. smooth - depth changes little between neighbouring pixels, so patches have soft edges
 *    and blend into each other instead of meeting at steps;
 * 3. gradual - coverage grows steadily with the level instead of jumping all at once.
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
					if (SnowField.covered(x, z, l)) covered++;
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
		System.out.println("ok: " + n + " spots monotonic, max neighbour step " + maxStep + ", coverage by level: " + curve);
	}
}
