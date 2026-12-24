package mcopt.metal;

/** The render loop's waits, on a timer macOS can't defer: the frame limiter's (mc_sleep_precise) and vsync's (mc_vsync_wait). */
public final class FrameWait {
	/** -Dmcopt.preciseLimiter=false keeps vanilla's park-then-spin wait. */
	public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("mcopt.preciseLimiter", "true"));

	/** -Dmcopt.metal.vsyncWait: with vsync on, a frame starts (reads the mouse) as late as it can still make its refresh. */
	private static final boolean VSYNC_WAIT = Boolean.getBoolean("mcopt.metal.vsyncWait");
	/** -Dmcopt.metal.vsyncMarginMs: how long before its refresh such a frame should be finished; less is lower latency, more missed refreshes. */
	private static final double VSYNC_MARGIN_S = Double.parseDouble(System.getProperty("mcopt.metal.vsyncMarginMs", "4.5")) / 1000;
	/** The surface is configured with display sync (MetalSurface). */
	static boolean vsync;
	private static boolean paced;

	private FrameWait() {
	}

	/** Before the frame's events are polled; limit is the frame cap in force. */
	public static void beforePoll(int limit) {
		paced = VSYNC_WAIT && vsync && Native.vsyncWait(limit, VSYNC_MARGIN_S);
	}

	/** This frame waited for its refresh: the frame limiter has nothing left to do. */
	public static boolean pacedByVsync() {
		return paced;
	}

	public static void sleep(long nanos) {
		Native.sleepPrecise(nanos);
	}
}
