package mcopt.metal;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/** The camera turned by the mouse's own reports instead of a macOS event for each; see mcmouse.m and RawMouseMixin. */
public final class RawMouse {
	/** -Dmcopt.mouse.raw */
	public static final boolean ENABLED = Boolean.getBoolean("mcopt.mouse.raw");
	/** -Dmcopt.mouse.rawScale: macOS units per count of the mouse; 0 finds it, so that the sensitivity stays what it was. */
	private static final double SCALE = Double.parseDouble(System.getProperty("mcopt.mouse.rawScale", "0"));
	private static final MemorySegment OUT = Arena.global().allocate(ValueLayout.JAVA_DOUBLE, 2);
	private static double appX, appY;

	private RawMouse() {
	}

	public static void beforePoll() {
		Native.mouseDrop();
	}

	/** A move from macOS while the game has the mouse: kept here until the frame decides whose motion counts. */
	public static void moved(double dx, double dy) {
		appX += dx;
		appY += dy;
	}

	/** Once a frame; afterwards dx() and dy() are the motion to turn by. */
	public static void frame(boolean turning) {
		Native.mouseFrame(turning, appX, appY, SCALE, OUT.address());
		appX = appY = 0;
	}

	public static double dx() {
		return OUT.get(ValueLayout.JAVA_DOUBLE, 0);
	}

	public static double dy() {
		return OUT.get(ValueLayout.JAVA_DOUBLE, 8);
	}
}
