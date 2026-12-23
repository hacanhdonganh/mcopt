package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.VertexConsumer;
import mcopt.metal.cpu.FastText;
import net.minecraft.client.gui.font.glyphs.BakedSheetGlyph;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.cpu.text (FastText): BakedSheetGlyph.render's and buildEffect's quads, with vanilla's corner sums, handed to the builder in one call. */
@Mixin(BakedSheetGlyph.class)
abstract class TextGlyphMixin {
	@Shadow @Final private float u0;
	@Shadow @Final private float u1;
	@Shadow @Final private float v0;
	@Shadow @Final private float v1;
	@Shadow @Final private float left;
	@Shadow @Final private float right;
	@Shadow @Final private float up;
	@Shadow @Final private float down;

	@Shadow
	private float shearTop() {
		return 0;
	}

	@Shadow
	private float shearBottom() {
		return 0;
	}

	@Shadow
	private static float extraThickness(boolean bold) {
		return 0;
	}

	@Inject(method = "render", at = @At("HEAD"), cancellable = true)
	private void mcopt$fast(boolean italic, float x, float y, float z, Matrix4fc pose, VertexConsumer buffer, int color, boolean bold, int light,
		CallbackInfo ci) {
		if (!(buffer instanceof FastText.Sink sink)) return;
		float x0 = x + this.left, x1 = x + this.right, y0 = y + this.up, y1 = y + this.down;
		float shearTop = italic ? this.shearTop() : 0.0F, shearBottom = italic ? this.shearBottom() : 0.0F;
		float extra = extraThickness(bold);
		if (sink.mcopt$quad(pose, x0 + shearTop - extra, y0 - extra, x0 + shearBottom - extra, y1 + extra, x1 + shearBottom + extra, y1 + extra,
			x1 + shearTop + extra, y0 - extra, z, color, this.u0, this.v0, this.u0, this.v1, this.u1, this.v1, this.u1, this.v0, light)) ci.cancel();
	}

	/** buildEffect's quad (underline, strikethrough): the box shifted by offset, vanilla's corners and UVs in vanilla's order. */
	@Inject(method = "buildEffect", at = @At("HEAD"), cancellable = true)
	private void mcopt$fastEffect(@Coerce Object effect, float offset, float z, int color, VertexConsumer buffer, int light, Matrix4fc pose,
		CallbackInfo ci) {
		if (!(buffer instanceof FastText.Sink sink)) return;
		TextEffectAccess e = (TextEffectAccess) effect;
		float x0 = e.mcopt$x0() + offset, x1 = e.mcopt$x1() + offset, y0 = e.mcopt$y0() + offset, y1 = e.mcopt$y1() + offset;
		if (sink.mcopt$quad(pose, x0, y1, x1, y1, x1, y0, x0, y0, z, color, this.u0, this.v0, this.u0, this.v1, this.u1, this.v1, this.u1, this.v0,
			light)) ci.cancel();
	}
}
