package io.github.w133y.bettersnow;

import java.util.concurrent.atomic.AtomicLong;

/** Cheap timing counters, only active with -Dbettersnow.profile=true (tests). */
public final class Profiling {
	public static final boolean ON = Boolean.getBoolean("bettersnow.profile");
	public static final AtomicLong MESH_NANOS = new AtomicLong(), MESH_CALLS = new AtomicLong();
	public static final AtomicLong LIVE_NANOS = new AtomicLong(), LIVE_CALLS = new AtomicLong(), LIVE_BUILDS = new AtomicLong(), LIVE_MAX = new AtomicLong();
	/** The part of meshing spent on blocks that get snow (the rest is the plain block model). */
	public static final AtomicLong SNOW_NANOS = new AtomicLong(), SNOW_CALLS = new AtomicLong();
	/** Re-mesh requests: whole-view sweeps and the sections they dirtied (sweeps plus local ones). */
	public static final AtomicLong REMESH_SWEEPS = new AtomicLong(), REMESH_SECTIONS = new AtomicLong();

	private Profiling() {
	}

	public static String report() {
		long mc = Math.max(1, MESH_CALLS.get()), lc = Math.max(1, LIVE_CALLS.get()), sc = Math.max(1, SNOW_CALLS.get());
		return String.format("mesh: %d blocks, %.2f us/block, %.0f ms total (snowy %d blocks, %.2f us/block, %.0f ms); live layer: %d ticks, %.2f ms each, worst %.2f ms, %d column builds, %.1f us each; remesh: %d sweeps, %d sections",
			MESH_CALLS.get(), MESH_NANOS.get() / 1000.0 / mc, MESH_NANOS.get() / 1e6, SNOW_CALLS.get(), SNOW_NANOS.get() / 1000.0 / sc,
			SNOW_NANOS.get() / 1e6, LIVE_CALLS.get(), LIVE_NANOS.get() / 1e6 / lc, LIVE_MAX.get() / 1e6, LIVE_BUILDS.get(),
			LIVE_NANOS.get() / 1000.0 / Math.max(1, LIVE_BUILDS.get()), REMESH_SWEEPS.get(), REMESH_SECTIONS.get());
	}

	public static void reset() {
		MESH_NANOS.set(0);
		MESH_CALLS.set(0);
		LIVE_NANOS.set(0);
		LIVE_CALLS.set(0);
		SNOW_NANOS.set(0);
		SNOW_CALLS.set(0);
		LIVE_BUILDS.set(0);
		LIVE_MAX.set(0);
		REMESH_SWEEPS.set(0);
		REMESH_SECTIONS.set(0);
	}
}
