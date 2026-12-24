package mcopt.metal;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Locale;

/** The camera turned by the mouse's own reports instead of a macOS event for each; see mcmouse.m and RawMouseMixin. */
public final class RawMouse {
	/** -Dmcopt.mouse.raw */
	public static final boolean ENABLED = Boolean.getBoolean("mcopt.mouse.raw");
	/** -Dmcopt.mouse.rawScale: macOS units per count of the mouse; 0 finds it, so that the sensitivity stays what it was. */
	private static final double SCALE = Double.parseDouble(System.getProperty("mcopt.mouse.rawScale", "0"));
	private static final MemorySegment OUT = Arena.global().allocate(ValueLayout.JAVA_DOUBLE, 6);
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
		int note = (int) OUT.get(ValueLayout.JAVA_DOUBLE, 16);
		if (note != 0 && Log.ON) log(note, OUT.get(ValueLayout.JAVA_DOUBLE, 24), OUT.get(ValueLayout.JAVA_DOUBLE, 32), OUT.get(ValueLayout.JAVA_DOUBLE, 40));
	}

	private static void log(int note, double a, double b, double c) {
		System.out.println("mcopt mouse: " + (note == 3
			? String.format(Locale.ROOT, "up to %.0f reports a second; in %.0f s of turning %.0f frames still got moves from macOS", a, b, c)
			: String.format(Locale.ROOT, "raw input %s: %.0f reports a second, scale measured %.4f, %.0f of 7 strokes agree", note == 1 ? "on" : "not matched yet", a, b, c)));
	}

	public static double dx() {
		return OUT.get(ValueLayout.JAVA_DOUBLE, 0);
	}

	public static double dy() {
		return OUT.get(ValueLayout.JAVA_DOUBLE, 8);
	}
}
