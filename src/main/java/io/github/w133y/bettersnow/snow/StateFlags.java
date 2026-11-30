package io.github.w133y.bettersnow.snow;

/**
 * A byte of snow-related facts cached on each block state (added by BlockStateFlagsMixin), so
 * meshing threads answer "is this snow / a plant or fence / air" with one field read instead
 * of hash lookups and tag checks for every block of every chunk.
 */
public interface StateFlags {
	/** The other bits are valid. */
	int KNOWN = 1;
	/** Real snow: layers, snow block, powder snow. */
	int SNOW = 2;
	/** A plant, fence, lantern... that lets a phantom snow layer show at its base. */
	int HOST = 4;
	int AIR = 8;
	int LEAVES = 16;
	int FROSTABLE = 32;

	byte bettersnow$flags();

	void bettersnow$setFlags(byte flags);
}
