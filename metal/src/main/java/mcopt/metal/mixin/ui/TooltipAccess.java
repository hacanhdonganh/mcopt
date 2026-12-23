package mcopt.metal.mixin.ui;

import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Tooltip.class)
public interface TooltipAccess {
	@Accessor("messages")
	java.util.List<Component> mcopt$messages();
}
