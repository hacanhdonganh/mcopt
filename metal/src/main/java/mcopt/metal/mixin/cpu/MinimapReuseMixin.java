package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.MinimapReuse;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.cpu.minimapReuse: Xaero's minimap shows the picture it drew a moment ago instead of drawing it again (MinimapReuse). */
@Mixin(targets = "xaero.hud.minimap.render.MinimapPipRenderer", remap = false)
abstract class MinimapReuseMixin extends PictureInPictureRenderer<PictureInPictureRenderState> {
	@Unique
	private long mcopt$drawnAt;
	@Unique
	private int mcopt$width, mcopt$height;

	@Inject(method = "prepare(Lxaero/hud/minimap/render/MinimapPipRenderState;Lnet/minecraft/client/renderer/state/gui/GuiRenderState;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;I)V",
		at = @At("HEAD"), cancellable = true, require = 0)  // (another Xaero version: its minimap as it is)
	private void mcopt$reuse(@Coerce PictureInPictureRenderState state, GuiRenderState gui, FeatureRenderDispatcher features, int guiScale, CallbackInfo ci) {
		if (!MinimapReuse.fresh(state)) return;
		int width = (state.x1() - state.x0()) * guiScale, height = (state.y1() - state.y0()) * guiScale;
		long now = System.nanoTime();
		if (width == this.mcopt$width && height == this.mcopt$height && now - this.mcopt$drawnAt < MinimapReuse.maxAgeNs()) {
			MinimapReuse.setPrepared(state);
			this.blitTexture(state, gui);
			ci.cancel();
			return;
		}
		this.mcopt$drawnAt = now;
		this.mcopt$width = width;
		this.mcopt$height = height;
	}
}
