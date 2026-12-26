package mcopt.metal.own;

/**
 * A compile publishing across a reset. Our store (OwnRenderSectionMixin.mcopt$ownStore) runs on the
 * worker after the compile's last cancellation check and publishes the mesh there (checkSectionMesh -> setSectionMesh -> our publish
 * event), while RenderSection.reset (render thread: a world / dimension change, a renderer reset, or the view area moving the section
 * to a new position) cancels the task and swaps the mesh out WITHOUT the dispatcher's lock (only the release after it takes it). So a
 * cancelled compile could publish its mesh after the reset: old geometry in the slot (at the new origin once setSectionNode has run),
 * and, if the section's new compile had already published, over it with nothing left to recompile it. Vanilla's own uploads publish from
 * the render thread (upload callbacks), the thread reset runs on, so they can't interleave this way.
 *
 * -Dmcopt.own.int.lifeFix: reset holds the dispatcher's lock for its whole body (the cancel and the mesh swap included:
 * OwnIntLifeSectionMixin), and our store, under that lock, doesn't publish a cancelled compile's mesh but releases it (as vanilla's
 * own cancellation path does). Either the store publishes first (old mesh at the old origin, then reset clears and releases it, as for
 * any mesh) or the reset runs first and the store sees the cancellation. Nothing changes when no section is reset during a compile.
 * Known limit, shared with vanilla: the empty-result branch of CompileTask.doTask publishes (setSectionMesh) outside the lock without a
 * cancellation re-check.
 *
 * @relies net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection.reset only from
 *     SectionRenderDispatcher$RenderSection.setSectionNode, ViewArea.releaseAllBuffers: the render thread
 * @relies net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection.cancelTasks: marks the running compile cancelled before
 *     reset swaps the mesh
 * @relies net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$SectionTask.isCancelled written only from
 *     SectionRenderDispatcher$RenderSection$SectionTask.cancel: a cancelled task stays cancelled
 */
public final class OwnLife {
	public static final boolean ON = Boolean.getBoolean("mcopt.own.int.lifeFix");
	private static final ThreadLocal<Object> TASK = new ThreadLocal<>();

	private OwnLife() {
	}

	/**
	 * Worker (or render thread for compileSync): a compile task's doTask begins. Returns the previous task, which exit() restores
	 * (OwnIntLifeTaskMixin wraps doTask in try/finally, so an exception can't leave this thread pointing at the task).
	 */
	public static Object enter(Object task) {
		Object prev = TASK.get();
		TASK.set(task);
		return prev;
	}

	public static void exit(Object prev) {
		TASK.set(prev);
	}

	/** The calling thread's compile task, if one is running (doTask brackets it). */
	public static Object task() {
		return TASK.get();
	}
}
