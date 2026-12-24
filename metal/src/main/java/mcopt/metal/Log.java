package mcopt.metal;

/**
 * -Dmcopt.log (or mcopt.log=true in config/mcopt.properties): the lines about what is on, sizes and counts. Without it only errors and
 * things that turned themselves off unexpectedly are printed. Read after Profile.apply.
 */
public final class Log {
	public static final boolean ON = Boolean.getBoolean("mcopt.log");

	private Log() {
	}
}
