package mcopt.metal.mixin.cpu;

import java.util.List;
import mcopt.metal.cpu.FogOcclusion;
import net.minecraft.client.renderer.Octree;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.cpu.fogOcclusion (FogOcclusion): a section wholly past the fog end goes into neither visible list. */
@Mixin(SectionOcclusionGraph.class)
abstract class FogOcclusionGraphMixin {
	@Inject(method = "lambda$addSectionsInFrustum$0", at = @At("HEAD"), cancellable = true)
	private static void mcopt$fogHidden(List<?> visible, List<?> nearby, Octree.Node node, boolean fullyVisible, int depth, boolean close, CallbackInfo ci) {
		SectionRenderDispatcher.RenderSection section = node.getSection();
		if (section != null && FogOcclusion.hidden(section)) ci.cancel();
	}
}
