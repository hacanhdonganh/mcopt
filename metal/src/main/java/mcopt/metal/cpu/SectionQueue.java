package mcopt.metal.cpu;

import java.util.Arrays;
import java.util.function.Predicate;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * -Dmcopt.cpu.sectionQueue=true: the section compile queue (SectionTaskDynamicQueue) as two binary heaps by distance instead of
 * one list. 26.3's poll walks every queued task under the queue's lock to find the nearest first compile and the nearest
 * recompile, then removes from the middle of an array list: thousands of tasks while flying into new terrain, on every worker's
 * every task, and the render thread's add waits for that lock. Here add and poll are O(log n).
 *
 * <p>The same choice as vanilla's: the nearest recompile while the recompile quota lasts and it is nearer than the nearest first
 * compile (or there is none), else the nearest first compile, the quota back at 2. The distance is vanilla's (the section origin's
 * block centre to the camera), from the camera the heaps were last keyed at: they are keyed again once the camera has moved more
 * than REKEY blocks from there, so the order may differ from vanilla's by that much between tasks of nearly the same distance.
 * Which sections compile is unchanged, so the picture is too. Cancelled tasks leave when they reach the top, as vanilla's leave
 * when a poll walks past them; size counts them until then, as vanilla's does.
 *
 * @relies net.minecraft.client.renderer.chunk.SectionTaskDynamicQueue.tasks read only from SectionTaskDynamicQueue.add,
 *     SectionTaskDynamicQueue.clear, SectionTaskDynamicQueue.poll, SectionTaskDynamicQueue.removeTaskByIndex, SectionTaskDynamicQueue.size:
 *     nothing reads the list that stays empty here
 */
public final class SectionQueue {
	private static final double REKEY = 8.0;
	private static final int MAX_RECOMPILE_QUOTA = 2;

	private final Heap initial = new Heap(), recompile = new Heap();
	private int recompileQuota = MAX_RECOMPILE_QUOTA;
	private double camX, camY, camZ;

	/** Caller holds the queue's lock (its methods are synchronized). */
	public void add(SectionRenderDispatcher.RenderSection.SectionTask task) {
		(task.isRecompile() ? this.recompile : this.initial).push(task, this.key(task));
	}

	public SectionRenderDispatcher.RenderSection.@Nullable SectionTask poll(Vec3 camera, Predicate<SectionRenderDispatcher.RenderSection.SectionTask> cancelled) {
		double dx = camera.x - this.camX, dy = camera.y - this.camY, dz = camera.z - this.camZ;
		if (dx * dx + dy * dy + dz * dz > REKEY * REKEY) {
			this.camX = camera.x;
			this.camY = camera.y;
			this.camZ = camera.z;
			this.initial.rekey(this);
			this.recompile.rekey(this);
		}
		this.initial.dropCancelled(cancelled);
		this.recompile.dropCancelled(cancelled);
		boolean hasRecompile = this.recompile.size > 0, hasInitial = this.initial.size > 0;
		if (hasRecompile && (!hasInitial || this.recompileQuota > 0 && this.recompile.keys[0] < this.initial.keys[0])) {
			this.recompileQuota--;
			return this.recompile.pop();
		}
		this.recompileQuota = MAX_RECOMPILE_QUOTA;
		return hasInitial ? this.initial.pop() : null;
	}

	public int size() {
		return this.initial.size + this.recompile.size;
	}

	/** Every queued task, then empty (the caller cancels them, as vanilla's clear does). */
	public SectionRenderDispatcher.RenderSection.SectionTask[] drain() {
		SectionRenderDispatcher.RenderSection.SectionTask[] all = new SectionRenderDispatcher.RenderSection.SectionTask[this.size()];
		System.arraycopy(this.initial.tasks, 0, all, 0, this.initial.size);
		System.arraycopy(this.recompile.tasks, 0, all, this.initial.size, this.recompile.size);
		this.initial.clear();
		this.recompile.clear();
		return all;
	}

	/** BlockPos.distToCenterSqr from the keying camera. */
	private double key(SectionRenderDispatcher.RenderSection.SectionTask task) {
		BlockPos o = task.getRenderOrigin();
		double x = o.getX() + 0.5 - this.camX, y = o.getY() + 0.5 - this.camY, z = o.getZ() + 0.5 - this.camZ;
		return x * x + y * y + z * z;
	}

	/** A min-heap of tasks by key. */
	private static final class Heap {
		SectionRenderDispatcher.RenderSection.SectionTask[] tasks = new SectionRenderDispatcher.RenderSection.SectionTask[64];
		double[] keys = new double[64];
		int size;

		void push(SectionRenderDispatcher.RenderSection.SectionTask task, double key) {
			if (this.size == this.tasks.length) {
				this.tasks = Arrays.copyOf(this.tasks, this.size * 2);
				this.keys = Arrays.copyOf(this.keys, this.size * 2);
			}
			int i = this.size++;
			while (i > 0) {
				int parent = (i - 1) >>> 1;
				if (this.keys[parent] <= key) break;
				this.tasks[i] = this.tasks[parent];
				this.keys[i] = this.keys[parent];
				i = parent;
			}
			this.tasks[i] = task;
			this.keys[i] = key;
		}

		SectionRenderDispatcher.RenderSection.SectionTask pop() {
			SectionRenderDispatcher.RenderSection.SectionTask top = this.tasks[0];
			int last = --this.size;
			SectionRenderDispatcher.RenderSection.SectionTask t = this.tasks[last];
			double k = this.keys[last];
			this.tasks[last] = null;
			if (last > 0) this.siftDown(0, t, k);
			return top;
		}

		private void siftDown(int i, SectionRenderDispatcher.RenderSection.SectionTask t, double k) {
			int half = this.size >>> 1;
			while (i < half) {
				int c = 2 * i + 1, r = c + 1;
				if (r < this.size && this.keys[r] < this.keys[c]) c = r;
				if (k <= this.keys[c]) break;
				this.tasks[i] = this.tasks[c];
				this.keys[i] = this.keys[c];
				i = c;
			}
			this.tasks[i] = t;
			this.keys[i] = k;
		}

		void dropCancelled(Predicate<SectionRenderDispatcher.RenderSection.SectionTask> cancelled) {
			while (this.size > 0 && cancelled.test(this.tasks[0])) this.pop();
		}

		void rekey(SectionQueue queue) {
			for (int i = 0; i < this.size; i++) this.keys[i] = queue.key(this.tasks[i]);
			for (int i = (this.size >>> 1) - 1; i >= 0; i--) this.siftDown(i, this.tasks[i], this.keys[i]);
		}

		void clear() {
			Arrays.fill(this.tasks, 0, this.size, null);
			this.size = 0;
		}
	}
}
