package mcopt.metal.mixin.ui;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.WidgetTooltipHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The widget's tooltip, which the video screen shows in its description panel. */
@Mixin(AbstractWidget.class)
public interface WidgetTooltipAccess {
	@Accessor("tooltip")
	WidgetTooltipHolder mcopt$tooltip();
}
