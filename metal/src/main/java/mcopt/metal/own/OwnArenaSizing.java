package mcopt.metal.own;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

/** Physical reservation only. Logical allocation/growth remains unchanged. */
final class OwnArenaSizing {
	static final int LOGICAL_INITIAL_UNITS = 1 << 20;

	/**
	 * -Dmcopt.own.arena.remember=true: the arena is reserved at the size the last session needed (kept in <game dir>/mcopt-cache/arena),
	 * so a world is only copied from arena to arena while it loads the first time. The size this session needed replaces it.
	 */
	private static final boolean REMEMBER = Boolean.getBoolean("mcopt.own.arena.remember");
	/** The most units any level of this session used. */
	private static long peakUnits;

	private OwnArenaSizing() {
	}

	private static Path file() {
		return FabricLoader.getInstance().getGameDir().resolve("mcopt-cache").resolve("arena");
	}

	/** The capacity that growth from LOGICAL_INITIAL_UNITS ends at for used units: doubled while under an eighth is free, 2 GB at most. */
	static int capacityFor(long used, int unitBytes) {
		long cap = LOGICAL_INITIAL_UNITS;
		while (used > cap / 8 * 7 && cap * 2 * unitBytes <= 2L << 30) cap *= 2;
		return (int) cap;
	}

	/** The units to reserve for what the last session used; 0 when unknown. */
	static int remembered(int unitBytes) {
		if (!REMEMBER) return 0;
		try {
			return capacityFor(Long.parseLong(Files.readString(file()).trim()), unitBytes);
		} catch (IOException | NumberFormatException e) {
			return 0;
		}
	}

	/** A level used up to units of the arena. */
	static synchronized void used(long units) {
		if (!REMEMBER || units <= peakUnits) return;
		peakUnits = units;
		try {
			Files.createDirectories(file().getParent());
			Files.writeString(file(), Long.toString(units));
		} catch (IOException e) {
			// (the next session grows its arena again)
		}
	}

	/** renderDistance is the configured option, not the server's transient join-time limit. */
	static int reserveUnits(boolean enabled, int renderDistance, boolean compact) {
		// Only RD16 compact terrain has a measured full-route steady capacity.
		// Other distances/layouts keep their original capacity; do not extrapolate memory.
		return enabled && compact && renderDistance == 16 ? 4 << 20 : LOGICAL_INITIAL_UNITS;
	}

	/** Unknown GPU topology fails closed: the reservation has only been accepted on the small-core Neo tier. */
	static boolean preSizeEnabled(boolean requested, int gpuCores, int maxGpuCores) {
		return requested && gpuCores >= 0 && maxGpuCores > 0 && gpuCores < maxGpuCores;
	}
}
