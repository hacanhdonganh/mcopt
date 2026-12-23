package mcopt.metal.mixin.cpu;

import java.util.List;
import java.util.function.Consumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * -Dmcopt.cpu.stagedKeep=n: StagedVertexBuffer's buffer pools keep up to n free buffers over a frame's end. Vanilla closes every buffer
 * a frame didn't take, so whenever the GPU finishes a frame a little early or late it closes one and soon makes another: megabytes of
 * fresh memory to map and clear, on the render thread. More than n free: all closed, as in vanilla.
 */
@Mixin(targets = "net.minecraft.client.renderer.StagedVertexBuffer$GpuBufferPool")
abstract class StagedKeepMixin {
	@Unique
	private static final int MCOPT$KEEP = Integer.getInteger("mcopt.cpu.stagedKeep", 0);

	@Redirect(method = "endFrame", at = @At(value = "INVOKE", target = "Ljava/util/List;forEach(Ljava/util/function/Consumer;)V"))
	private void mcopt$close(List<Object> available, Consumer<Object> close) {
		if (available.size() > MCOPT$KEEP) available.forEach(close);
	}

	@Redirect(method = "endFrame", at = @At(value = "INVOKE", target = "Ljava/util/List;clear()V", ordinal = 1))
	private void mcopt$clear(List<Object> available) {
		if (available.size() > MCOPT$KEEP) available.clear();
	}
}
