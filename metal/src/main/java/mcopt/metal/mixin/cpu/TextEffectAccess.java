package mcopt.metal.mixin.cpu;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** TextGlyphMixin: an underline / strikethrough's box (BakedSheetGlyph.EffectInstance, not public). */
@Mixin(targets = "net.minecraft.client.gui.font.glyphs.BakedSheetGlyph$EffectInstance")
public interface TextEffectAccess {
	@Accessor("x0")
	float mcopt$x0();

	@Accessor("y0")
	float mcopt$y0();

	@Accessor("x1")
	float mcopt$x1();

	@Accessor("y1")
	float mcopt$y1();
}
