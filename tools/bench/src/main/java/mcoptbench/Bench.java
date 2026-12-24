package mcoptbench;

import java.util.Arrays;
import java.util.Locale;
import net.minecraft.client.CameraType;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.MixinEnvironment;

/**
 * Runs the phases of -Dbench.phases one after another in the world the client was started into, prints a "BENCH|" line for each and
 * closes the game. Only the game's own classes are used (nothing of mcopt), so the plain game is measured the same way.
 *
 * <ul>
 * <li>join: from the first tick in the world until the last section in view is drawn (always measured).</li>
 * <li>still, spin: standing at bench.walk, looking one way or turning 90 degrees a second.</li>
 * <li>walk, fly: from bench.walk / bench.fly ("x,y,z,yaw,pitch"), along the yaw, at bench.walkSpeed / bench.flySpeed blocks a tick.</li>
 * <li>shot: at every place of bench.shots (";" between them), the game's time frozen: a picture, for Compare.java.</li>
 * </ul>
 * bench.audit=true applies every mixin of every mod instead, prints what failed and closes the game.
 */
public final class Bench {
	private static final int WARM = Integer.getInteger("bench.warm", 160), TICKS = Integer.getInteger("bench.ticks", 200), MAX = 1 << 20;
	private static final String[] PHASES = System.getProperty("bench.phases", "walk,fly").split(",");
	private static final String[] SHOTS = System.getProperty("bench.shots", System.getProperty("bench.walk", "")).split(";");
	private static final long[] TIMES = new long[MAX];
	private static int frames, ticks, phase = -1, inPhase, settled, drawnTicks, behind, shot;
	private static boolean measuring, joined, waiting;
	private static long joinedAt, waitFrom, grewAt;
	private static int inView;
	private static double[] pose;

	private Bench() {
	}

	private static void say(String format, Object... args) {
		System.out.println("BENCH| " + String.format(Locale.ROOT, format, args));
	}

	/** Render thread, as a frame begins. */
	public static void frame() {
		if (measuring && frames < MAX) TIMES[frames++] = System.nanoTime();
		LocalPlayer player = Minecraft.getInstance().player;
		if (player != null && phase >= 0 && phase < PHASES.length && PHASES[phase].equals("spin")) {
			turn(player, (float) (pose[3] + System.nanoTime() / 1e9 * 90 % 360), (float) pose[4]);
		}
	}

	/** Render thread, after every client tick. */
	public static void tick(Minecraft game) {
		LocalPlayer player = game.player;
		if (player == null || game.level == null) {
			if (Boolean.getBoolean("bench.audit") && game.gui.screen() != null) audit(game);
			return;
		}
		if (ticks++ == 0) {
			joinedAt = System.nanoTime();
			pose = place(PHASES[0]);
			command(game, "gamemode spectator @a", "gamerule advance_time false", "gamerule advance_weather false", "time set noon", "weather clear");
		}
		if (game.gui.screen() != null) game.gui.setScreen(null);
		game.options.setCameraType(CameraType.FIRST_PERSON);
		int sections = game.levelRenderer.visibleSections().size();
		boolean drawn = sections > 0 && game.levelRenderer.hasRenderedAllSections();
		if (!drawn || sections > inView) grewAt = System.nanoTime();
		inView = sections;
		if (!joined && System.nanoTime() - grewAt > 1_500_000_000L) {
			// nothing new in view for 1.5 s: it was complete when the last section came
			joined = true;
			say("join    complete after %.2f s, %d sections in view, %dx%d", (grewAt - joinedAt) / 1e9, sections, game.getWindow().getWidth(),
				game.getWindow().getHeight());
		}
		double[] at = pose;
		if (phase < 0) {
			if (ticks >= WARM && joined || ticks >= WARM + 1200) next(game);
		} else if (waiting) {
			// the flight is over: how long until everything in view is drawn
			at = along(at, speed(PHASES[phase]) * TICKS);
			if (drawn || System.nanoTime() - waitFrom > 20_000_000_000L) {
				say("%-7s not all sections drawn in %.0f%% of its ticks; all of them %.2f s after it", PHASES[phase], 100.0 * behind / TICKS, (System.nanoTime() - waitFrom) / 1e9);
				waiting = false;
				next(game);
				at = pose;
			}
		} else if (PHASES[phase].equals("shot")) {
			shot(game, drawn);
			at = pose;
		} else {
			if (inPhase == 0 && !settled(drawn)) {
				move(player, at);
				return;
			}
			if (inPhase == 0) begin();
			at = along(at, speed(PHASES[phase]) * inPhase);
			if (!drawn) behind++;
			if (++inPhase > TICKS) {
				end(game, PHASES[phase]);
				waiting = true;
				waitFrom = System.nanoTime();
			}
		}
		if (pose != null) move(player, at);
	}

	/** A phase starts once its place has been in view, all drawn, for two seconds (or after 30 s). */
	private static boolean settled(boolean drawn) {
		drawnTicks = drawn ? drawnTicks + 1 : 0;
		return ++settled > 600 || drawnTicks > 40;
	}

	private static void next(Minecraft game) {
		phase++;
		inPhase = settled = drawnTicks = behind = 0;
		if (phase >= PHASES.length) {
			say("done");
			game.stop();
			return;
		}
		pose = PHASES[phase].equals("shot") ? parse(SHOTS[0]) : place(PHASES[phase]);
		if (PHASES[phase].equals("shot")) {
			game.options.cloudStatus().set(CloudStatus.OFF);
			if (!game.gui.hud.isHidden()) game.gui.hud.toggle();
			command(game, "tick freeze", "kill @e[type=!player]");
		}
	}

	private static void shot(Minecraft game, boolean drawn) {
		if (!settled(drawn)) return;
		Screenshot.grab(game.gameDirectory, "bench-" + shot + ".png", game.gameRenderer.mainRenderTarget(), 1, message -> { });
		say("shot    %d at %s", shot, SHOTS[shot]);
		settled = drawnTicks = 0;
		if (++shot < SHOTS.length) pose = parse(SHOTS[shot]);
		else next(game);
	}

	private static void begin() {
		frames = 0;
		measuring = true;
	}

	private static void end(Minecraft game, String name) {
		measuring = false;
		int n = frames - 1;
		if (n < 100) {
			say("%s: only %d frames", name, n);
			return;
		}
		long[] d = new long[n];
		int over8 = 0, over16 = 0;
		for (int i = 0; i < n; i++) {
			d[i] = TIMES[i + 1] - TIMES[i];
			if (d[i] > 8_333_333L) over8++;
			if (d[i] > 16_666_667L) over16++;
		}
		double seconds = (TIMES[n] - TIMES[0]) / 1e9;
		Arrays.sort(d);
		say("%-7s fps %.0f low1%% %.0f low0.1%% %.0f | ms p50 %.3f p99 %.3f p99.9 %.3f worst %.1f | over 8.3 ms %d, over 16.7 ms %d of %d | focus %s, limit %d",
			name, n / seconds, slowest(d, 100), slowest(d, 1000), d[n / 2] / 1e6, d[(int) (n * 0.99)] / 1e6, d[(int) (n * 0.999)] / 1e6, d[n - 1] / 1e6,
			over8, over16, n, game.isWindowActive(), game.getFramerateLimitTracker().getFramerateLimit());
	}

	/** The rate of the slowest one in so many frames. */
	private static double slowest(long[] sorted, int one) {
		int n = Math.max(1, sorted.length / one);
		long sum = 0;
		for (int i = sorted.length - n; i < sorted.length; i++) sum += sorted[i];
		return 1e9 * n / sum;
	}

	private static double speed(String name) {
		return switch (name) {
			case "walk" -> Double.parseDouble(System.getProperty("bench.walkSpeed", "0.216"));
			case "fly" -> Double.parseDouble(System.getProperty("bench.flySpeed", "1.5"));
			default -> 0;
		};
	}

	private static double[] place(String name) {
		return parse(System.getProperty(name.equals("fly") ? "bench.fly" : "bench.walk"));
	}

	private static double[] parse(String place) {
		double[] p = Arrays.stream(place.split(",")).mapToDouble(Double::parseDouble).toArray();
		if (p.length != 5) throw new IllegalArgumentException("x,y,z,yaw,pitch: " + place);
		return p;
	}

	private static double[] along(double[] p, double blocks) {
		double yaw = Math.toRadians(p[3]);
		return new double[] {p[0] - Math.sin(yaw) * blocks, p[1], p[2] + Math.cos(yaw) * blocks, p[3], p[4]};
	}

	private static void move(LocalPlayer player, double[] p) {
		player.setDeltaMovement(0, 0, 0);
		player.getAbilities().flying = true;
		player.setPos(p[0], p[1], p[2]);
		if (phase < 0 || phase >= PHASES.length || !PHASES[phase].equals("spin")) turn(player, (float) p[3], (float) p[4]);
	}

	private static void turn(LocalPlayer player, float yaw, float pitch) {
		player.setYRot(yaw);
		player.yRotO = yaw;
		player.setYHeadRot(yaw);
		player.yHeadRotO = yaw;
		player.setXRot(pitch);
		player.xRotO = pitch;
	}

	private static void command(Minecraft game, String... commands) {
		IntegratedServer server = game.getSingleplayerServer();
		server.execute(() -> {
			for (String c : commands) server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), c);
		});
	}

	private static void audit(Minecraft game) {
		if (joined) return;
		joined = true;
		try {
			MixinEnvironment.getCurrentEnvironment().audit();
			say("audit: every mixin applied");
		} catch (Throwable t) {
			say("audit FAILED: %s", t);
			t.printStackTrace();
		}
		game.stop();
	}
}
