package mcopt.metal;

import java.util.Arrays;
import net.minecraft.ChatFormatting;
import net.minecraft.client.core.registries.ClientRegistries;
import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;

/**
 * F3's frame-time percentiles, as Sodium shows them: "p50=… p98=… p99.5=… fps" on the debug overlay, the median over
 * the last 200 frames and the slow tail over the last 1000, from the frame durations vanilla logs, worked out again each time
 * vanilla's fps counter turns over (once a second). A debug entry of its own (mcopt:fps_percentiles), on by default.
 */
public final class FrameTimes {
	public static final ResourceKey<DebugScreenEntry> ENTRY = ResourceKey.create(ClientRegistries.DEBUG_SCREEN_ENTRY, Identifier.fromNamespaceAndPath("mcopt", "fps_percentiles"));
	private static final int CAP = 1000;
	private static final String[] NAMES = {"p50", "p98", "p99.5"};
	private static final int[] WINDOWS = {200, CAP, CAP};
	private static final float[] PERCENTILES = {0.5F, 0.98F, 0.995F};
	private static final long[] samples = new long[CAP], window = new long[CAP];
	private static int next, size;
	private static String line;

	private FrameTimes() {
	}

	/** A frame's duration, in nanoseconds, as vanilla logs it (DebugScreenOverlay.logFrameDuration). */
	public static void frame(long nanos) {
		samples[next] = nanos;
		next = (next + 1) % CAP;
		if (size < CAP) size++;
	}

	/** Vanilla's fps counter turned over: the line is worked out again when next shown. */
	public static void invalidate() {
		line = null;
	}

	/** The percentiles line, or null before the first frame. */
	public static String line() {
		if (line == null && size > 0) {
			StringBuilder b = new StringBuilder();
			for (int i = 0; i < NAMES.length; i++) {
				if (i > 0) b.append(' ');
				b.append(ChatFormatting.GRAY).append(NAMES[i]).append('=').append(ChatFormatting.RESET).append(fps(percentile(WINDOWS[i], PERCENTILES[i])));
			}
			line = b.append(ChatFormatting.GRAY).append(" fps").toString();
		}
		return line;
	}

	/** The duration at percentile p (slowest last) of the newest n frames. */
	private static long percentile(int n, float p) {
		n = Math.min(n, size);
		for (int i = 0; i < n; i++) window[i] = samples[Math.floorMod(next - 1 - i, CAP)];
		Arrays.sort(window, 0, n);
		return window[Math.min(n - 1, Math.max(0, (int) Math.ceil(p * n) - 1))];
	}

	/** Render through the debug entry API so Minecraft handles placement and visibility. */
	public static final class Entry implements net.minecraft.client.gui.components.debug.DebugScreenEntry {
		@Override
		public void display(net.minecraft.client.gui.components.debug.DebugScreenDisplayer displayer, net.minecraft.world.level.@org.jspecify.annotations.Nullable Level level,
			net.minecraft.world.level.chunk.@org.jspecify.annotations.Nullable LevelChunk clientChunk, net.minecraft.world.level.chunk.@org.jspecify.annotations.Nullable LevelChunk serverChunk) {
			String line = FrameTimes.line();
			if (line != null) displayer.addPriorityLine(line);
		}

		@Override
		public boolean isAllowed(boolean reducedDebugInfo) {
			return true;
		}
	}

	private static long fps(long nanos) {
		return nanos > 0 ? Math.round(1e9 / nanos) : 0;
	}
}
