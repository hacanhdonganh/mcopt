package mcopt.metal.cpu;

/**
 * Opt-in CPU-side render-loop work. Every lever here is off unless its -Dmcopt.cpu.* property names it, and with
 * none set none of the mixins in mcopt.metal.mixin.cpu apply, so the game is unchanged.
 *
 * <ul>
 * <li>{@code -Dmcopt.cpu.loadingFps=N}: the world-loading screen (shown while the level already exists, so vanilla's 60 fps menu
 * cap doesn't apply and it renders uncapped) at most N fps.</li>
 * </ul>
 */
public final class Cpu {
	/** -Dmcopt.cpu.model=true: ModelPart.compile with an indexed cube loop. */
	public static final boolean MODEL = Boolean.getBoolean("mcopt.cpu.model");
	/** -Dmcopt.cpu.leash=true: shouldRender's leash check through Mob.getLeashData first (LeashMixin). */
	public static final boolean LEASH = Boolean.getBoolean("mcopt.cpu.leash");
	public static final int LOADING_FPS = Integer.getInteger("mcopt.cpu.loadingFps", 0);
	/** -Dmcopt.cpu.pass=true: native render-pass begin without per-pass allocations (mcmetal.m, mc_cpu_flags). */
	public static final boolean PASS = Boolean.getBoolean("mcopt.cpu.pass");
	/** -Dmcopt.cpu.cmdAhead=true: the next frame's command buffer made on a background queue after each commit (mcmetal.m). */
	public static final boolean CMD_AHEAD = Boolean.getBoolean("mcopt.cpu.cmdAhead");

	/** mc_cpu_flags' bits, with the pass lever as given. */
	public static int nativeFlags(boolean pass) {
		return (pass ? 1 : 0) | (CMD_AHEAD ? 2 : 0);
	}

	/**
	 * -Dmcopt.cpu.fence=true: MetalEncoder.createFence right after a submit, with nothing recorded since, names that submit rather
	 * than the next one (see there).
	 */
	public static final boolean FENCE = Boolean.getBoolean("mcopt.cpu.fence");

	private Cpu() {
	}
}
