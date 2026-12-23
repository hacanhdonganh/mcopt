package mcopt.metal;

import com.mojang.blaze3d.platform.Monitor;
import net.minecraft.client.Minecraft;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/**
 * -Dmcopt.edgeCap=true|N (off by default; mixins applied only with the flag, EdgeMixinPlugin): while the integrated server is generating new terrain near the player, cap the frame
 * rate at 2x the display's refresh rate (or at N). At uncapped ~1000+ fps on a 5K laptop the GPU's power and heat take the
 * CPU budget the world generator needs, and in fast flight over new terrain the edge of the render distance stays empty
 * (measured on the test Macs). The signal is any generation step of a chunk (ChunkStatusTasks.generateStructureStarts ... generateFeatures,
 * never run for chunks loaded from disk) within RD + 32 chunks of the player in the last second: generation reaches out past
 * the render distance, so the cap is on before the edge goes missing. Singleplayer (and LAN host) only: without an
 * integrated server no chunk is generated in this JVM and the limit is never touched. Without the property: no effect.
 */
public final class EdgeCap {
	private static final String MODE = System.getProperty("mcopt.edgeCap", "");
	public static final boolean ON = !MODE.isEmpty() && !"false".equals(MODE);
	private static final int FIXED = ON && !"true".equals(MODE) ? Integer.parseInt(MODE) : 0;
	private static final long HOLD_NS = Long.getLong("mcopt.edgeCap.holdMs", 1000) * 1_000_000L;
	private static final int MARGIN = Integer.getInteger("mcopt.edgeCap.margin", 32);
	private static volatile long lastGenNs = Long.MIN_VALUE / 2;
	/** The player's chunk and the reach (RD + margin), published by the render thread for the worldgen threads; reach 0 = none. */
	private static volatile long player;
	private static volatile int reach;
	private static boolean capped;
	private static int cap;

	private EdgeCap() {}

	/** Worldgen threads: a brand-new chunk starts generating. */
	public static void generating(ChunkPos pos) {
		int r = reach;
		if (r == 0) return;
		long p = player;
		int dx = pos.x() - (int) (p >> 32), dz = pos.z() - (int) p;
		int d2 = dx * dx + dz * dz;
		if (d2 <= r * r) lastGenNs = System.nanoTime();
	}

	/** Render thread, once a frame (FramerateLimitTracker.getFramerateLimit). */
	public static int limit(int limit) {
		if (!ON) return limit;
		Minecraft mc = Minecraft.getInstance();
		boolean c = false;
		if (mc.hasSingleplayerServer() && mc.player != null) {
			long now = System.nanoTime();
			player = (long) SectionPos.blockToSectionCoord(mc.player.getBlockX()) << 32 | (SectionPos.blockToSectionCoord(mc.player.getBlockZ()) & 0xffffffffL);
			reach = mc.options.getEffectiveRenderDistance() + MARGIN;
			c = now - lastGenNs < HOLD_NS;
			if (c != capped) {
				if (c) cap = FIXED > 0 ? FIXED : 2 * refresh(mc);
				capped = c;
			}
		} else {
			// no integrated server (multiplayer, menus): never capped, and the worldgen hook records nothing
			reach = 0;
			capped = false;
		}
		return capped ? Math.min(limit, cap) : limit;
	}

	private static int refresh(Minecraft mc) {
		Monitor m = mc.getWindow().findBestMonitor();
		float hz = m == null ? 0 : m.currentMode().getRefreshRate();
		return hz >= 30 ? Math.round(hz) : 120;
	}
}
