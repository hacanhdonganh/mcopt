package mcopt.metal.mixin.cpu;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** SectionQueue: a section task's cancellation flag. */
@Mixin(SectionRenderDispatcher.RenderSection.SectionTask.class)
public interface SectionQueueTaskAccess {
	@Accessor("isCancelled")
	boolean mcopt$cancelled();
}
