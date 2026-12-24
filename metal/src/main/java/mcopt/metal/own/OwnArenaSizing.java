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
	/** The same for the units' records (mcopt-cache/records), which also size the draw lists: grown while playing, a doubling of the lists
	 * (up to 145 MB of new buffers) held one frame 15-37 ms until the GPU had them mapped. */
	static final int FIRST_RECORDS = 1 << 16;
	private static long peakRecords;
	/** What the files held when this session began: a session that needs less takes them down by an eighth only (one short one would else
	 * have the next long one grow everything again). */
	private static long lastUnits, lastRecords;

	private OwnArenaSizing() {
	}

	private static Path file(String name) {
		return FabricLoader.getInstance().getGameDir().resolve("mcopt-cache").resolve(name);
	}

	private static long read(String name) {
		if (!REMEMBER) return 0;
		try {
			return Long.parseLong(Files.readString(file(name)).trim());
		} catch (IOException | NumberFormatException e) {
			return 0;
		}
	}

	private static void write(String name, long value) {
		try {
			Files.createDirectories(file(name).getParent());
			Files.writeString(file(name), Long.toString(value));
		} catch (IOException e) {
			// (the next session grows again)
		}
	}

	/** The capacity that growth from LOGICAL_INITIAL_UNITS ends at for used units: doubled while under an eighth is free, 2 GB at most. */
	static int capacityFor(long used, int unitBytes) {
		long cap = LOGICAL_INITIAL_UNITS;
		while (used > cap / 8 * 7 && cap * 2 * unitBytes <= 2L << 30) cap *= 2;
		return (int) cap;
	}

	/** The units to reserve for what the last session used; 0 when unknown. */
	static int remembered(int unitBytes) {
		long used = read("arena");
		return used > 0 ? capacityFor(used, unitBytes) : 0;
	}

	/** The records to start with: what the last session used with an eighth free, 4M (128 MB) at most; first when unknown. */
	static int records(int first) {
		long used = read("records"), cap = first;
		while (used > cap / 8 * 7 && cap < 1 << 22) cap *= 2;
		return (int) cap;
	}

	/** A level used up to units of the arena. */
	static synchronized void used(long units) {
		if (!REMEMBER || units <= peakUnits) return;
		if (peakUnits == 0) lastUnits = read("arena");
		peakUnits = units;
		write("arena", Math.max(units, lastUnits / 8 * 7));
	}

	/** A level used up to n records. */
	static synchronized void usedRecords(long n) {
		if (!REMEMBER || n <= peakRecords) return;
		if (peakRecords == 0) lastRecords = read("records");
		peakRecords = n;
		write("records", Math.max(n, lastRecords / 8 * 7));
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
