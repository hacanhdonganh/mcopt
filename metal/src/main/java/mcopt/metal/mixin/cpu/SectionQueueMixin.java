package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.SectionQueue;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionTaskDynamicQueue;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** -Dmcopt.cpu.sectionQueue (SectionQueue): the queue's methods on the heaps; vanilla's list stays empty. */
@Mixin(SectionTaskDynamicQueue.class)
abstract class SectionQueueMixin {
	@Unique
	private final SectionQueue mcopt$queue = new SectionQueue();

	@Inject(method = "add", at = @At("HEAD"), cancellable = true)
	private void mcopt$add(SectionRenderDispatcher.RenderSection.SectionTask task, CallbackInfo ci) {
		this.mcopt$queue.add(task);
		ci.cancel();
	}

	@Inject(method = "poll", at = @At("HEAD"), cancellable = true)
	private void mcopt$poll(Vec3 camera, CallbackInfoReturnable<SectionRenderDispatcher.RenderSection.SectionTask> cir) {
		cir.setReturnValue(this.mcopt$queue.poll(camera, t -> ((SectionQueueTaskAccess) t).mcopt$cancelled()));
	}

	@Inject(method = "size", at = @At("HEAD"), cancellable = true)
	private void mcopt$size(CallbackInfoReturnable<Integer> cir) {
		synchronized (this) {
			cir.setReturnValue(this.mcopt$queue.size());
		}
	}

	@Inject(method = "clear", at = @At("HEAD"), cancellable = true)
	private void mcopt$clear(CallbackInfo ci) {
		for (SectionRenderDispatcher.RenderSection.SectionTask task : this.mcopt$queue.drain()) task.cancel();
		ci.cancel();
	}
}
