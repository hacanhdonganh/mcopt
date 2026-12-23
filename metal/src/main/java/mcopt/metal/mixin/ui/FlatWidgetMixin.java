package mcopt.metal.mixin.ui;

import mcopt.metal.ui.Flat;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The video screen's widgets (Flat.style) draw flat instead of vanilla's button sprites; every other widget is untouched. */
@Mixin(AbstractWidget.class)
abstract class FlatWidgetMixin {
	@Shadow
	protected abstract void extractWidgetRenderState(GuiGraphicsExtractor graphics);

	@Shadow
	protected abstract void handleCursor(GuiGraphicsExtractor graphics);

	@Redirect(method = "extractRenderState", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/gui/components/AbstractWidget;extractWidgetRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V"))
	private void mcopt$flat(AbstractWidget self, GuiGraphicsExtractor graphics) {
		Flat.Kind kind = Flat.kind(self);
		if (kind == null) {
			this.extractWidgetRenderState(graphics);
			return;
		}
		Flat.draw(self, kind, graphics);
		this.handleCursor(graphics);
	}
}
