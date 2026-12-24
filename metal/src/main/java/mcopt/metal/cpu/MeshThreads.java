package mcopt.metal.cpu;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import mcopt.metal.Qos;
import net.minecraft.TracingExecutor;

/**
 * -Dmcopt.cpu.meshThreads=auto|N: Sodium's chunk builder threads. 26.3 meshes sections on Util.backgroundExecutor(), the pool the
 * integrated server's world generation and every other background job share, so in singleplayer a burst of new chunks and the
 * meshing of the sections they fill compete for the same threads. Here the section render dispatcher gets a pool of its own:
 * auto is Sodium's count, max(cores / 3, cores - 6) clamped to 1..10 (4 on a 10-core M2 Pro), at Sodium's priority (two under
 * normal); the threads take the QoS role mesh (-Dmcopt.qos.mesh, unset by default). The section buffer pool vanilla sizes from
 * the core count holds at least that many builders, so every thread has one.
 */
public final class MeshThreads {
	private static TracingExecutor executor;

	private MeshThreads() {
	}

	/** The pool's thread count for -Dmcopt.cpu.meshThreads (auto or a number), at least 1. */
	public static int count() {
		String v = System.getProperty("mcopt.cpu.meshThreads", "auto");
		int cores = Runtime.getRuntime().availableProcessors();
		if (!"auto".equals(v)) {
			try {
				return Math.clamp(Integer.parseInt(v.trim()), 1, cores);
			} catch (NumberFormatException e) {
				System.out.println("[mcopt] meshThreads: '" + v + "' isn't auto or a number, using auto");
			}
		}
		return Math.clamp(Math.max(cores / 3, cores - 6), 1, 10);
	}

	/** The dispatcher's executor, made once (the dispatcher lives as long as the level renderer). */
	public static synchronized TracingExecutor executor() {
		if (executor == null) {
			int n = count();
			AtomicInteger next = new AtomicInteger();
			ExecutorService service = Executors.newFixedThreadPool(n, r -> {
				Thread t = new Thread(() -> {
					Qos.self("mesh");
					r.run();
				}, "Chunk Render Task Executor #" + next.getAndIncrement());
				t.setDaemon(true);
				t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
				return t;
			});
			executor = new TracingExecutor(service);
			if (mcopt.metal.Log.ON) System.out.println("[mcopt] chunk meshing on " + n + " threads of its own");
		}
		return executor;
	}
}
