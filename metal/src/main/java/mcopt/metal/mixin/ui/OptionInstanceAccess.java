package mcopt.metal.mixin.ui;

import net.minecraft.client.OptionInstance;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The option's name, tooltip and value text: the video screen builds a pending copy of the option from them. */
@Mixin(OptionInstance.class)
public interface OptionInstanceAccess {
	@Accessor("caption")
	Component mcopt$caption();

	@Accessor("tooltip")
	OptionInstance.TooltipSupplier<?> mcopt$tooltip();

	@Accessor("toString")
	java.util.function.Function<?, Component> mcopt$toString();
}
