package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.FogOcclusion;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * -Dmcopt.cpu.fogOcclusion (FogOcclusion): the limit is taken as the visible list is rebuilt (applyFrustum), and a fog change while
 * the camera holds still asks for a rebuild (the graph's frustum flag, which extract reads further down).
 */
@Mixin(LevelExtractor.class)
abstract class FogOcclusionExtractMixin {
	@Shadow
	@Final
	private LevelRenderer levelRenderer;
	@Shadow
	@Final
	private LevelRenderState levelRenderState;

	@Inject(method = "extract", at = @At("HEAD"))
	private void mcopt$fogChanged(DeltaTracker deltaTracker, Camera camera, float partialTicks, CallbackInfo ci) {
		float limit = FogOcclusion.limit(this.levelRenderState.cameraRenderState, FogOcclusionFogAccess.mcopt$fogEnabled());
		if (FogOcclusion.stale(limit)) ((FogOcclusionGraphAccess) this.levelRenderer.sectionOcclusionGraph()).mcopt$needsFrustumUpdate().set(true);
	}

	@Inject(method = "applyFrustum", at = @At("HEAD"))
	private void mcopt$fogLimit(Frustum frustum, CallbackInfo ci) {
		FogOcclusion.begin(this.levelRenderState.cameraRenderState, FogOcclusion.limit(this.levelRenderState.cameraRenderState, FogOcclusionFogAccess.mcopt$fogEnabled()));
	}
}
