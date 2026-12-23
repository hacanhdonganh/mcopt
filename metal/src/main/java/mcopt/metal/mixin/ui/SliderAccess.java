package mcopt.metal.mixin.ui;

import net.minecraft.client.gui.components.AbstractSliderButton;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The slider's position (0 to 1), for its flat track. */
@Mixin(AbstractSliderButton.class)
public interface SliderAccess {
	@Accessor("value")
	double mcopt$value();
}
